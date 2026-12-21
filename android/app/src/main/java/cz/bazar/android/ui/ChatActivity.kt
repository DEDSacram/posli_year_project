package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Alerts
import cz.bazar.android.util.ChatTime
import cz.bazar.android.util.J
import cz.bazar.android.util.Ui
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Chat: seznam konverzací a vlákno s bublinami zpráv (vlastní vpravo, cizí vlevo).
 *
 * Nové zprávy se načítají samy (polling), dokud je obrazovka v popředí:
 * otevřené vlákno každých [THREAD_POLL_MS], seznam konverzací každých [LIST_POLL_MS].
 * Seznam bere souhrnný endpoint `/chat/conversations/summary` (jako web) — jeden
 * dotaz místo dotazu na každý inzerát zvlášť.
 *
 * Otevřené vlákno se označí jako přečtené ([Alerts.markConversationSeen]) — podle
 * toho se počítá odznak nepřečtených zpráv a tečka u konverzace v seznamu.
 */
class ChatActivity : AppCompatActivity() {

    /** Jedna zpráva připravená k zobrazení. */
    private data class Line(val text: String, val mine: Boolean, val time: String)

    private lateinit var client: BazarClient
    private lateinit var list: ListView
    private lateinit var listBox: View
    private lateinit var messages: ListView
    private lateinit var threadBox: View
    private lateinit var title: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: Button
    private var openConv = -1L

    /** ID nejnovější zobrazené zprávy — překreslujeme jen když přibude nová. */
    private var newestMessageId = -1L
    private var messagesInFlight = false
    private var listInFlight = false

    private val convs = ArrayList<JsonObject>()
    private val lines = ArrayList<Line>()
    private val convAdapter = ConversationAdapter()
    private val msgAdapter = MessageAdapter()

    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (isThreadOpen()) loadMessages(silent = true) else loadList(silent = true)
            handler.postDelayed(this, if (isThreadOpen()) THREAD_POLL_MS else LIST_POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener {
            finish()
        }
        setTitle(R.string.chats)

        if (!client.isLoggedIn()) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
            AuthActivity.open(this)
            finish()
            return
        }

        list = findViewById(R.id.list)
        listBox = findViewById(R.id.list_box)
        messages = findViewById(R.id.msgs)
        threadBox = findViewById(R.id.thread_box)
        title = findViewById(R.id.conv_title)
        input = findViewById(R.id.input)
        sendButton = findViewById(R.id.send)

        list.adapter = convAdapter
        list.emptyView = findViewById(R.id.list_empty)
        messages.adapter = msgAdapter
        messages.emptyView = findViewById(R.id.msgs_empty)
        // Nová zpráva posune vlákno dolů, pokud uživatel zrovna nečte starší zprávy výš.
        messages.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
        list.setOnItemClickListener { _, _, position, _ ->
            convs.getOrNull(position)?.let { openConversation(J.lng(it, "conversationId")) }
        }
        // Klepnutí na nadpis vlákna otevře inzerát, o kterém se píše.
        title.setOnClickListener {
            val listingId = currentSummary()?.let { J.lng(it, "listingId") } ?: 0L
            if (isThreadOpen() && listingId > 0) DetailActivity.open(this, listingId)
        }

        setupQuickReplies()

        // Zpět: nejprve zavře vlákno, pak ukončí obrazovku.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isThreadOpen()) {
                        closeConversation()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        sendButton.setOnClickListener { send() }

        val conv = intent.getLongExtra("conv", -1)
        if (conv >= 0) openConversation(conv) else showList()
    }

    override fun onResume() {
        super.onResume()
        if (!::list.isInitialized) return
        // Po návratu do popředí hned načíst aktuální stav a pak pokračovat v pollingu.
        if (isThreadOpen()) loadMessages(silent = false) else loadList(silent = false)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, if (isThreadOpen()) THREAD_POLL_MS else LIST_POLL_MS)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun isThreadOpen(): Boolean = openConv >= 0

    private fun currentSummary(): JsonObject? =
        convs.firstOrNull { J.lng(it, "conversationId") == openConv }

    private fun listingTitle(summary: JsonObject): String =
        J.str(summary, "listingTitle")
            .ifEmpty { getString(R.string.chat_listing_fallback, J.lng(summary, "listingId")) }

    private fun otherName(summary: JsonObject?): String =
        summary?.let { J.str(it, "otherDisplayName") }.orEmpty().ifEmpty { getString(R.string.chat_other) }

    // ---------- seznam konverzací ----------

    private fun showList() {
        threadBox.visibility = View.GONE
        listBox.visibility = View.VISIBLE
        title.setText(R.string.chats)
        title.contentDescription = null
    }

    private fun loadList(silent: Boolean) {
        if (listInFlight) return
        listInFlight = true
        request(
            client.api().conversationSummary(),
            silent = silent,
            errFallback = "Konverzace nenačteny",
            done = { listInFlight = false },
        ) { body ->
            convs.clear()
            convs.addAll(J.data(body))
            convAdapter.notifyDataSetChanged()
            if (isThreadOpen()) updateThreadTitle()
        }
    }

    // ---------- vlákno ----------

    private fun openConversation(convId: Long) {
        openConv = convId
        newestMessageId = -1L
        lines.clear()
        msgAdapter.notifyDataSetChanged()
        listBox.visibility = View.GONE
        threadBox.visibility = View.VISIBLE
        updateThreadTitle()
        // Název inzerátu a jméno protistrany bereme ze souhrnu; když ještě není, načteme ho.
        if (convs.isEmpty()) loadList(silent = true)
        loadMessages(silent = false)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, THREAD_POLL_MS)
    }

    private fun closeConversation() {
        openConv = -1
        showList()
        loadList(silent = true)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, LIST_POLL_MS)
    }

    private fun updateThreadTitle() {
        val summary = currentSummary()
        if (summary == null) {
            title.text = getString(R.string.conversation_title, openConv)
            return
        }
        val other = J.str(summary, "otherDisplayName")
        title.text = if (other.isEmpty()) listingTitle(summary) else "${listingTitle(summary)} · $other"
        title.contentDescription = "${title.text}. ${getString(R.string.chat_open_listing)}"
    }

    private fun loadMessages(silent: Boolean) {
        if (messagesInFlight || !isThreadOpen()) return
        messagesInFlight = true
        val convId = openConv
        request(
            client.api().messages(convId, null, MESSAGE_PAGE),
            silent = silent,
            errFallback = "Zprávy nenačteny",
            done = { messagesInFlight = false },
        ) { page ->
            // Uživatel mezitím přepnul konverzaci — starou odpověď zahodit.
            if (convId != openConv) return@request
            val items = J.data(page)
            val newest = items.firstOrNull()?.let { J.lng(it, "id") } ?: -1L
            Alerts.markConversationSeen(this, client.userId(), convId, newest)
            if (newest == newestMessageId && lines.isNotEmpty()) return@request
            val firstLoad = newestMessageId == -1L
            newestMessageId = newest

            lines.clear()
            // API vrací nejnovější zprávu první — otočíme pro čtení.
            items.asReversed().forEach { m ->
                lines.add(Line(J.str(m, "bodyText"), isMine(m), ChatTime.format(J.str(m, "sentAt"))))
            }
            msgAdapter.notifyDataSetChanged()
            if (firstLoad && lines.isNotEmpty()) messages.setSelection(lines.size - 1)
        }
    }

    /** Rychlé odpovědi jako na webu — klepnutí text připíše do pole zprávy. */
    private fun setupQuickReplies() {
        val box = findViewById<LinearLayout>(R.id.quick_replies)
        val pad = dp(12)
        for (reply in resources.getStringArray(R.array.chat_quick_replies)) {
            val chip = TextView(this).apply {
                text = reply
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@ChatActivity, R.color.navydeep))
                background = ContextCompat.getDrawable(this@ChatActivity, R.drawable.bg_chip)
                setPadding(pad, dp(6), pad, dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val current = input.text.toString().trim()
                    input.setText(if (current.isEmpty()) reply else "$current $reply")
                    input.setSelection(input.text.length)
                }
            }
            box.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) },
            )
        }
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || !isThreadOpen()) return
        sendButton.isEnabled = false
        client.api().message(mapOf("conversationId" to openConv, "bodyText" to text)).enqueue(
            object : Ui<JsonObject>(this, "Zpráva se neposlala") {
                override fun settle() {
                    sendButton.isEnabled = true
                }

                override fun ok(body: JsonObject) {
                    input.setText("")
                    loadMessages(silent = false)
                    // Po odeslání vždy na konec vlákna.
                    messages.post { if (lines.isNotEmpty()) messages.setSelection(lines.size - 1) }
                }
            },
        )
    }

    private fun isMine(message: JsonObject): Boolean {
        val me = client.userId()
        return me != null && me == J.lng(message, "senderId")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---------- adaptéry ----------

    /** Karty konverzací: tečka nepřečtené, inzerát, protistrana, poslední zpráva a čas. */
    private inner class ConversationAdapter : BaseAdapter() {
        override fun getCount(): Int = convs.size
        override fun getItem(position: Int): JsonObject = convs[position]
        override fun getItemId(position: Int): Long = J.lng(convs[position], "conversationId")

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: LayoutInflater.from(parent.context).inflate(R.layout.item_conversation, parent, false)
            val c = convs[position]
            val other = otherName(c)
            val last = c.get("lastMessage")?.takeIf { it.isJsonObject }?.asJsonObject
            val myId = client.userId()
            val unread = myId != null &&
                    Alerts.isUnread(c, myId) { conv -> Alerts.seenMessageId(this@ChatActivity, myId, conv) }

            view.findViewById<View>(R.id.conv_unread).visibility = if (unread) View.VISIBLE else View.INVISIBLE
            view.findViewById<TextView>(R.id.conv_listing).apply {
                text = listingTitle(c)
                setTypeface(null, if (unread) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
            view.findViewById<TextView>(R.id.conv_other).text = other
            view.findViewById<TextView>(R.id.conv_preview).text = if (last == null) {
                getString(R.string.chat_no_messages)
            } else {
                val who = if (isMine(last)) getString(R.string.chat_me) else other
                "$who: ${J.str(last, "bodyText")}"
            }
            view.findViewById<TextView>(R.id.conv_time).text =
                last?.let { ChatTime.format(J.str(it, "sentAt")) }.orEmpty()
            return view
        }
    }

    /** Bubliny zpráv: vlastní vpravo (tmavě modrá), protistrana vlevo (šedá). */
    private inner class MessageAdapter : BaseAdapter() {
        private val maxBubbleWidth get() = (resources.displayMetrics.widthPixels * 0.78).toInt()

        override fun getCount(): Int = lines.size
        override fun getItem(position: Int): Any = lines[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
            val line = lines[position]
            val row = view.findViewById<LinearLayout>(R.id.message_row)
            val bubble = view.findViewById<TextView>(R.id.message_text)
            val time = view.findViewById<TextView>(R.id.message_time)

            row.gravity = if (line.mine) Gravity.END else Gravity.START
            bubble.text = line.text
            bubble.maxWidth = maxBubbleWidth
            bubble.background = ContextCompat.getDrawable(
                this@ChatActivity,
                if (line.mine) R.drawable.bg_bubble_mine else R.drawable.bg_bubble_other,
            )
            bubble.setTextColor(
                ContextCompat.getColor(
                    this@ChatActivity,
                    if (line.mine) android.R.color.white else R.color.navydeep,
                ),
            )
            time.text = line.time
            time.visibility = if (line.time.isEmpty()) View.GONE else View.VISIBLE
            return view
        }
    }

    // ---------- síť ----------

    /**
     * Požadavek s výsledkem na UI vlákně. Při pollingu (`silent`) chyby jen tiše
     * přeskočíme — jinak by výpadek sítě ukazoval toast každých pár sekund.
     */
    private fun request(
        call: Call<JsonObject>,
        silent: Boolean,
        errFallback: String,
        done: () -> Unit,
        onOk: (JsonObject) -> Unit,
    ) {
        if (!silent) {
            call.enqueue(
                object : Ui<JsonObject>(this, errFallback) {
                    override fun settle() = done()
                    override fun ok(body: JsonObject) = onOk(body)
                },
            )
            return
        }
        call.enqueue(
            object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    runOnUiThread {
                        done()
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val body = response.body()
                        if (response.isSuccessful && body != null) onOk(body)
                    }
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    runOnUiThread { done() }
                }
            },
        )
    }

    companion object {
        private const val THREAD_POLL_MS = 5_000L
        private const val LIST_POLL_MS = 20_000L
        private const val MESSAGE_PAGE = 50

        fun openThread(ctx: Context, convId: Long) {
            ctx.startActivity(
                Intent(ctx, ChatActivity::class.java).putExtra("conv", convId),
            )
        }
    }
}
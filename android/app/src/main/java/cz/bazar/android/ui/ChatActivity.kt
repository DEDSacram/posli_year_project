package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Alerts
import cz.bazar.android.util.J
import cz.bazar.android.util.Ui
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Chat: seznam konverzací a vlákno s odesíláním zpráv.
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

    private lateinit var client: BazarClient
    private lateinit var list: ListView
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
    private val msgLines = ArrayList<String>()
    private val convLines = ArrayList<String>()
    private lateinit var convAdapter: ArrayAdapter<String>
    private lateinit var msgAdapter: ArrayAdapter<String>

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
        messages = findViewById(R.id.msgs)
        threadBox = findViewById(R.id.thread_box)
        title = findViewById(R.id.conv_title)
        input = findViewById(R.id.input)
        sendButton = findViewById(R.id.send)

        convAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, convLines)
        msgAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, msgLines)
        list.adapter = convAdapter
        messages.adapter = msgAdapter
        // Nová zpráva posune vlákno dolů, pokud uživatel zrovna nečte starší zprávy výš.
        messages.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
        list.setOnItemClickListener { _, _, position, _ ->
            convs.getOrNull(position)?.let { openConversation(J.lng(it, "conversationId")) }
        }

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
        if (conv >= 0) openConversation(conv)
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

    // ---------- seznam konverzací ----------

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
            convLines.clear()
            convs.forEach { c -> convLines.add(conversationLine(c)) }
            convAdapter.notifyDataSetChanged()
            if (isThreadOpen()) updateThreadTitle()
        }
    }

    /** „Název inzerátu · Protistrana: poslední zpráva“. */
    private fun conversationLine(c: JsonObject): String {
        val listingTitle = J.str(c, "listingTitle")
            .ifEmpty { getString(R.string.chat_listing_fallback, J.lng(c, "listingId")) }
        val other = J.str(c, "otherDisplayName").ifEmpty { getString(R.string.chat_other) }
        val last = c.get("lastMessage")?.takeIf { it.isJsonObject }?.asJsonObject
        val preview = if (last == null) {
            getString(R.string.chat_no_messages)
        } else {
            val who = if (isMine(last)) getString(R.string.chat_me) else other
            "$who: ${J.str(last, "bodyText")}"
        }
        val line = "$listingTitle · $other\n$preview"
        val myId = client.userId() ?: return line
        val unread = Alerts.isUnread(c, myId) { conv -> Alerts.seenMessageId(this, myId, conv) }
        return if (unread) getString(R.string.chat_unread_mark, line) else line
    }

    // ---------- vlákno ----------

    private fun openConversation(convId: Long) {
        openConv = convId
        newestMessageId = -1L
        msgLines.clear()
        msgAdapter.notifyDataSetChanged()
        list.visibility = View.GONE
        threadBox.visibility = View.VISIBLE
        updateThreadTitle()
        // Název inzerátu a jméno protistrany bereme ze souhrnu; když ještě není, načteme ho.
        if (convs.isEmpty()) loadList(silent = true)
        loadMessages(silent = false)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, THREAD_POLL_MS)
    }

    private fun closeConversation() {
        threadBox.visibility = View.GONE
        list.visibility = View.VISIBLE
        openConv = -1
        loadList(silent = true)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, LIST_POLL_MS)
    }

    private fun updateThreadTitle() {
        val summary = convs.firstOrNull { J.lng(it, "conversationId") == openConv }
        title.text = if (summary == null) {
            getString(R.string.conversation_title, openConv)
        } else {
            val listingTitle = J.str(summary, "listingTitle")
                .ifEmpty { getString(R.string.chat_listing_fallback, J.lng(summary, "listingId")) }
            val other = J.str(summary, "otherDisplayName")
            if (other.isEmpty()) listingTitle else "$listingTitle · $other"
        }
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
            if (newest == newestMessageId && msgLines.isNotEmpty()) return@request
            val firstLoad = newestMessageId == -1L
            newestMessageId = newest

            val other = convs.firstOrNull { J.lng(it, "conversationId") == convId }
                ?.let { J.str(it, "otherDisplayName") }
                .orEmpty()
                .ifEmpty { getString(R.string.chat_other) }
            msgLines.clear()
            // API vrací nejnovější zprávu první — otočíme pro čtení.
            items.asReversed().forEach { m ->
                val who = if (isMine(m)) getString(R.string.chat_me) else other
                msgLines.add("$who: ${J.str(m, "bodyText")}")
            }
            msgAdapter.notifyDataSetChanged()
            if (firstLoad && msgLines.isNotEmpty()) messages.setSelection(msgLines.size - 1)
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
                    messages.post { if (msgLines.isNotEmpty()) messages.setSelection(msgLines.size - 1) }
                }
            },
        )
    }

    private fun isMine(message: JsonObject): Boolean {
        val me = client.userId()
        return me != null && me == J.lng(message, "senderId")
    }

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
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
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.ChatTime
import cz.bazar.android.util.J
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Chat: seznam konverzací a vlákno s bublinami zpráv (vlastní vpravo, cizí vlevo).
 * Rychlé odpovědi se řídí rolí (kupující × prodejce), načítají se i starší zprávy
 * a nové zprávy se dotahují pollingem — stejné chování jako web `Chat.tsx`.
 */
class ChatActivity : AppCompatActivity() {

    private data class Line(val id: Long, val text: String, val mine: Boolean, val time: String)

    private lateinit var client: BazarClient
    private lateinit var list: ListView
    private lateinit var listBox: View
    private lateinit var messages: ListView
    private lateinit var threadBox: View
    private lateinit var title: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: Button
    private lateinit var btnOpenListing: View
    private lateinit var btnLoadOlder: View
    private var openConv = -1L

    private var newestMessageId = -1L
    private var messagesInFlight = false
    private var listInFlight = false
    private var rolesLoaded = false
    private var rolesLoading = false
    private var loadingOlder = false
    private var hasOlder = false

    private val convs = ArrayList<JsonObject>()
    private val buyerIds = HashMap<Long, Long>()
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
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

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
        btnOpenListing = findViewById(R.id.btn_open_listing)
        btnLoadOlder = findViewById(R.id.btn_load_older)

        list.adapter = convAdapter
        list.emptyView = findViewById(R.id.list_empty)
        messages.adapter = msgAdapter
        messages.emptyView = findViewById(R.id.msgs_empty)

        list.setOnItemClickListener { _, _, position, _ ->
            convs.getOrNull(position)?.let { openConversation(J.lng(it, "conversationId")) }
        }
        btnOpenListing.setOnClickListener {
            val listingId = currentSummary()?.let { J.lng(it, "listingId") } ?: 0L
            if (listingId > 0) DetailActivity.open(this, listingId)
        }
        title.setOnClickListener {
            val listingId = currentSummary()?.let { J.lng(it, "listingId") } ?: 0L
            if (isThreadOpen() && listingId > 0) DetailActivity.open(this, listingId)
        }
        btnLoadOlder.setOnClickListener { loadOlder() }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isThreadOpen()) closeConversation()
                    else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        sendButton.setOnClickListener { send() }

        // Po otočení telefonu platí naposledy otevřená konverzace (i „žádná“ —
        // uživatel mohl vlákno z odkazu zavřít), jinak ta z odkazu.
        val conv = if (savedInstanceState?.containsKey(STATE_OPEN_CONV) == true) {
            savedInstanceState.getLong(STATE_OPEN_CONV)
        } else {
            intent.getLongExtra("conv", -1)
        }
        if (conv >= 0) openConversation(conv) else showList()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Rozepsanou zprávu obnoví pole samo (má id), stačí si pamatovat otevřené vlákno.
        outState.putLong(STATE_OPEN_CONV, openConv)
    }

    override fun onResume() {
        super.onResume()
        if (!::list.isInitialized) return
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
        title.text = getString(R.string.chats)
        title.contentDescription = null
        btnOpenListing.visibility = View.GONE
        btnLoadOlder.visibility = View.GONE
        renderQuickReplies()
    }

    private fun loadList(silent: Boolean) {
        if (listInFlight) return
        listInFlight = true
        request(
            client.api().conversationSummary(),
            silent = silent,
            errFallback = getString(R.string.chat_error_conversations),
            done = { listInFlight = false },
        ) { body ->
            convs.clear()
            convs.addAll(J.data(body))
            convAdapter.notifyDataSetChanged()
            if (!rolesLoaded && !rolesLoading) loadConversationRoles()
            if (isThreadOpen()) {
                updateThreadTitle()
                renderQuickReplies()
            }
        }
    }

    /** Mapa conversationId → buyerId, aby šlo určit roli pro rychlé odpovědi. */
    private fun loadConversationRoles() {
        if (rolesLoading || rolesLoaded) return
        rolesLoading = true
        client.api().conversations().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (response.isSuccessful && body != null) {
                    buyerIds.clear()
                    for (c in J.data(body)) buyerIds[J.lng(c, "id")] = J.lng(c, "buyerId")
                    rolesLoaded = true
                }
                rolesLoading = false
                if (isThreadOpen()) {
                    updateThreadTitle()
                    renderQuickReplies()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                rolesLoading = false
            }
        })
    }

    // ---------- vlákno ----------

    private fun openConversation(convId: Long) {
        openConv = convId
        newestMessageId = -1L
        hasOlder = false
        loadingOlder = false
        lines.clear()
        msgAdapter.notifyDataSetChanged()
        listBox.visibility = View.GONE
        threadBox.visibility = View.VISIBLE
        btnLoadOlder.visibility = View.GONE
        updateThreadTitle()
        renderQuickReplies()
        if (!rolesLoaded) loadConversationRoles()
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
        btnOpenListing.visibility = if (isThreadOpen()) View.VISIBLE else View.GONE
        val summary = currentSummary()
        if (summary == null) {
            title.text = getString(R.string.conversation_title, openConv)
            return
        }
        val myId = client.userId()
        val buyerId = buyerIds[openConv]
        val roleLabel = when {
            myId != null && buyerId != null && myId == buyerId -> getString(R.string.role_seller)
            buyerId != null -> getString(R.string.role_buyer)
            else -> null
        }
        val other = J.str(summary, "otherDisplayName").ifEmpty { getString(R.string.chat_other) }
        val listing = listingTitle(summary)
        title.text = if (roleLabel != null) "$roleLabel: $other · $listing" else listing
        title.contentDescription = "${title.text}. ${getString(R.string.chat_open_listing)}"
    }

    /** Rychlé odpovědi podle role v konverzaci; prodejce nikdy nevidí otázky kupujícího. */
    private fun renderQuickReplies() {
        val box = findViewById<LinearLayout>(R.id.quick_replies)
        box.removeAllViews()
        if (!isThreadOpen()) return
        val myId = client.userId() ?: return
        val buyerId = buyerIds[openConv]
        if (buyerId == null) {
            if (!rolesLoaded) loadConversationRoles()
            return
        }
        val replies = Catalog.quickReplies(this, buyer = myId == buyerId)
        val pad = dp(12)
        for (reply in replies) {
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

    private fun loadMessages(silent: Boolean) {
        if (messagesInFlight || !isThreadOpen()) return
        messagesInFlight = true
        val convId = openConv
        request(
            client.api().messages(convId, null, MESSAGE_PAGE),
            silent = silent,
            errFallback = getString(R.string.chat_error_messages),
            done = { messagesInFlight = false },
        ) { page ->
            if (convId != openConv) return@request
            val items = J.data(page)
            val newest = items.firstOrNull()?.let { J.lng(it, "id") } ?: -1L
            val myId = client.userId()
            if (myId != null) Alerts.markConversationSeen(this, myId, convId, newest)
            if (newest == newestMessageId && lines.isNotEmpty()) return@request
            val firstLoad = newestMessageId == -1L
            newestMessageId = newest

            val incoming = items.asReversed().map { toLine(it) }
            if (firstLoad) {
                hasOlder = J.nextCursor(page) != null
                btnLoadOlder.visibility = if (hasOlder) View.VISIBLE else View.GONE
                lines.clear()
                lines.addAll(incoming)
            } else {
                val byId = LinkedHashMap<Long, Line>()
                for (l in lines) byId[l.id] = l
                for (l in incoming) byId[l.id] = l
                lines.clear()
                lines.addAll(byId.values.sortedBy { it.id })
            }
            msgAdapter.notifyDataSetChanged()
            if (firstLoad && lines.isNotEmpty()) messages.setSelection(lines.size - 1)
        }
    }

    private fun loadOlder() {
        if (!hasOlder || loadingOlder || !isThreadOpen()) return
        val oldestId = lines.firstOrNull()?.id ?: return
        loadingOlder = true
        btnLoadOlder.isEnabled = false
        findViewById<TextView>(R.id.btn_load_older).text = getString(R.string.loading)
        val convId = openConv
        client.api().messages(convId, oldestId, MESSAGE_PAGE).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadingOlder = false
                    val btn = findViewById<TextView>(R.id.btn_load_older)
                    btn.isEnabled = true
                    btn.text = getString(R.string.load_older_messages)
                    if (convId != openConv) return@runOnUiThread
                    val body = response.body()
                    if (!response.isSuccessful || body == null) return@runOnUiThread
                    val older = J.data(body).asReversed().map { toLine(it) }
                    hasOlder = J.nextCursor(body) != null
                    btnLoadOlder.visibility = if (hasOlder) View.VISIBLE else View.GONE
                    val byId = LinkedHashMap<Long, Line>()
                    for (l in older) byId[l.id] = l
                    for (l in lines) byId[l.id] = l
                    lines.clear()
                    lines.addAll(byId.values.sortedBy { it.id })
                    msgAdapter.notifyDataSetChanged()
                    if (older.isNotEmpty()) messages.setSelection(older.size)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    loadingOlder = false
                    if (!isFinishing && !isDestroyed) {
                        val btn = findViewById<TextView>(R.id.btn_load_older)
                        btn.isEnabled = true
                        btn.text = getString(R.string.load_older_messages)
                    }
                }
            }
        })
    }

    private fun toLine(m: JsonObject): Line = Line(
        id = J.lng(m, "id"),
        text = J.str(m, "bodyText"),
        mine = isMine(m),
        time = ChatTime.format(J.str(m, "sentAt")),
    )

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || !isThreadOpen()) return
        sendButton.isEnabled = false
        client.api().message(mapOf("conversationId" to openConv, "bodyText" to text)).enqueue(
            object : Ui<JsonObject>(this, getString(R.string.chat_error_send)) {
                override fun settle() {
                    sendButton.isEnabled = true
                }

                override fun ok(body: JsonObject) {
                    input.setText("")
                    loadMessages(silent = false)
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

    private inner class MessageAdapter : BaseAdapter() {
        private val maxBubbleWidth get() = (resources.displayMetrics.widthPixels * 0.78).toInt()

        override fun getCount(): Int = lines.size
        override fun getItem(position: Int): Any = lines[position]
        override fun getItemId(position: Int): Long = lines[position].id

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
        private const val STATE_OPEN_CONV = "chat_open_conv"

        fun openThread(ctx: Context, convId: Long) {
            ctx.startActivity(
                Intent(ctx, ChatActivity::class.java).putExtra("conv", convId),
            )
        }
    }
}
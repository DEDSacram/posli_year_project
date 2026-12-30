package cz.bazar.android.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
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
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Alerts
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.ChatTime
import cz.bazar.android.util.Czk
import cz.bazar.android.util.J
import cz.bazar.android.util.Realtime
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.math.BigDecimal

/**
 * Chat: seznam konverzací a vlákno se zprávami, strukturovanými cenovými
 * nabídkami, systémovými událostmi („Dokončeno“), rezervací kupujícímu,
 * hodnocením protistrany a nahlášením konverzace — jako web `Chat.tsx`.
 */
class ChatActivity : AppCompatActivity() {

    private data class Line(
        val id: Long,
        val text: String,
        val mine: Boolean,
        val time: String,
        val kind: String,
        val offerPrice: BigDecimal?,
        val offerStatus: String,
    )

    private lateinit var client: BazarClient
    private lateinit var list: ListView
    private lateinit var listBox: View
    private lateinit var messages: ListView
    private lateinit var threadBox: View
    private lateinit var title: TextView
    private lateinit var convRating: TextView
    private lateinit var btnProfile: MaterialButton
    private lateinit var btnReport: MaterialButton
    private lateinit var txBanner: TextView
    private lateinit var btnReserveBuyer: MaterialButton
    private lateinit var reservationActions: View
    private lateinit var btnConfirmSale: MaterialButton
    private lateinit var btnCancelReservation: MaterialButton
    private lateinit var offerRow: View
    private lateinit var offerInput: EditText
    private lateinit var input: EditText
    private lateinit var sendButton: Button
    private lateinit var btnOpenListing: View
    private lateinit var btnLoadOlder: View
    private var openConv = -1L

    private var newestMessageId = -1L
    private var messagesInFlight = false
    private var listInFlight = false
    private var detailInFlight = false
    private var detailTick = 0
    private var rolesLoaded = false
    private var rolesLoading = false
    private var loadingOlder = false
    private var hasOlder = false
    private var detail: JsonObject? = null

    private val convs = ArrayList<JsonObject>()
    private val buyerIds = HashMap<Long, Long>()
    private val lines = ArrayList<Line>()
    private val convAdapter = ConversationAdapter()
    private val msgAdapter = MessageAdapter()

    private val realtimeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadList(silent = true)
            if (isThreadOpen()) {
                loadDetail(openConv)
                loadMessages(silent = true)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (isThreadOpen()) {
                loadMessages(silent = true)
                if (++detailTick % 3 == 0) loadDetail(openConv)
            } else loadList(silent = true)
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
        convRating = findViewById(R.id.conv_rating)
        btnProfile = findViewById(R.id.btn_profile)
        btnReport = findViewById(R.id.btn_report)
        txBanner = findViewById(R.id.tx_banner)
        btnReserveBuyer = findViewById(R.id.btn_reserve_buyer)
        reservationActions = findViewById(R.id.reservation_actions)
        btnConfirmSale = findViewById(R.id.btn_confirm_sale)
        btnCancelReservation = findViewById(R.id.btn_cancel_reservation)
        offerRow = findViewById(R.id.offer_row)
        offerInput = findViewById(R.id.offer_input)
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
            val listingId = (detail?.let { J.lng(J.obj(it, "listing"), "id") } ?: 0L)
                .takeIf { it > 0 } ?: currentSummary()?.let { J.lng(it, "listingId") } ?: 0L
            if (listingId > 0) DetailActivity.open(this, listingId)
        }
        title.setOnClickListener {
            val listingId = (detail?.let { J.lng(J.obj(it, "listing"), "id") } ?: 0L)
                .takeIf { it > 0 } ?: currentSummary()?.let { J.lng(it, "listingId") } ?: 0L
            if (isThreadOpen() && listingId > 0) DetailActivity.open(this, listingId)
        }
        btnLoadOlder.setOnClickListener { loadOlder() }
        btnProfile.setOnClickListener {
            otherUserId()?.let { if (it > 0) ProfileActivity.open(this, it) }
        }
        btnReport.setOnClickListener { showReportDialog() }
        btnReserveBuyer.setOnClickListener { confirmReserveBuyer() }
        btnConfirmSale.setOnClickListener { confirmCompleteSale() }
        btnCancelReservation.setOnClickListener { confirmCancelReservation() }
        findViewById<View>(R.id.btn_offer_chat).setOnClickListener { sendOfferFromChat() }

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

        val conv = if (savedInstanceState?.containsKey(STATE_OPEN_CONV) == true) {
            savedInstanceState.getLong(STATE_OPEN_CONV)
        } else {
            intent.getLongExtra("conv", -1)
        }
        if (conv >= 0) openConversation(conv) else showList()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_OPEN_CONV, openConv)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            realtimeReceiver,
            IntentFilter(Realtime.ACTION_EVENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(realtimeReceiver)
        } catch (_: Exception) {
            // nebyl zaregistrován
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!::list.isInitialized) return
        Realtime.connect(this)
        if (isThreadOpen()) {
            loadDetail(openConv)
            loadMessages(silent = false)
        } else loadList(silent = false)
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

    private fun otherUserId(): Long? {
        val d = detail
        if (d != null) {
            val other = J.obj(d, "otherUser")
            val id = J.lng(other, "id")
            if (id > 0) return id
            val b = J.lng(d, "buyerId")
            val s = J.lng(d, "sellerId")
            val me = client.userId()
            if (me != null) return if (me == b) s else b
        }
        return currentSummary()?.let { J.lng(it, "otherUserId") }?.takeIf { it > 0 }
            ?: buyerIds[openConv]?.let { b -> client.userId()?.let { me -> if (me == b) 0L else b } }
    }

    private fun buyerIdFor(convId: Long): Long? {
        detail?.let { d ->
            val id = J.lng(d, "buyerId")
            if (id > 0 && convId == openConv) return id
        }
        val summary = convs.firstOrNull { J.lng(it, "conversationId") == convId }
        if (summary != null && summary.has("buyerId")) {
            val id = J.lng(summary, "buyerId")
            if (id > 0) return id
        }
        return buyerIds[convId]
    }

    private fun isSellerFor(convId: Long): Boolean {
        val myId = client.userId() ?: return false
        val buyerId = buyerIdFor(convId) ?: return false
        return myId != buyerId
    }

    private fun listingObj(): JsonObject? {
        val d = detail ?: return null
        if (!d.has("listing") || d.get("listing").isJsonNull) return null
        return J.obj(d, "listing")
    }

    private fun listingIsActive(): Boolean =
        J.str(listingObj(), "status").ifEmpty { "active" } == "active"

    private fun currentListingTitle(): String {
        val title = J.str(listingObj(), "title")
        if (title.isNotBlank()) return title
        return currentSummary()?.let { listingTitle(it) }
            ?: getString(R.string.chat_listing_fallback, J.lng(detail, "listingId"))
    }

    private fun otherDisplayName(): String {
        val d = detail
        if (d != null) {
            val name = J.str(J.obj(d, "otherUser"), "displayName")
            if (name.isNotBlank()) return name
        }
        return currentSummary()?.let { otherName(it) } ?: getString(R.string.chat_other)
    }

    private fun activeReservation(): JsonObject? {
        val d = detail ?: return null
        if (!d.has("activeReservation") || d.get("activeReservation").isJsonNull) return null
        val tx = J.obj(d, "activeReservation")
        return if (J.lng(tx, "id") > 0) tx else null
    }

    // ---------- seznam konverzací ----------

    private fun showList() {
        threadBox.visibility = View.GONE
        listBox.visibility = View.VISIBLE
        title.text = getString(R.string.chats)
        title.contentDescription = null
        convRating.visibility = View.GONE
        btnOpenListing.visibility = View.GONE
        btnProfile.visibility = View.GONE
        btnReport.visibility = View.GONE
        btnLoadOlder.visibility = View.GONE
        detail = null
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
            for (c in convs) {
                val id = J.lng(c, "conversationId")
                if (c.has("buyerId")) buyerIds[id] = J.lng(c, "buyerId")
            }
            if (!rolesLoaded && !rolesLoading) loadConversationRoles()
            if (isThreadOpen()) {
                updateThreadTitle()
                renderQuickReplies()
            }
        }
    }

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
        detail = null
        detailInFlight = false
        lines.clear()
        msgAdapter.notifyDataSetChanged()
        listBox.visibility = View.GONE
        threadBox.visibility = View.VISIBLE
        btnLoadOlder.visibility = View.GONE
        txBanner.visibility = View.GONE
        btnReserveBuyer.visibility = View.GONE
        reservationActions.visibility = View.GONE
        offerRow.visibility = View.GONE
        convRating.visibility = View.GONE
        btnReport.visibility = View.VISIBLE
        updateThreadTitle()
        renderQuickReplies()
        if (!rolesLoaded) loadConversationRoles()
        if (convs.isEmpty()) loadList(silent = true)
        loadDetail(convId)
        loadMessages(silent = false)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, THREAD_POLL_MS)
    }

    private fun closeConversation() {
        openConv = -1
        detail = null
        showList()
        loadList(silent = true)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, LIST_POLL_MS)
    }

    private fun loadDetail(convId: Long) {
        if (detailInFlight || !isThreadOpen()) return
        detailInFlight = true
        client.api().conversationDetail(convId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    detailInFlight = false
                    if (isFinishing || isDestroyed || convId != openConv) return@runOnUiThread
                    if (response.isSuccessful) {
                        val body = response.body()
                        if (body != null) detail = body
                    }
                    renderThreadState()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread { detailInFlight = false }
            }
        })
    }

    private fun renderThreadState() {
        if (!isThreadOpen()) return
        val d = detail
        val isSeller = isSellerFor(openConv)
        val otherId = otherUserId()
        btnProfile.visibility = if (otherId != null && otherId > 0) View.VISIBLE else View.GONE
        btnOpenListing.visibility = View.VISIBLE
        btnReport.visibility = View.VISIBLE

        val summary = currentSummary()
        val other = d?.let { J.str(J.obj(it, "otherUser"), "displayName") }
            ?.takeIf { it.isNotBlank() } ?: otherName(summary)
        if (otherId != null && otherId > 0) {
            SellerInfoCache.rating(client, otherId) { r ->
                if (isFinishing || isDestroyed || otherId != otherUserId()) return@rating
                val roleLabel = getString(if (isSeller) R.string.role_buyer else R.string.role_seller)
                val avg = if (isSeller) r?.buyerAverage ?: 0.0 else r?.average ?: 0.0
                val count = if (isSeller) r?.buyerCount ?: 0 else r?.count ?: 0
                convRating.text = if (r != null && count > 0) {
                    getString(
                        R.string.chat_rating_value,
                        roleLabel,
                        SellerInfoCache.formatRating(avg),
                        count,
                    )
                } else {
                    getString(R.string.chat_rating_empty, roleLabel)
                }
                convRating.visibility = View.VISIBLE
            }
        }

        val tx = d?.let { if (it.has("transaction") && !it.get("transaction").isJsonNull) J.obj(it, "transaction") else null }
        val reservation = activeReservation()
        val reservationConfirmed = reservation != null && J.bool(reservation, "confirmed")
        val txStatus = J.str(tx, "status")
        if (tx != null && J.lng(tx, "id") > 0 && txStatus == "completed") {
            val price = J.price(J.dec(tx, "priceCzk"))
            txBanner.text = if (isSeller) {
                getString(R.string.chat_completed_seller, price, other)
            } else {
                getString(R.string.chat_completed_buyer, price, other)
            }
            txBanner.setBackgroundResource(R.drawable.bg_box_green_bg)
            txBanner.setTextColor(ContextCompat.getColor(this, R.color.green_dark))
            txBanner.visibility = View.VISIBLE
        } else if (reservation != null) {
            val price = J.price(J.dec(reservation, "priceCzk"))
            val reservedForThis = J.lng(reservation, "buyerId") == J.lng(d, "buyerId")
            if (!reservationConfirmed) {
                txBanner.text = getString(R.string.chat_reserved_pending, price)
                txBanner.setBackgroundResource(R.drawable.bg_box_amber_bg)
                txBanner.setTextColor(ContextCompat.getColor(this, R.color.amber_dark))
            } else {
                txBanner.text = when {
                    reservedForThis && isSeller -> getString(R.string.chat_reserved_for_buyer, price, other)
                    reservedForThis -> getString(R.string.chat_reserved_for_me, price)
                    else -> getString(R.string.chat_reserved_other, price)
                }
                txBanner.setBackgroundResource(R.drawable.bg_box_blue_bg)
                txBanner.setTextColor(ContextCompat.getColor(this, R.color.navy))
            }
            txBanner.visibility = View.VISIBLE
        } else {
            txBanner.visibility = View.GONE
        }

        val listing = listingObj()
        val listingActive = listingIsActive()
        val sameBuyer = reservation != null && d != null &&
                J.lng(reservation, "buyerId") == J.lng(d, "buyerId")
        val reservedForThisConfirmed = sameBuyer && reservationConfirmed
        val pendingForThis = sameBuyer && !reservationConfirmed
        if (isSeller && listingActive && !reservedForThisConfirmed && d != null) {
            val price = J.price(J.dec(reservation ?: listing, "priceCzk"))
            btnReserveBuyer.text = when {
                pendingForThis -> getString(R.string.chat_confirm_reservation_price, price)
                reservation != null -> getString(R.string.chat_reserve_buyer_reassign)
                else -> getString(R.string.chat_reserve_buyer_price, price)
            }
            btnReserveBuyer.visibility = View.VISIBLE
        } else {
            btnReserveBuyer.visibility = View.GONE
        }

        val actions = d?.let {
            if (it.has("reservationActions") && it.get("reservationActions").isJsonObject) {
                J.obj(it, "reservationActions")
            } else null
        }
        val canConfirmSale = reservation != null && J.bool(actions, "canConfirmSale")
        val canCancelReservation = reservation != null && J.bool(actions, "canCancelReservation")
        btnConfirmSale.visibility = if (canConfirmSale) View.VISIBLE else View.GONE
        btnCancelReservation.visibility = if (canCancelReservation) View.VISIBLE else View.GONE
        reservationActions.visibility = if (canConfirmSale || canCancelReservation) View.VISIBLE else View.GONE

        offerRow.visibility = if (!isSeller && listingActive && d != null) View.VISIBLE else View.GONE
        updateThreadTitle()
        msgAdapter.notifyDataSetChanged()
    }

    private fun updateThreadTitle() {
        btnOpenListing.visibility = if (isThreadOpen()) View.VISIBLE else View.GONE
        val summary = currentSummary()
        if (summary == null && detail == null) {
            title.text = getString(R.string.conversation_title, openConv)
            return
        }
        val myId = client.userId()
        val buyerId = buyerIdFor(openConv)
        val roleLabel = when {
            myId != null && buyerId != null && myId == buyerId -> getString(R.string.role_seller)
            buyerId != null -> getString(R.string.role_buyer)
            else -> null
        }
        val other = detail?.let { J.str(J.obj(it, "otherUser"), "displayName") }
            ?.takeIf { it.isNotBlank() } ?: J.str(summary, "otherDisplayName").ifEmpty { getString(R.string.chat_other) }
        val listing = detail?.let { J.str(J.obj(it, "listing"), "title") }
            ?.takeIf { it.isNotBlank() } ?: summary?.let { listingTitle(it) }.orEmpty()
        val price = detail?.let { J.dec(J.obj(it, "listing"), "priceCzk") }?.let { J.price(it) }.orEmpty()
        val status = J.str(listingObj(), "status").ifEmpty { "active" }
        val statusSuffix = if (detail != null && status != "active") " (${Catalog.listingStatusLabel(this, status)})" else ""
        val priceSuffix = if (price.isNotEmpty()) " · $price" else ""
        title.text = if (roleLabel != null) "$roleLabel: $other · $listing$priceSuffix$statusSuffix"
        else "$listing$priceSuffix$statusSuffix"
        title.contentDescription = "${title.text}. ${getString(R.string.chat_open_listing)}"
    }

    private fun renderQuickReplies() {
        val box = findViewById<LinearLayout>(R.id.quick_replies)
        box.removeAllViews()
        if (!isThreadOpen()) return
        val myId = client.userId() ?: return
        val buyerId = buyerIdFor(openConv)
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
        kind = J.str(m, "kind").ifEmpty { "user" },
        offerPrice = J.dec(m, "offerPriceCzk"),
        offerStatus = J.str(m, "offerStatus"),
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

    private fun sendOfferFromChat() {
        if (!isThreadOpen()) return
        val price = Czk.parse(offerInput.text.toString())
        if (price == null || !Czk.inRange(price)) {
            Toast.makeText(this, R.string.offer_required, Toast.LENGTH_LONG).show()
            return
        }
        val listing = listingObj()
        val itemTitle = J.str(listing, "title").ifEmpty {
            currentSummary()?.let { listingTitle(it) } ?: getString(R.string.chat_listing_fallback, J.lng(detail, "listingId"))
        }
        val text = getString(R.string.msg_offer, J.price(price), itemTitle)
        val button = findViewById<MaterialButton>(R.id.btn_offer_chat)
        button.isEnabled = false
        val payload = mapOf<String, Any>(
            "conversationId" to openConv,
            "bodyText" to text,
            "offerPriceCzk" to price,
        )
        client.api().message(payload).enqueue(object : Ui<JsonObject>(this, getString(R.string.chat_error_send)) {
            override fun settle() {
                button.isEnabled = true
            }

            override fun ok(body: JsonObject) {
                offerInput.setText("")
                loadMessages(silent = false)
                messages.post { if (lines.isNotEmpty()) messages.setSelection(lines.size - 1) }
            }
        })
    }

    private fun showReportDialog() {
        if (!isThreadOpen()) return
        val dp = { v: Int -> Widgets.dp(this, v) }
        val inputView = EditText(this).apply {
            hint = getString(R.string.chat_report_hint)
            textSize = 14f
            minLines = 3
            gravity = Gravity.TOP
            background = ContextCompat.getDrawable(this@ChatActivity, R.drawable.bg_input)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            filters = arrayOf(InputFilter.LengthFilter(1000))
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(inputView)
        }
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.chat_report_title))
            .setView(wrapper)
            .setPositiveButton(getString(R.string.chat_report_submit), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val reason = inputView.text.toString().trim()
                if (reason.isEmpty()) {
                    Toast.makeText(this, R.string.report_reason_required, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                client.api().report(
                    mapOf("targetType" to "chat", "targetId" to openConv, "reason" to reason),
                ).enqueue(object : Ui<JsonObject>(this@ChatActivity, getString(R.string.chat_report_error)) {
                    override fun ok(body: JsonObject) {
                        dialog.dismiss()
                        Toast.makeText(this@ChatActivity, R.string.chat_report_sent, Toast.LENGTH_SHORT).show()
                    }

                    override fun httpError(response: Response<JsonObject>) {
                        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                        super.httpError(response)
                    }
                })
            }
        }
        dialog.show()
    }

    private fun confirmReserveBuyer() {
        if (!isThreadOpen()) return
        val listing = listingObj()
        val reservation = activeReservation()
        val d = detail
        val pendingForThis = reservation != null && d != null &&
                J.lng(reservation, "buyerId") == J.lng(d, "buyerId") && !J.bool(reservation, "confirmed")
        val price = J.price(J.dec(reservation ?: listing, "priceCzk"))
        val other = otherDisplayName()
        val title = if (pendingForThis) getString(R.string.chat_confirm_reservation_title)
        else getString(R.string.chat_reserve_title)
        val message = if (pendingForThis) {
            getString(R.string.chat_confirm_reservation_message, price, other)
        } else if (reservation != null) {
            getString(R.string.chat_reserve_confirm_reassign, other, price)
        } else {
            getString(R.string.chat_reserve_confirm, other, price)
        }
        val positiveLabel = if (pendingForThis) getString(R.string.chat_confirm_reservation_btn)
        else getString(R.string.chat_reserve_confirm_btn)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveLabel) { _, _ ->
                val button = btnReserveBuyer
                button.isEnabled = false
                val call = if (pendingForThis) {
                    client.api().confirmReservation(J.lng(reservation!!, "id"))
                } else {
                    client.api().reserveForBuyer(openConv)
                }
                call.enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
                    override fun settle() {
                        button.isEnabled = true
                    }

                    override fun ok(body: JsonObject) {
                        Toast.makeText(
                            this@ChatActivity,
                            if (pendingForThis) R.string.chat_reservation_confirmed_done else R.string.chat_reserved_done,
                            Toast.LENGTH_SHORT,
                        ).show()
                        val convId = openConv
                        loadDetail(convId)
                        loadMessages(silent = false)
                        loadList(silent = true)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun confirmCompleteSale() {
        if (!isThreadOpen()) return
        val reservation = activeReservation() ?: return
        val txId = J.lng(reservation, "id")
        val price = J.price(J.dec(reservation, "priceCzk"))
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chat_confirm_sale_title)
            .setMessage(getString(
                R.string.chat_confirm_sale_message,
                currentListingTitle(),
                otherDisplayName(),
                price,
            ))
            .setPositiveButton(getString(R.string.chat_confirm_sale_btn, price)) { _, _ ->
                client.api().completeReservation(txId).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
                    override fun ok(body: JsonObject) {
                        Toast.makeText(this@ChatActivity, R.string.deal_done, Toast.LENGTH_SHORT).show()
                        val convId = openConv
                        loadDetail(convId)
                        loadMessages(silent = false)
                        loadList(silent = true)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun confirmCancelReservation() {
        if (!isThreadOpen()) return
        val reservation = activeReservation() ?: return
        val txId = J.lng(reservation, "id")
        val price = J.price(J.dec(reservation, "priceCzk"))
        val message = if (isSellerFor(openConv)) {
            getString(R.string.chat_cancel_reservation_seller_message, currentListingTitle(), otherDisplayName(), price)
        } else {
            getString(R.string.chat_cancel_reservation_buyer_message, currentListingTitle(), price)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chat_cancel_reservation_title)
            .setMessage(message)
            .setPositiveButton(R.string.cancel_reservation) { _, _ ->
                client.api().cancelReservation(txId).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
                    override fun ok(body: JsonObject) {
                        Toast.makeText(this@ChatActivity, R.string.reservation_cancelled, Toast.LENGTH_SHORT).show()
                        val convId = openConv
                        loadDetail(convId)
                        loadMessages(silent = false)
                        loadList(silent = true)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun confirmAcceptOffer(line: Line) {
        if (!isThreadOpen()) return
        val priceText = Czk.format(line.offerPrice)
        val other = otherDisplayName()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.chat_offer_accept_title, priceText))
            .setMessage(getString(R.string.chat_offer_accept_message, priceText, other))
            .setPositiveButton(getString(R.string.chat_offer_accept_confirm)) { _, _ ->
                client.api().acceptOffer(openConv, line.id).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
                    override fun ok(body: JsonObject) {
                        Toast.makeText(this@ChatActivity, getString(R.string.chat_offer_accepted_toast, priceText), Toast.LENGTH_SHORT).show()
                        val convId = openConv
                        loadDetail(convId)
                        loadMessages(silent = false)
                        loadList(silent = true)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun confirmRejectOffer(line: Line) {
        if (!isThreadOpen()) return
        val priceText = Czk.format(line.offerPrice)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.chat_offer_reject_title, priceText))
            .setMessage(getString(R.string.chat_offer_reject_message, priceText))
            .setPositiveButton(getString(R.string.chat_offer_reject_confirm)) { _, _ ->
                client.api().rejectOffer(openConv, line.id).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
                    override fun ok(body: JsonObject) {
                        Toast.makeText(this@ChatActivity, R.string.chat_offer_rejected_toast, Toast.LENGTH_SHORT).show()
                        val convId = openConv
                        loadDetail(convId)
                        loadMessages(silent = false)
                        loadList(silent = true)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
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
                val preview = if (J.str(last, "kind") == "offer") {
                    val p = J.dec(last, "offerPriceCzk")
                    getString(R.string.chat_offer_preview, if (p != null) J.price(p) else "")
                } else J.str(last, "bodyText")
                "$who: $preview"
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
        override fun getViewTypeCount(): Int = 3
        override fun getItemViewType(position: Int): Int = when (lines[position].kind) {
            "system" -> 2
            "offer" -> 1
            else -> 0
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val line = lines[position]
            return when (line.kind) {
                "system" -> systemView(line)
                "offer" -> offerView(line)
                else -> userView(line, convertView, parent)
            }
        }

        private fun userView(line: Line, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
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

        private fun systemView(line: Line): View {
            val completed = line.text.contains("Dokončeno")
            return (Widgets.tv(
                this@ChatActivity,
                line.text,
                12f,
                if (completed) R.color.green_dark else R.color.text_muted,
                completed,
            )).apply {
                gravity = Gravity.CENTER
                background = ContextCompat.getDrawable(
                    this@ChatActivity,
                    if (completed) R.drawable.bg_box_green_bg else R.drawable.bg_box_gray_bg,
                )
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = android.widget.AbsListView.LayoutParams(
                    android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                    android.widget.AbsListView.LayoutParams.WRAP_CONTENT,
                )
            }
        }

        private fun offerView(line: Line): View {
            val isSeller = isSellerFor(openConv)
            val status = line.offerStatus.ifEmpty { "pending" }
            val card = LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@ChatActivity, R.drawable.bg_box_amber_bg)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = android.widget.AbsListView.LayoutParams(
                    android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                    android.widget.AbsListView.LayoutParams.WRAP_CONTENT,
                )
            }
            val header = LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                Widgets.tv(
                    this@ChatActivity,
                    getString(R.string.chat_offer_card_title) + if (line.mine) " " + getString(R.string.chat_offer_mine) else "",
                    12f, R.color.amber_dark, true,
                ),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            val statusText = when (status) {
                "accepted" -> getString(R.string.chat_offer_accepted)
                "rejected" -> getString(R.string.chat_offer_rejected)
                else -> getString(R.string.chat_offer_pending)
            }
            val statusBg = when (status) {
                "accepted" -> R.drawable.bg_chip_green_soft
                "rejected" -> R.drawable.bg_chip_gray_soft
                else -> R.drawable.bg_chip_amber_soft
            }
            val statusFg = when (status) {
                "accepted" -> R.color.green_dark
                else -> R.color.amber_dark
            }
            header.addView(Widgets.badge(this@ChatActivity, statusText, statusBg, statusFg))
            card.addView(header)
            card.addView(Widgets.tv(
                this@ChatActivity,
                Czk.format(line.offerPrice),
                20f, R.color.navydeep, true,
            ).apply { setPadding(0, dp(2), 0, 0) })
            if (line.text.isNotBlank()) {
                card.addView(Widgets.tv(this@ChatActivity, line.text, 12f, R.color.text_muted))
            }
            if (status == "pending" && isSeller) {
                val priceText = Czk.format(line.offerPrice)
                val other = otherDisplayName()
                val actions = LinearLayout(this@ChatActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(6) }
                }
                if (listingIsActive()) {
                    val accept = Widgets.button(
                        this@ChatActivity,
                        getString(R.string.chat_offer_accept_btn),
                        Widgets.Btn.NAVY, small = true,
                    )
                    accept.setOnClickListener { confirmAcceptOffer(line) }
                    actions.addView(accept, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(6) })
                }
                val reject = Widgets.button(
                    this@ChatActivity,
                    getString(R.string.chat_offer_reject_btn),
                    Widgets.Btn.OUTLINE_AMBER, small = true,
                )
                reject.setOnClickListener { confirmRejectOffer(line) }
                actions.addView(reject)
                card.addView(actions)
                if (listingIsActive()) {
                    card.addView(Widgets.tv(
                        this@ChatActivity,
                        getString(R.string.chat_offer_accept_hint, priceText, other),
                        11f, R.color.amber_dark,
                    ).apply { setPadding(0, dp(4), 0, 0) })
                }
            } else if (status == "pending" && !isSeller) {
                card.addView(Widgets.tv(
                    this@ChatActivity,
                    getString(R.string.chat_offer_pending_buyer_note),
                    11f, R.color.amber_dark,
                ).apply { setPadding(0, dp(4), 0, 0) })
            } else if (status == "accepted") {
                card.addView(Widgets.tv(
                    this@ChatActivity,
                    getString(R.string.chat_offer_accepted_note),
                    11f, R.color.green_dark,
                ).apply { setPadding(0, dp(4), 0, 0) })
            } else if (status == "rejected") {
                card.addView(Widgets.tv(
                    this@ChatActivity,
                    getString(R.string.chat_offer_rejected_note),
                    11f, R.color.text_muted,
                ).apply { setPadding(0, dp(4), 0, 0) })
            }
            return card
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
        private const val THREAD_POLL_MS = 4_000L
        private const val LIST_POLL_MS = 15_000L
        private const val MESSAGE_PAGE = 50
        private const val STATE_OPEN_CONV = "chat_open_conv"

        fun openThread(ctx: Context, convId: Long) {
            ctx.startActivity(
                Intent(ctx, ChatActivity::class.java).putExtra("conv", convId),
            )
        }
    }
}

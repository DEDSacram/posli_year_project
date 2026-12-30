package cz.bazar.android.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Dates
import cz.bazar.android.util.J
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Přehled obchodů — souhrn prodejů/nákupů, filtr role, rezervace, hodnocení
 * prodejce, odstoupení od smlouvy (§ 1829 OZ) — jako web `Deals.tsx`.
 */
class DealsActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private lateinit var list: LinearLayout
    private lateinit var emptyBox: View
    private lateinit var progress: TextView
    private lateinit var msg: TextView
    private lateinit var err: TextView
    private lateinit var roleRow: LinearLayout

    private var role = "all"
    private var reservations: List<JsonObject> = emptyList()
    private var items: List<JsonObject> = emptyList()
    private var overview: JsonObject? = null
    private val rights = HashMap<Long, JsonObject>()
    private var loadSeq = 0
    private var loadedOnce = false
    private var firstResume = true

    private var reviewFor: Long? = null
    private var reviewStars = 5

    /**
     * Rozepsaný text recenze. Pole se vytváří v kódu (bez id), takže by ho Android
     * po otočení telefonu ani po obnovení seznamu sám nezachoval.
     */
    private var reviewDraft = ""

    private val roleButtons = LinkedHashMap<String, MaterialButton>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_deals)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        list = findViewById(R.id.list)
        emptyBox = findViewById(R.id.empty_box)
        progress = findViewById(R.id.progress)
        msg = findViewById(R.id.msg)
        err = findViewById(R.id.err)
        roleRow = findViewById(R.id.role_row)

        findViewById<View>(R.id.btn_browse).setOnClickListener {
            MainActivity.openHome(this)
        }

        if (!client.isLoggedIn()) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
            AuthActivity.open(this)
            finish()
            return
        }

        savedInstanceState?.let { state ->
            role = state.getString(STATE_ROLE) ?: role
            reviewFor = state.getLong(STATE_REVIEW_FOR, -1L).takeIf { it > 0L }
            reviewStars = state.getInt(STATE_REVIEW_STARS, 5)
            reviewDraft = state.getString(STATE_REVIEW_DRAFT).orEmpty()
        }

        buildRoleButtons()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ROLE, role)
        reviewFor?.let { outState.putLong(STATE_REVIEW_FOR, it) }
        outState.putInt(STATE_REVIEW_STARS, reviewStars)
        outState.putString(STATE_REVIEW_DRAFT, reviewDraft)
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            return
        }
        if (!client.isLoggedIn()) {
            finish()
            return
        }
        if (loadedOnce) load()
    }

    private fun buildRoleButtons() {
        roleRow.removeAllViews()
        roleButtons.clear()
        val options = listOf("all" to getString(R.string.all), "buyer" to getString(R.string.buys), "seller" to getString(R.string.sells))
        options.forEachIndexed { idx, (key, label) ->
            val button = Widgets.button(this, label, if (role == key) Widgets.Btn.NAVY else Widgets.Btn.OUTLINE_GRAY, small = true)
            button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = Widgets.dp(this@DealsActivity, 6)
            }
            button.setOnClickListener {
                if (role == key) return@setOnClickListener
                role = key
                reviewFor = null
                reviewDraft = ""
                buildRoleButtons()
                load()
            }
            roleButtons[key] = button
            roleRow.addView(button)
        }
    }

    private fun load() {
        val seq = ++loadSeq
        rights.clear()
        val showProgress = !loadedOnce
        if (showProgress) progress.visibility = View.VISIBLE
        var txDone = false
        var resDone = false
        var ovDone = false
        var pendingRes: List<JsonObject>? = null
        var pendingTx: List<JsonObject>? = null
        var pendingOv: JsonObject? = null
        var rightsDone = false

        fun finishIfReady() {
            if (seq != loadSeq) return
            if (!txDone || !resDone || !ovDone) return
            val resList = pendingRes ?: emptyList()
            val txList = pendingTx ?: emptyList()
            val ov = pendingOv
            val candidates = txList.filter {
                J.str(it, "status") == "completed" &&
                        J.str(it, "role") == "buyer" &&
                        J.str(it, "sellerType") == "trader"
            }
            if (!rightsDone) {
                if (candidates.isEmpty()) {
                    rightsDone = true
                    finishIfReady()
                    return
                }
                var remaining = candidates.size
                rights.clear()
                for (t in candidates) {
                    val txId = J.lng(t, "id")
                    client.api().withdrawalRights(txId).enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            val body = response.body()
                            if (response.isSuccessful && body != null) rights[txId] = body
                            if (--remaining == 0) {
                                rightsDone = true
                                runOnUiThread { finishIfReady() }
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            if (--remaining == 0) {
                                rightsDone = true
                                runOnUiThread { finishIfReady() }
                            }
                        }
                    })
                }
                return
            }
            if (seq != loadSeq) return
            reservations = resList
            items = txList
            overview = ov
            loadedOnce = true
            progress.visibility = View.GONE
            renderOverview(ov)
            renderList()
        }

        client.api().myReservations(role).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    if (seq == loadSeq) {
                        resDone = true
                        pendingRes = emptyList()
                        showError(J.errMsg(response, getString(R.string.deals_error_load)))
                        finishIfReady()
                    }
                    return
                }
                resDone = true
                pendingRes = J.data(body)
                finishIfReady()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                if (seq == loadSeq) {
                    resDone = true
                    pendingRes = emptyList()
                    showError(getString(R.string.error_network, t.message))
                    finishIfReady()
                }
            }
        })
        client.api().myTransactions(role).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    if (seq == loadSeq) {
                        txDone = true
                        pendingTx = emptyList()
                        showError(J.errMsg(response, getString(R.string.deals_error_load)))
                        finishIfReady()
                    }
                    return
                }
                txDone = true
                pendingTx = J.data(body)
                finishIfReady()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                if (seq == loadSeq) {
                    txDone = true
                    pendingTx = emptyList()
                    showError(getString(R.string.error_network, t.message))
                    finishIfReady()
                }
            }
        })
        client.api().dealOverview().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (response.isSuccessful && body != null) pendingOv = body
                ovDone = true
                finishIfReady()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                ovDone = true
                finishIfReady()
            }
        })
    }

    private fun renderOverview(ov: JsonObject?) {
        val seller = J.obj(ov, "asSeller")
        val buyer = J.obj(ov, "asBuyer")
        val sellerCompleted = J.lng(seller, "completed")
        val ratingCount = J.lng(seller, "ratingCount")
        val ratingAvg = J.dbl(seller, "ratingAverage", 0.0)
        val reservedSeller = J.lng(seller, "reserved")
        val buyerCompleted = J.lng(buyer, "completed")
        val buyerReserved = J.lng(buyer, "reserved")
        val buyerRatingCount = J.lng(buyer, "ratingCount")
        val buyerRatingAvg = J.dbl(buyer, "ratingAverage", 0.0)

        findViewById<TextView>(R.id.stat_sales_value).text = sellerCompleted.toString()
        findViewById<TextView>(R.id.stat_sales_hint).text = getString(R.string.deals_turnover, J.price(J.dec(seller, "revenueCzk")))

        findViewById<TextView>(R.id.stat_rating_value).text =
            if (ratingCount > 0) SellerInfoCache.formatRating(ratingAvg) else "—"
        findViewById<TextView>(R.id.stat_rating_hint).text =
            if (ratingCount > 0) getString(R.string.deals_rating_count, ratingCount) else getString(R.string.deals_no_rating)

        findViewById<TextView>(R.id.stat_pending_value).text = reservedSeller.toString()
        findViewById<TextView>(R.id.stat_buyer_value).text = buyerCompleted.toString()
        val buyerRatingText = if (buyerRatingCount > 0) SellerInfoCache.formatRating(buyerRatingAvg)
        else getString(R.string.rating_empty)
        findViewById<TextView>(R.id.stat_buyer_hint).text =
            getString(R.string.deals_buyer_hint_rating, buyerReserved, buyerRatingText)

        val line = findViewById<TextView>(R.id.seller_rating_line)
        if (sellerCompleted > 0 || ratingCount > 0) {
            val text = StringBuilder()
            text.append(getString(R.string.deals_your_seller_rating))
            if (ratingCount > 0) {
                text.append("★ ").append(SellerInfoCache.formatRating(ratingAvg))
                    .append(" (${ratingCount}×)")
            } else {
                text.append(getString(R.string.rating_empty))
            }
            val withdrawn = J.lng(seller, "withdrawn")
            if (withdrawn > 0) text.append(getString(R.string.deals_withdrawn_count, withdrawn))
            line.text = text.toString()
            line.visibility = View.VISIBLE
        } else line.visibility = View.GONE
    }

    private fun renderList() {
        list.removeAllViews()
        if (reservations.isEmpty() && items.isEmpty()) {
            emptyBox.visibility = if (loadedOnce && progress.visibility != View.VISIBLE) View.VISIBLE else View.GONE
            return
        }
        emptyBox.visibility = View.GONE
        if (reservations.isNotEmpty()) {
            list.addView(sectionHeader(getString(R.string.reservations_active)))
            for (r in reservations) list.addView(reservationCard(r))
        }
        if (items.isNotEmpty()) {
            list.addView(sectionHeader(getString(R.string.deals_history)))
            for (tx in items) list.addView(transactionCard(tx))
        }
    }

    private fun sectionHeader(text: String): TextView = Widgets.tv(
        this, text, 18f, R.color.navydeep, true,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = Widgets.dp(this@DealsActivity, 8)
            bottomMargin = Widgets.dp(this@DealsActivity, 8)
        }
    }

    private fun reservationCard(reservation: JsonObject): View {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val resId = J.lng(reservation, "id")
        val status = J.str(reservation, "status")
        val resRole = J.str(reservation, "role")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@DealsActivity, R.drawable.bg_card)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = Widgets.tv(
            this,
            J.str(reservation, "listingTitle").ifEmpty { getString(R.string.listing_fallback, J.lng(reservation, "listingId")) },
            15f, R.color.text_primary, true,
        )
        title.setOnClickListener { DetailActivity.open(this, J.lng(reservation, "listingId")) }
        left.addView(title)
        val meta = buildString {
            append(if (resRole == "buyer") getString(R.string.buy) else getString(R.string.sell))
            append(" · ").append(J.price(J.dec(reservation, "priceCzk")))
            val expires = J.str(reservation, "expiresAt")
            if (expires.isNotBlank()) append(getString(R.string.res_expires, Dates.day(expires)))
        }
        left.addView(Widgets.tv(this, meta, 12f, R.color.text_muted).apply {
            setPadding(0, dp(2), 0, 0)
        })
        top.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        val statusLabel = when (status) {
            "pending" -> getString(R.string.res_pending)
            "confirmed" -> getString(R.string.res_confirmed)
            else -> status
        }
        val (bgRes, fgRes) = Widgets.statusTone(status)
        top.addView(Widgets.badge(this, statusLabel, bgRes, fgRes))
        card.addView(top)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val buttons = ArrayList<MaterialButton>()
        if (status == "pending" && resRole == "seller") {
            val confirm = Widgets.button(this, getString(R.string.res_confirm), Widgets.Btn.PRIMARY, small = true)
            confirm.setOnClickListener {
                act(client.api().confirmReservation(resId), getString(R.string.chat_reservation_confirmed_done))
            }
            buttons.add(confirm)
        }
        if (status == "confirmed") {
            val complete = Widgets.button(
                this,
                if (resRole == "seller") getString(R.string.deals_confirm_sale) else getString(R.string.confirm_deal),
                Widgets.Btn.PRIMARY, small = true,
            )
            complete.setOnClickListener {
                act(client.api().completeReservation(resId), getString(R.string.deal_done))
            }
            buttons.add(complete)
        }
        if (status == "pending" || status == "confirmed") {
            val cancel = Widgets.button(this, getString(R.string.cancel_reservation), Widgets.Btn.OUTLINE_GRAY, small = true)
            cancel.setOnClickListener {
                act(client.api().cancelReservation(resId), getString(R.string.reservation_cancelled))
            }
            buttons.add(cancel)
        }
        if (buttons.isNotEmpty()) {
            buttons.forEachIndexed { index, button ->
                button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(6)
                }
                actions.addView(button)
            }
            card.addView(actions)
        }
        return card
    }

    private fun transactionCard(tx: JsonObject): View {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val txId = J.lng(tx, "id")
        val status = J.str(tx, "status")
        val txRole = J.str(tx, "role")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@DealsActivity, R.drawable.bg_card)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = Widgets.tv(
            this,
            J.str(tx, "listingTitle").ifEmpty { getString(R.string.listing_fallback, J.lng(tx, "listingId")) },
            15f, R.color.text_primary, true,
        )
        title.setOnClickListener { DetailActivity.open(this, J.lng(tx, "listingId")) }
        left.addView(title)
        val meta = buildString {
            append(if (txRole == "buyer") getString(R.string.buy) else getString(R.string.sell))
            append(" · ").append(J.price(J.dec(tx, "priceCzk")))
            val completed = J.str(tx, "completedAt")
            if (completed.isNotBlank()) append(getString(R.string.deals_completed_on, Dates.day(completed)))
        }
        left.addView(Widgets.tv(this, meta, 12f, R.color.text_muted).apply {
            setPadding(0, dp(2), 0, 0)
        })
        top.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })

        val statusLabel = when (status) {
            "completed" -> getString(R.string.st_completed)
            "withdrawn" -> getString(R.string.st_withdrawn)
            else -> status
        }
        val (bgRes, fgRes) = Widgets.statusTone(status)
        val statusBadge = Widgets.badge(this, statusLabel, bgRes, fgRes)
        top.addView(statusBadge)
        card.addView(top)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        fun addActionRow(vararg buttons: MaterialButton) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
            buttons.forEachIndexed { index, button ->
                button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(6)
                }
                row.addView(button)
            }
            actions.addView(row)
        }

        val hasReview = if (tx.has("hasMyReview")) J.bool(tx, "hasMyReview") else J.bool(tx, "hasReview")
        if (status == "completed" && !hasReview && (txRole == "buyer" || txRole == "seller")) {
            val label = if (txRole == "seller") getString(R.string.deals_rate_buyer_btn)
            else getString(R.string.deals_rate_seller_btn)
            val review = Widgets.button(this, label, Widgets.Btn.OUTLINE, small = true)
            review.setOnClickListener {
                reviewFor = if (reviewFor == txId) null else txId
                reviewStars = 5
                reviewDraft = ""
                renderList()
            }
            addActionRow(review)
        }

        if (hasReview) {
            val done = Widgets.tv(this, getString(R.string.deals_rated), 12f, R.color.green)
            done.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            actions.addView(done)
        }

        val right = rights[txId]
        if (right != null && J.bool(right, "eligible")) {
            val deadline = Dates.day(J.str(right, "deadline"))
            val withdrawBtn = Widgets.button(this, getString(R.string.deals_withdraw_until, deadline), Widgets.Btn.OUTLINE_AMBER, small = true)
            withdrawBtn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            withdrawBtn.setOnClickListener { confirmWithdraw(txId) }
            actions.addView(withdrawBtn)
        }
        if (right != null && J.bool(right, "applies") && !J.bool(right, "eligible") && status == "completed") {
            val note = Widgets.tv(this, J.str(right, "explanationCs"), 12f, R.color.text_muted)
            note.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            actions.addView(note)
        }
        card.addView(actions)

        if (reviewFor == txId) {
            card.addView(reviewPanel(tx))
        }
        return card
    }

    private fun reviewPanel(tx: JsonObject): View {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val txId = J.lng(tx, "id")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@DealsActivity, R.drawable.bg_box_gray_bg)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val txRole = J.str(tx, "role")
        box.addView(Widgets.tv(
            this,
            if (txRole == "seller") getString(R.string.deals_rate_buyer) else getString(R.string.deals_rate_seller),
            14f, R.color.text_primary, true,
        ))

        val starsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val starViews = ArrayList<TextView>()
        fun paintStars() {
            starViews.forEachIndexed { idx, star ->
                star.setTextColor(ContextCompat.getColor(this, if (idx + 1 <= reviewStars) R.color.amber else R.color.border))
            }
        }
        for (n in 1..5) {
            val star = TextView(this).apply {
                text = "★"
                textSize = 28f
                setPadding(0, 0, dp(6), 0)
                contentDescription = resources.getQuantityString(R.plurals.deals_stars_n, n, n)
                setOnClickListener {
                    reviewStars = n
                    paintStars()
                }
            }
            starViews.add(star)
            starsRow.addView(star)
        }
        paintStars()
        box.addView(starsRow)

        val input = EditText(this).apply {
            hint = getString(
                if (J.str(tx, "role") == "seller") R.string.deals_review_buyer_hint else R.string.deals_review_hint,
            )
            textSize = 13f
            minLines = 3
            gravity = Gravity.TOP
            background = ContextCompat.getDrawable(this@DealsActivity, R.drawable.bg_input)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            setText(reviewDraft)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    reviewDraft = s?.toString().orEmpty()
                }
            })
        }
        box.addView(input)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val send = Widgets.button(this, getString(R.string.deals_send_review), Widgets.Btn.NAVY, small = true)
        val cancel = Widgets.button(this, getString(R.string.cancel), Widgets.Btn.OUTLINE_GRAY, small = true)
        send.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        }
        cancel.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        send.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isEmpty()) {
                showError(getString(R.string.deals_review_required))
                return@setOnClickListener
            }
            send.isEnabled = false
            client.api().review(txId, mapOf("rating" to reviewStars, "text" to text)).enqueue(
                object : Ui<JsonObject>(this, getString(R.string.error_review_send)) {
                    override fun settle() {
                        send.isEnabled = true
                    }

                    override fun ok(body: JsonObject) {
                        msg.text = getString(R.string.review_sent)
                        msg.visibility = View.VISIBLE
                        err.visibility = View.GONE
                        val otherId = if (J.str(tx, "role") == "seller") J.lng(tx, "buyerId") else J.lng(tx, "sellerId")
                        if (otherId > 0) SellerInfoCache.bust(otherId)
                        reviewFor = null
                        reviewDraft = ""
                        load()
                    }

                    override fun httpError(response: Response<JsonObject>) {
                        showError(J.errMsg(response, getString(R.string.error_review_send)))
                    }
                },
            )
        }
        cancel.setOnClickListener {
            reviewFor = null
            reviewDraft = ""
            renderList()
        }
        buttons.addView(send)
        buttons.addView(cancel)
        box.addView(buttons)
        return box
    }

    private fun act(call: Call<JsonObject>, success: String) {
        err.visibility = View.GONE
        msg.visibility = View.GONE
        call.enqueue(object : Ui<JsonObject>(this, getString(R.string.error_action_failed)) {
            override fun ok(body: JsonObject) {
                msg.text = success
                msg.visibility = View.VISIBLE
                load()
            }

            override fun httpError(response: Response<JsonObject>) {
                showError(J.errMsg(response, getString(R.string.error_action_failed)))
            }
        })
    }

    private fun confirmWithdraw(txId: Long) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val input = EditText(this).apply {
            hint = getString(R.string.reason_optional)
            textSize = 14f
            minLines = 3
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = ContextCompat.getDrawable(this@DealsActivity, R.drawable.bg_input)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            maxLines = 6
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(Widgets.label(this@DealsActivity, getString(R.string.reason_optional)))
            addView(input)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.deals_withdraw_confirm_title))
            .setMessage(getString(R.string.deals_withdraw_confirm_text))
            .setView(wrapper)
            .setPositiveButton(getString(R.string.withdraw)) { _, _ ->
                val body = LinkedHashMap<String, String>()
                val reason = input.text.toString().trim()
                if (reason.isNotEmpty()) body["reason"] = reason
                act(client.api().withdraw(txId, body), getString(R.string.deals_withdrawn_done))
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showError(message: String) {
        err.text = message
        err.visibility = View.VISIBLE
        msg.visibility = View.GONE
    }

    companion object {
        private const val STATE_ROLE = "deals_role"
        private const val STATE_REVIEW_FOR = "deals_review_for"
        private const val STATE_REVIEW_STARS = "deals_review_stars"
        private const val STATE_REVIEW_DRAFT = "deals_review_draft"

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, DealsActivity::class.java))
        }
    }
}
package cz.bazar.android.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Dates
import cz.bazar.android.util.J
import cz.bazar.android.util.PendingFile
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Widgets
import java.util.Calendar
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Administrace — šest sekcí podle webu (moderace, námitky, ověření, uživatelé,
 * audit, DAC7) přepínaných vodorovnými záložkami; každá sekce má stejná data,
 * filtry, poznámky a akce jako web `Admin.tsx`.
 */
class AdminActivity : AppCompatActivity() {

    private data class Section(val key: String, @StringRes val title: Int)

    private val sections = listOf(
        Section("moderation", R.string.queue_title),
        Section("disputes", R.string.disputes_title),
        Section("verifications", R.string.verifications_title),
        Section("users", R.string.users_title),
        Section("audit", R.string.audit_title),
        Section("dac7", R.string.admin_dac7_title),
    )

    private lateinit var client: BazarClient
    private lateinit var tabsRow: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var errorView: TextView
    private lateinit var progress: ProgressBar
    private val tabViews = LinkedHashMap<String, TextView>()

    private var current = "moderation"
    private var seq = 0
    private var firstResume = true
    private var userQuery = ""
    private var auditAction = ""
    private var year = Calendar.getInstance().get(Calendar.YEAR).toString()
    private var format = "csv"

    /** Název stahovaného exportu; samotná data čekají v [PendingFile] (přežijí otočení telefonu). */
    private var pendingDownloadName: String? = null

    private val createExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = PendingFile.take(this, PENDING_DOWNLOAD)
        val name = pendingDownloadName
        pendingDownloadName = null
        if (uri != null && bytes != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                Toast.makeText(this, getString(R.string.admin_downloaded, name ?: "export"), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                showError(getString(R.string.error_export_save, e.message))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_admin)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        tabsRow = findViewById(R.id.tabs)
        panel = findViewById(R.id.panel)
        errorView = findViewById(R.id.error)
        progress = findViewById(R.id.progress)

        if (!client.isLoggedIn()) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
            AuthActivity.open(this)
            finish()
            return
        }
        if (!client.isAdmin()) {
            findViewById<View>(R.id.tabs_scroll).visibility = View.GONE
            panel.addView(Widgets.tv(this, getString(R.string.admin_only), 15f, R.color.text_primary))
            return
        }
        // Po otočení telefonu pokračovat ve stejné sekci se stejnými filtry.
        savedInstanceState?.let { state ->
            userQuery = state.getString(STATE_USER_QUERY).orEmpty()
            auditAction = state.getString(STATE_AUDIT_ACTION).orEmpty()
            year = state.getString(STATE_YEAR) ?: year
            format = state.getString(STATE_FORMAT) ?: format
            pendingDownloadName = state.getString(STATE_DOWNLOAD_NAME)
        }
        val start = savedInstanceState?.getString(STATE_SECTION)
            ?.takeIf { key -> sections.any { it.key == key } } ?: "moderation"
        buildTabs()
        select(start)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SECTION, current)
        outState.putString(STATE_USER_QUERY, userQuery)
        outState.putString(STATE_AUDIT_ACTION, auditAction)
        outState.putString(STATE_YEAR, year)
        outState.putString(STATE_FORMAT, format)
        pendingDownloadName?.let { outState.putString(STATE_DOWNLOAD_NAME, it) }
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            return
        }
        if (::client.isInitialized && client.isAdmin() && ::panel.isInitialized) {
            reloadSection()
        }
    }

    private fun buildTabs() {
        tabsRow.removeAllViews()
        tabViews.clear()
        val dp = { v: Int -> Widgets.dp(this, v) }
        for (section in sections) {
            val tab = TextView(this).apply {
                text = getString(section.title)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener { select(section.key) }
            }
            tabViews[section.key] = tab
            tabsRow.addView(tab)
        }
        updateTabStyles()
    }

    private fun updateTabStyles() {
        for ((key, view) in tabViews) {
            val selected = key == current
            view.background = ContextCompat.getDrawable(
                this,
                if (selected) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected,
            )
            view.setTextColor(ContextCompat.getColor(this, if (selected) R.color.white else R.color.text_primary))
        }
    }

    private fun select(key: String) {
        current = key
        updateTabStyles()
        reloadSection()
    }

    private fun reloadSection() {
        if (!client.isAdmin()) return
        val mySeq = ++seq
        errorView.visibility = View.GONE
        panel.removeAllViews()
        progress.visibility = View.VISIBLE
        when (current) {
            "moderation" -> loadModeration(mySeq)
            "disputes" -> loadDisputes(mySeq)
            "verifications" -> loadVerifications(mySeq)
            "users" -> loadUsers(mySeq)
            "audit" -> loadAudit(mySeq)
            "dac7" -> renderDac7(mySeq)
        }
    }

    private fun active(mySeq: Int): Boolean = mySeq == seq && !isFinishing && !isDestroyed

    private fun showError(message: String) {
        errorView.text = message
        errorView.visibility = View.VISIBLE
    }

    private fun callApi(call: Call<JsonObject>, fallback: String, mySeq: Int, onOk: (JsonObject) -> Unit) {
        call.enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (!active(mySeq)) return@runOnUiThread
                    progress.visibility = View.GONE
                    val body = response.body()
                    if (response.isSuccessful && body != null) onOk(body)
                    else showError(J.errMsg(response, fallback))
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!active(mySeq)) return@runOnUiThread
                    progress.visibility = View.GONE
                    showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    private fun sectionHeader(title: String) {
        panel.addView(Widgets.tv(this, title, 18f, R.color.navydeep, true).apply {
            setPadding(0, 0, 0, Widgets.dp(this@AdminActivity, 8))
        })
    }

    private fun emptyText(text: String) {
        panel.addView(Widgets.tv(this, text, 14f, R.color.text_muted).apply {
            setPadding(0, Widgets.dp(this@AdminActivity, 4), 0, Widgets.dp(this@AdminActivity, 4))
        })
    }

    private fun rowCard(): LinearLayout {
        val dp = { v: Int -> Widgets.dp(this, v) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@AdminActivity, R.drawable.bg_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
    }

    private fun actionsRow(vararg buttons: MaterialButton) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        buttons.forEachIndexed { idx, b ->
            b.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            row.addView(b)
        }
        panel.addView(row)
    }

    // ---------- moderační fronta ----------

    private fun loadModeration(mySeq: Int) {
        callApi(client.api().queue(50), getString(R.string.admin_error_queue), mySeq) { body ->
            sectionHeader(getString(R.string.queue_title))
            val rows = J.data(body)
            if (rows.isEmpty()) {
                emptyText(getString(R.string.empty_queue))
                return@callApi
            }
            val dp = { v: Int -> Widgets.dp(this, v) }
            for (r in rows) {
                val id = J.lng(r, "id")
                val card = rowCard()
                val trusted = if (J.bool(r, "trustedFlagger")) getString(R.string.admin_trusted_flagger) else ""
                card.addView(Widgets.tv(
                    this,
                    "#$id · ${J.str(r, "targetType")}:${J.lng(r, "targetId")} · ${ellipsis(J.str(r, "reason"), 70)}$trusted",
                    14f, R.color.text_primary,
                ))
                card.addView(Widgets.tv(this, Dates.dateTime(J.str(r, "createdAt")), 11f, R.color.text_light).apply {
                    setPadding(0, dp(2), 0, dp(4))
                })
                val detail = Widgets.button(this, getString(R.string.admin_show_content), Widgets.Btn.OUTLINE_GRAY, small = true)
                detail.setOnClickListener { showReportDetail(id) }
                detail.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
                card.addView(detail)
                val keep = Widgets.button(this, getString(R.string.keep), Widgets.Btn.OUTLINE, small = true)
                val remove = Widgets.button(this, getString(R.string.remove), Widgets.Btn.PRIMARY, small = true)
                keep.setOnClickListener {
                    decideReport(id, "approve")
                }
                remove.setOnClickListener {
                    decideReport(id, "remove")
                }
                val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                keep.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                remove.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                buttons.addView(keep)
                buttons.addView(remove)
                card.addView(buttons)
                panel.addView(card)
            }
        }
    }

    private fun showReportDetail(reportId: Long) {
        client.api().reportDetail(reportId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        showError(J.errMsg(response, getString(R.string.admin_report_detail_error)))
                        return@runOnUiThread
                    }
                    showReportDetailDialog(body)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.error_network, t.message))
                    }
                }
            }
        })
    }

    private fun showReportDetailDialog(detail: JsonObject) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val report = J.obj(detail, "report")
        val reportId = J.lng(report, "id")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val reporter = J.str(detail, "reporterName").ifEmpty {
            "#${J.lng(report, "reporterId")}"
        }
        box.addView(Widgets.tv(
            this,
            getString(R.string.admin_report_detail_reporter, reporter, J.str(report, "reason")),
            13f, R.color.text_muted,
        ))
        val target = if (detail.has("target") && !detail.get("target").isJsonNull) J.obj(detail, "target") else null
        if (target == null) {
            box.addView(Widgets.tv(this, getString(R.string.admin_report_detail_missing), 14f, R.color.text_muted).apply {
                setPadding(0, dp(8), 0, 0)
            })
        } else {
            when (J.str(report, "targetType")) {
                "chat" -> {
                    val hidden = J.str(target, "hiddenAt")
                    val header = getString(
                        R.string.admin_report_detail_chat,
                        J.lng(target, "id"),
                        J.str(target, "listingTitle").ifEmpty { "#${J.lng(target, "listingId")}" },
                        J.str(target, "buyerName").ifEmpty { "#${J.lng(target, "buyerId")}" },
                        J.str(target, "sellerName").ifEmpty { "#${J.lng(target, "sellerId")}" },
                    ) + if (hidden.isNotBlank()) getString(R.string.admin_report_detail_hidden, Dates.dateTime(hidden)) else ""
                    box.addView(Widgets.tv(this, header, 14f, R.color.navydeep, true).apply {
                        setPadding(0, dp(8), 0, dp(6))
                    })
                    val chatMessages = J.arr(target, "messages")
                    if (chatMessages.isEmpty()) {
                        box.addView(Widgets.tv(this, getString(R.string.admin_chat_no_messages), 13f, R.color.text_muted))
                    }
                    for (m in chatMessages) {
                        val kind = J.str(m, "kind").ifEmpty { "user" }
                        val bodyText = J.str(m, "bodyText")
                        val text = if (kind == "system") {
                            bodyText
                        } else {
                            val sender = J.str(m, "senderName").ifEmpty { "#${J.lng(m, "senderId")}" }
                            val time = Dates.dateTime(J.str(m, "sentAt"))
                            val offer = if (kind == "offer") {
                                val price = J.dec(m, "offerPriceCzk")?.let { J.price(it) }.orEmpty()
                                val status = J.str(m, "offerStatus")
                                getString(R.string.admin_report_detail_offer, price, status)
                            } else ""
                            getString(R.string.admin_report_detail_message, sender, time, bodyText) + offer
                        }
                        box.addView(Widgets.tv(this, text, 13f, R.color.text_primary).apply {
                            setPadding(0, dp(3), 0, dp(3))
                        })
                    }
                }
                "listing" -> {
                    val header = getString(
                        R.string.admin_report_detail_listing,
                        J.str(target, "title"),
                        J.price(J.dec(target, "priceCzk")),
                        J.str(target, "status"),
                        J.str(target, "sellerName").ifEmpty { "#${J.lng(target, "sellerId")}" },
                    )
                    box.addView(Widgets.tv(this, header, 14f, R.color.navydeep, true).apply {
                        setPadding(0, dp(8), 0, dp(4))
                    })
                    box.addView(Widgets.tv(
                        this,
                        "${J.str(target, "category")} · ${J.str(target, "condition")} · ${J.str(target, "city")}",
                        12f, R.color.text_muted,
                    ))
                    box.addView(Widgets.tv(this, J.str(target, "description"), 14f, R.color.text_primary).apply {
                        setPadding(0, dp(4), 0, 0)
                    })
                }
                "review" -> {
                    val role = if (J.str(target, "revieweeRole") == "buyer") getString(R.string.role_buyer)
                    else getString(R.string.role_seller)
                    val header = getString(
                        R.string.admin_report_detail_review,
                        J.lng(target, "id"),
                        J.integer(target, "rating"),
                        J.str(target, "reviewerName").ifEmpty { "#${J.lng(target, "reviewerId")}" },
                        J.str(target, "revieweeName").ifEmpty { "#${J.lng(target, "revieweeId")}" },
                    ) + " ($role)"
                    box.addView(Widgets.tv(this, header, 14f, R.color.navydeep, true).apply {
                        setPadding(0, dp(8), 0, dp(4))
                    })
                    box.addView(Widgets.tv(this, J.str(target, "text"), 14f, R.color.text_primary))
                }
            }
        }
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.admin_report_detail_title, reportId))
            .setView(scroll)
            .setPositiveButton(getString(R.string.close), null)
            .show()
    }

    private fun decideReport(id: Long, decision: String) {
        val call = if (decision == "remove") client.api().remove(id) else client.api().approve(id)
        runAction(call, getString(R.string.error_decision))
    }

    // ---------- námitky ----------

    private fun loadDisputes(mySeq: Int) {
        callApi(client.api().disputes(50), getString(R.string.admin_error_disputes), mySeq) { body ->
            val rows = J.data(body)
            sectionHeader(getString(R.string.disputes_title) + if (rows.isNotEmpty()) resources.getQuantityString(R.plurals.admin_disputes_open_count, rows.size, rows.size) else "")
            if (rows.isEmpty()) {
                emptyText(getString(R.string.no_open_disputes))
                return@callApi
            }
            val dp = { v: Int -> Widgets.dp(this, v) }
            for (d in rows) {
                val id = J.lng(d, "id")
                val card = rowCard()
                card.addView(Widgets.tv(
                    this,
                    getString(R.string.admin_dispute_row, id, J.lng(d, "reviewId"), J.lng(d, "disputerId"), Dates.dateTime(J.str(d, "createdAt"))),
                    12f, R.color.text_muted,
                ))
                card.addView(Widgets.tv(this, J.str(d, "reason"), 14f, R.color.text_primary).apply {
                    setPadding(0, dp(4), 0, dp(4))
                })
                val note = input(getString(R.string.admin_decision_note_hint))
                card.addView(note)
                val uphold = Widgets.button(this, getString(R.string.uphold), Widgets.Btn.PRIMARY, small = true)
                val reject = Widgets.button(this, getString(R.string.reject), Widgets.Btn.OUTLINE, small = true)
                uphold.setOnClickListener {
                    resolveDispute(id, "uphold", note.text.toString().trim())
                }
                reject.setOnClickListener {
                    resolveDispute(id, "reject", note.text.toString().trim())
                }
                val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                uphold.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                reject.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                buttons.addView(uphold)
                buttons.addView(reject)
                card.addView(buttons)
                panel.addView(card)
            }
            panel.addView(Widgets.tv(
                this,
                getString(R.string.admin_dispute_info),
                11f, R.color.text_muted,
            ))
        }
    }

    private fun resolveDispute(id: Long, decision: String, note: String) {
        val body = mutableMapOf("decision" to decision)
        if (note.isNotBlank()) body["note"] = note
        runAction(client.api().resolveDispute(id, body), getString(R.string.error_decision))
    }

    // ---------- ověření obchodníků ----------

    private fun loadVerifications(mySeq: Int) {
        callApi(client.api().verifications(), getString(R.string.admin_error_verifications), mySeq) { body ->
            val rows = J.data(body)
            sectionHeader(getString(R.string.verifications_title))
            if (rows.isEmpty()) {
                emptyText(getString(R.string.admin_no_pending_verifications))
                return@callApi
            }
            val dp = { v: Int -> Widgets.dp(this, v) }
            for (v in rows) {
                val userId = J.lng(v, "userId")
                val card = rowCard()
                val ico = if (J.bool(v, "hasIco")) getString(R.string.admin_ico_yes) else getString(R.string.admin_ico_no)
                val cert = if (J.bool(v, "selfCert")) getString(R.string.admin_self_cert_yes) else getString(R.string.admin_self_cert_no)
                val name = J.str(v, "displayName").ifEmpty { "#$userId" }
                card.addView(Widgets.tv(
                    this,
                    "$name · #$userId · $ico · $cert · ${Dates.dateTime(J.str(v, "submittedAt"))}",
                    13f, R.color.text_primary,
                ))
                val note = input(getString(R.string.admin_seller_note_hint))
                card.addView(note)
                val approve = Widgets.button(this, getString(R.string.confirm), Widgets.Btn.NAVY, small = true)
                val reject = Widgets.button(this, getString(R.string.reject_verification), Widgets.Btn.PRIMARY, small = true)
                approve.setOnClickListener {
                    decideVerification(userId, true, note.text.toString().trim())
                }
                reject.setOnClickListener {
                    decideVerification(userId, false, note.text.toString().trim())
                }
                val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                approve.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                reject.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                buttons.addView(approve)
                buttons.addView(reject)
                card.addView(buttons)
                panel.addView(card)
            }
            panel.addView(Widgets.tv(
                this,
                getString(R.string.admin_verification_info),
                11f, R.color.text_muted,
            ))
        }
    }

    private fun decideVerification(userId: Long, approve: Boolean, note: String) {
        val body = mapOf("note" to note)
        val call = if (approve) client.api().approveVerification(userId, body) else client.api().rejectVerification(userId, body)
        runAction(call, getString(R.string.error_decision))
    }

    // ---------- uživatelé ----------

    private fun loadUsers(mySeq: Int) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        panel.addView(Widgets.tv(this, getString(R.string.users_title), 18f, R.color.navydeep, true))
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
        }
        val queryInput = input(getString(R.string.search_users_hint))
        queryInput.setText(userQuery)
        queryInput.inputType = InputType.TYPE_CLASS_TEXT
        queryInput.imeOptions = EditorInfo.IME_ACTION_SEARCH
        val searchBtn = Widgets.button(this, getString(R.string.search_btn), Widgets.Btn.OUTLINE, small = true)
        fun doSearch() {
            userQuery = queryInput.text.toString().trim()
            hideKeyboard()
            reloadSection()
        }
        searchBtn.setOnClickListener { doSearch() }
        queryInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch(); true } else false
        }
        searchRow.addView(queryInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        searchRow.addView(searchBtn)
        panel.addView(searchRow)

        callApi(client.api().users(userQuery, 50), getString(R.string.admin_error_users), mySeq) { body ->
            progress.visibility = View.GONE
            val rows = J.data(body)
            if (rows.isEmpty()) {
                emptyText(getString(R.string.admin_no_users))
                return@callApi
            }
            for (u in rows) {
                val id = J.lng(u, "id")
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = ContextCompat.getDrawable(this@AdminActivity, R.drawable.bg_card)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(8) }
                }
                val text = buildString {
                    append(J.str(u, "displayName")).append(" · ").append(J.str(u, "email"))
                    append(" · ").append(J.str(u, "sellerType"))
                    if (J.bool(u, "isAdmin")) append(getString(R.string.admin_user_is_admin))
                    if (J.bool(u, "deleted")) append(getString(R.string.admin_user_deleted))
                    if (J.bool(u, "blocked")) {
                        append(getString(R.string.admin_user_blocked))
                        val reason = J.str(u, "blockReason")
                        if (reason.isNotBlank()) append(": $reason")
                    }
                }
                card.addView(Widgets.tv(this, text, 13f, R.color.text_primary), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                })
                if (!J.bool(u, "isAdmin")) {
                    if (J.bool(u, "blocked")) {
                        val unblock = Widgets.button(this, getString(R.string.unblock_user), Widgets.Btn.OUTLINE, small = true)
                        unblock.setOnClickListener {
                            runAction(client.api().unblockUser(id), getString(R.string.admin_error_unblock))
                        }
                        card.addView(unblock)
                    } else {
                        val block = Widgets.button(this, getString(R.string.block_user), Widgets.Btn.OUTLINE_BRAND, small = true)
                        block.setOnClickListener { showBlockDialog(id, J.str(u, "email")) }
                        card.addView(block)
                    }
                }
                panel.addView(card)
            }
        }
    }

    private fun showBlockDialog(userId: Long, email: String) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        wrapper.addView(Widgets.tv(this, getString(R.string.admin_block_info), 13f, R.color.text_muted))
        wrapper.addView(Widgets.label(this, getString(R.string.admin_block_reason)))
        val reason = input(getString(R.string.admin_block_reason_hint))
        reason.inputType = InputType.TYPE_CLASS_TEXT
        wrapper.addView(reason)

        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.admin_block_confirm, email))
            .setView(wrapper)
            .setPositiveButton(getString(R.string.block_user), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .create()
        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = false
            reason.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    positive.isEnabled = s?.toString()?.trim()?.isNotEmpty() == true
                }
            })
            positive.setOnClickListener {
                val text = reason.text.toString().trim()
                if (text.isEmpty()) return@setOnClickListener
                dialog.dismiss()
                runAction(client.api().blockUser(userId, mapOf("reason" to text)), getString(R.string.admin_error_block))
            }
        }
        dialog.show()
    }

    // ---------- audit log ----------

    private fun loadAudit(mySeq: Int) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        panel.addView(Widgets.tv(this, getString(R.string.audit_title), 18f, R.color.navydeep, true))
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
        }
        val filterInput = input(getString(R.string.admin_audit_filter_hint))
        filterInput.setText(auditAction)
        filterInput.typeface = Typeface.MONOSPACE
        filterInput.inputType = InputType.TYPE_CLASS_TEXT
        filterInput.imeOptions = EditorInfo.IME_ACTION_SEARCH
        val filterBtn = Widgets.button(this, getString(R.string.filter), Widgets.Btn.OUTLINE, small = true)
        fun doFilter() {
            auditAction = filterInput.text.toString().trim()
            hideKeyboard()
            reloadSection()
        }
        filterBtn.setOnClickListener { doFilter() }
        filterInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doFilter(); true } else false
        }
        filterRow.addView(filterInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        filterRow.addView(filterBtn)
        panel.addView(filterRow)

        callApi(client.api().audit(50, auditAction.takeIf { it.isNotBlank() }), getString(R.string.admin_error_audit), mySeq) { body ->
            progress.visibility = View.GONE
            val rows = J.data(body)
            if (rows.isEmpty()) {
                emptyText(getString(R.string.admin_audit_empty))
                return@callApi
            }
            for (a in rows) {
                val leftText = buildString {
                    append(Dates.dateTime(J.str(a, "createdAt"))).append(" · ").append(J.str(a, "action"))
                    val targetType = J.str(a, "targetType")
                    if (targetType.isNotBlank()) {
                        append(" · ").append(targetType)
                        val targetId = J.lng(a, "targetId")
                        if (targetId > 0) append(":$targetId")
                    }
                }
                val actorId = J.lng(a, "actorId")
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(0, dp(7), 0, dp(7))
                }
                val left = Widgets.tv(this, leftText, 11f, R.color.text_primary).apply {
                    typeface = Typeface.MONOSPACE
                }
                val right = Widgets.tv(this, getString(R.string.admin_audit_actor, if (actorId > 0) actorId.toString() else "—"), 11f, R.color.text_light).apply {
                    typeface = Typeface.MONOSPACE
                }
                row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                })
                row.addView(right)
                panel.addView(row)
                panel.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                    setBackgroundColor(ContextCompat.getColor(this@AdminActivity, R.color.border_light))
                })
            }
        }
    }

    // ---------- DAC7 ----------

    private fun renderDac7(mySeq: Int) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        panel.addView(Widgets.tv(this, getString(R.string.admin_dac7_title), 18f, R.color.navydeep, true))

        val summaryBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        panel.addView(summaryBox)
        summaryBox.addView(Widgets.tv(this, getString(R.string.admin_loading_summary), 13f, R.color.text_muted))

        val yearInput = input(getString(R.string.year))
        yearInput.setText(year)
        yearInput.inputType = InputType.TYPE_CLASS_NUMBER
        yearInput.imeOptions = EditorInfo.IME_ACTION_DONE
        yearInput.layoutParams = LinearLayout.LayoutParams(dp(88), LinearLayout.LayoutParams.WRAP_CONTENT)

        val formatSpinner = Spinner(this).apply {
            adapter = Widgets.spinnerAdapter(this@AdminActivity, listOf("csv", "xml"))
            setSelection(if (format == "xml") 1 else 0)
            background = ContextCompat.getDrawable(this@AdminActivity, R.drawable.bg_input)
            setPadding(dp(10), 0, dp(24), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginStart = dp(8)
            }
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controls.addView(yearInput)
        controls.addView(formatSpinner)
        panel.addView(controls)

        // Změna roku / formátu
        formatSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                format = if (position == 1) "xml" else "csv"
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        fun commitYear() {
            val parsed = yearInput.text.toString().trim().toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
            val y = parsed.toString()
            if (y != year) {
                year = y
                loadDac7Summary(summaryBox, parsed)
            }
        }
        yearInput.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitYear() }
        yearInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitYear()
                hideKeyboard()
                true
            } else false
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val summaryBtn = Widgets.button(this, getString(R.string.download_summary), Widgets.Btn.NAVY, small = true)
        val detailBtn = Widgets.button(this, getString(R.string.download_detail), Widgets.Btn.OUTLINE, small = true)
        summaryBtn.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        }
        detailBtn.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        summaryBtn.setOnClickListener {
            commitYear()
            downloadDac7(false, summaryBtn)
        }
        detailBtn.setOnClickListener {
            commitYear()
            downloadDac7(true, detailBtn)
        }
        buttons.addView(summaryBtn)
        buttons.addView(detailBtn)
        panel.addView(buttons)

        val note = Widgets.tv(
            this,
            getString(R.string.admin_dac7_info),
            11f, R.color.text_muted,
        ).apply {
            setPadding(0, dp(6), 0, 0)
        }
        panel.addView(note)

        progress.visibility = View.GONE
        loadDac7Summary(summaryBox, year.toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR))
    }

    private fun loadDac7Summary(box: LinearLayout, summaryYear: Int) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        client.api().dac7Summary(summaryYear).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        box.removeAllViews()
                        box.addView(Widgets.tv(this@AdminActivity, J.errMsg(response, getString(R.string.admin_error_summary)), 13f, R.color.brand))
                        return@runOnUiThread
                    }
                    paintDac7Summary(box, body)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    box.removeAllViews()
                    box.addView(Widgets.tv(this@AdminActivity, getString(R.string.error_network, t.message), 13f, R.color.brand))
                }
            }
        })
    }

    private fun paintDac7Summary(box: LinearLayout, s: JsonObject) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        box.removeAllViews()
        val countThreshold = J.lng(s, "countThreshold").takeIf { it > 0 } ?: 30
        val amountThreshold = J.lng(s, "amountThresholdCzk").takeIf { it > 0 } ?: 50000
        val stats = listOf(
            getString(R.string.year) to J.integer(s, "year").toString(),
            getString(R.string.admin_dac7_sellers) to J.integer(s, "sellerCount").toString(),
            getString(R.string.admin_dac7_over_threshold) to J.integer(s, "reportableSellerCount").toString(),
            getString(R.string.admin_dac7_sales_turnover) to "${J.lng(s, "totalSales")} · ${J.price(J.dec(s, "totalAmountCzk"))}",
        )
        for (rowIdx in 0..1) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (rowIdx > 0) topMargin = dp(8) }
            }
            for (col in 0..1) {
                val (label, value) = stats[rowIdx * 2 + col]
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col > 0) marginStart = dp(8)
                    }
                }
                cell.addView(Widgets.tv(this, label, 11f, R.color.text_muted))
                val valueColor = if (rowIdx == 1 && col == 0 && J.integer(s, "reportableSellerCount") > 0) R.color.brand else R.color.navydeep
                cell.addView(Widgets.tv(this, value, 16f, valueColor, true))
                row.addView(cell)
            }
            box.addView(row)
        }

    }

    private fun downloadDac7(detail: Boolean, button: MaterialButton) {
        val yearInt = year.toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
        val fmt = if (format == "xml") "xml" else "csv"
        val ext = fmt
        val filename = "dac7-$yearInt${if (detail) "-sales" else ""}.$ext"
        button.isEnabled = false
        errorView.visibility = View.GONE
        client.api().dac7Export(yearInt, fmt, detail).enqueue(object : Callback<ResponseBody> {
            override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        button.isEnabled = true
                        showError(J.errMsg(response, getString(R.string.error_export_failed)))
                    }
                    return
                }
                Thread {
                    try {
                        val bytes = body.bytes()
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            button.isEnabled = true
                            PendingFile.put(this@AdminActivity, PENDING_DOWNLOAD, bytes)
                            pendingDownloadName = filename
                            try {
                                createExport.launch(filename)
                            } catch (e: Exception) {
                                PendingFile.clear(this@AdminActivity, PENDING_DOWNLOAD)
                                pendingDownloadName = null
                                showError(getString(R.string.error_export_start, e.message))
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            button.isEnabled = true
                            showError(getString(R.string.error_export_download, e.message))
                        }
                    }
                }.start()
            }

            override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    button.isEnabled = true
                    showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    // ---------- pomocné ----------

    private fun input(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        textSize = 13f
        background = ContextCompat.getDrawable(this@AdminActivity, R.drawable.bg_input)
        setPadding(Widgets.dp(this@AdminActivity, 10), Widgets.dp(this@AdminActivity, 7), Widgets.dp(this@AdminActivity, 10), Widgets.dp(this@AdminActivity, 7))
        minHeight = Widgets.dp(this@AdminActivity, 42)
        maxLines = 1
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Widgets.dp(this@AdminActivity, 4) }
    }

    private fun runAction(call: Call<JsonObject>, fallback: String) {
        errorView.visibility = View.GONE
        call.enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val body = response.body()
                    if (response.isSuccessful && body != null) reloadSection()
                    else showError(J.errMsg(response, fallback))
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    private fun ellipsis(s: String, max: Int): String =
        if (s.length > max) s.take(max) + "…" else s

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(currentFocus?.windowToken, 0)
    }

    private companion object {
        const val STATE_SECTION = "admin_section"
        const val STATE_USER_QUERY = "admin_user_query"
        const val STATE_AUDIT_ACTION = "admin_audit_action"
        const val STATE_YEAR = "admin_year"
        const val STATE_FORMAT = "admin_format"
        const val STATE_DOWNLOAD_NAME = "admin_download_name"
        const val PENDING_DOWNLOAD = "admin_dac7_export"
    }
}
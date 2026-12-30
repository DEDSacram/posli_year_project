package cz.bazar.android.ui

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Dates
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.Files
import cz.bazar.android.util.J
import cz.bazar.android.util.PendingFile
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate
import cz.bazar.android.util.Widgets
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Můj účet — stejné sekce jako web `Account.tsx`: daňový profil (předvyplněný
 * z `/users/me/seller-info`), ověření obchodníka, moje inzeráty, uložené
 * inzeráty, souhlasy a export/smazání dat.
 */
class AccountActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private lateinit var sellerType: Spinner
    private lateinit var selfCert: CheckBox
    private lateinit var verificationBox: View
    private lateinit var verificationView: TextView
    private lateinit var docPicked: TextView
    private lateinit var uploadDoc: MaterialButton
    private lateinit var msg: TextView
    private lateinit var err: TextView
    private lateinit var mineList: LinearLayout
    private lateinit var mineMore: MaterialButton
    private lateinit var favoritesTitle: TextView
    private lateinit var favoritesSummary: TextView
    private lateinit var showFavorites: MaterialButton
    private lateinit var consentsList: LinearLayout

    private var pickedDocUri: Uri? = null
    private val mine = ArrayList<JsonObject>()
    private var mineCursor: String? = null
    private var mineLoading = false
    private var firstResume = true

    private val pickDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pickedDocUri = uri
            docPicked.text = getString(R.string.account_file_selected, displayName(uri))
            uploadDoc.isEnabled = true
            showError("")
        }
    }

    // Export čeká v souboru (PendingFile), ne v proměnné — když se obrazovka během
    // výběru místa uložení znovu vytvoří (otočení telefonu), data se neztratí.
    private val createExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val bytes = PendingFile.take(this, PENDING_EXPORT)
        if (uri != null && bytes != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                showMessage(getString(R.string.account_export_saved))
            } catch (e: Exception) {
                showError(getString(R.string.error_export_save, e.message))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_account)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        msg = findViewById(R.id.msg)
        err = findViewById(R.id.err)
        sellerType = findViewById(R.id.seller_type)
        selfCert = findViewById(R.id.self_cert)
        verificationBox = findViewById(R.id.verification_box)
        verificationView = findViewById(R.id.verification)
        docPicked = findViewById(R.id.doc_picked)
        uploadDoc = findViewById(R.id.upload_doc)
        mineList = findViewById(R.id.mine_list)
        mineMore = findViewById(R.id.btn_mine_more)
        favoritesTitle = findViewById(R.id.favorites_title)
        favoritesSummary = findViewById(R.id.favorites_summary)
        showFavorites = findViewById(R.id.btn_show_favorites)
        consentsList = findViewById(R.id.consents_list)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

        if (!client.isLoggedIn()) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
            AuthActivity.open(this)
            finish()
            return
        }

        sellerType.adapter = Widgets.spinnerAdapter(this, listOf(getString(R.string.seller_type_private), getString(R.string.seller_type_trader)))
        sellerType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                verificationBox.visibility = if (position == 1) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        findViewById<View>(R.id.btn_deals).setOnClickListener { DealsActivity.open(this) }
        findViewById<View>(R.id.save_profile).setOnClickListener { saveProfile() }
        findViewById<View>(R.id.btn_pick_doc).setOnClickListener {
            pickDocument.launch(arrayOf("image/*", "application/pdf"))
        }
        uploadDoc.isEnabled = false
        uploadDoc.setOnClickListener { pickedDocUri?.let { uploadDocument(it) } }
        mineMore.setOnClickListener { loadMine(mineCursor, append = true) }
        showFavorites.setOnClickListener {
            MainActivity.openTab(this, R.id.tab_fav)
        }
        findViewById<View>(R.id.btn_export).setOnClickListener { exportMe() }
        findViewById<View>(R.id.btn_delete_account).setOnClickListener { confirmDeleteAccount() }

        // Vybraný (ještě nenahraný) doklad přežije otočení telefonu.
        savedInstanceState?.let { state ->
            BundleCompat.getParcelable(state, STATE_DOC_URI, Uri::class.java)?.let { uri ->
                pickedDocUri = uri
                docPicked.text = getString(R.string.account_file_selected, displayName(uri))
                uploadDoc.isEnabled = true
            }
        }

        loadDac7Status()
        loadVerification()
        // Po otočení telefonu obnoví rozepsaný daňový profil Android sám — načtení
        // ze serveru by změny přepsalo.
        if (savedInstanceState == null) loadSellerInfo()
        loadMine(null, append = false)
        loadConsents()
        loadFavoritesSummary()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pickedDocUri?.let { outState.putParcelable(STATE_DOC_URI, it) }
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
        client = BazarClient.get(this)
        loadDac7Status()
        loadVerification()
        loadMine(null, append = false)
        loadFavoritesSummary()
        loadConsents()
    }

    private fun field(id: Int): EditText = findViewById(id)
    private fun text(id: Int): String = field(id).text.toString().trim()

    private fun showMessage(message: String) {
        msg.text = message
        msg.visibility = View.VISIBLE
        err.visibility = View.GONE
    }

    private fun showError(message: String) {
        if (message.isBlank()) {
            err.visibility = View.GONE
            return
        }
        err.text = message
        err.visibility = View.VISIBLE
    }

    private fun callApi(call: Call<JsonObject>, fallback: String, onOk: (JsonObject) -> Unit) {
        call.enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val body = response.body()
                    if (response.isSuccessful && body != null) onOk(body)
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

    // ---------- přehled / DAC7 ----------

    private fun loadDac7Status() {
        val view = findViewById<TextView>(R.id.dac7_status)
        client.api().dac7Status().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val o = response.body()
                if (!response.isSuccessful || o == null) return
                val reportable = J.bool(o, "isReportable")
                view.text = buildString {
                    append(getString(R.string.account_sales_this_year)).append(J.lng(o, "salesCount"))
                    append(getString(R.string.account_turnover_sep)).append(J.price(J.dec(o, "totalAmountCzk"))).append(" · ")
                    append(
                        if (reportable) getString(R.string.account_dac7_reportable)
                        else getString(R.string.account_dac7_below),
                    )
                }
                view.setTextColor(ContextCompat.getColor(this@AccountActivity, if (reportable) R.color.brand else R.color.green_dark))
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun loadVerification() {
        client.api().myVerification().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val o = response.body()
                if (!response.isSuccessful || o == null) return
                val hasDoc = J.bool(o, "hasDocument")
                val status = J.str(o, "status")
                val text = when {
                    !hasDoc -> getString(R.string.account_verif_none)
                    status == "verified" -> getString(R.string.account_verif_verified)
                    status == "rejected" -> getString(R.string.account_verif_rejected)
                    else -> getString(R.string.account_verif_pending)
                }
                val note = J.str(o, "note")
                verificationView.text = if (note.isBlank()) text else getString(R.string.account_verif_with_note, text, note)
                val bg = when {
                    hasDoc && status == "verified" -> R.drawable.bg_box_green_bg to R.color.green_dark
                    hasDoc && status == "rejected" -> R.drawable.bg_box_amber_bg to R.color.amber_dark
                    else -> R.drawable.bg_box_blue_bg to R.color.blue_text
                }
                verificationView.setBackgroundResource(bg.first)
                verificationView.setTextColor(ContextCompat.getColor(this@AccountActivity, bg.second))
                uploadDoc.text = if (hasDoc) getString(R.string.account_upload_new_document) else getString(R.string.upload_document)
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    // ---------- daňový profil ----------

    private fun loadSellerInfo() {
        client.api().mySellerInfo().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val d = response.body()
                if (!response.isSuccessful || d == null) return
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val sType = J.str(d, "sellerType").ifEmpty { "private" }
                    sellerType.setSelection(if (sType == "trader") 1 else 0)
                    val full = J.str(d, "fullName").trim()
                    val parts = if (full.isEmpty()) emptyList() else full.split(Regex("\\s+"), limit = 2)
                    field(R.id.first_name).setText(parts.getOrElse(0) { "" })
                    field(R.id.last_name).setText(parts.getOrElse(1) { "" })
                    field(R.id.dob).setText(J.str(d, "dateOfBirth"))
                    field(R.id.street).setText(J.str(d, "street"))
                    field(R.id.city).setText(J.str(d, "city"))
                    field(R.id.zip).setText(J.str(d, "postalCode"))
                    field(R.id.country).setText(J.str(d, "country").ifEmpty { "CZ" })
                    field(R.id.tax_id).setText(J.str(d, "taxId"))
                    field(R.id.ico).setText(J.str(d, "ico"))
                    field(R.id.iban).setText(J.str(d, "iban"))
                    selfCert.isChecked = J.bool(d, "selfCertification")
                    verificationBox.visibility = if (sellerType.selectedItemPosition == 1) View.VISIBLE else View.GONE
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun saveProfile() {
        showError("")
        msg.visibility = View.GONE
        val first = text(R.id.first_name)
        val last = text(R.id.last_name)
        val dob = text(R.id.dob)
        val street = text(R.id.street)
        val city = text(R.id.city)
        val zip = text(R.id.zip)
        val country = text(R.id.country).ifEmpty { "CZ" }
        val iban = text(R.id.iban)
        val error = listOfNotNull(
            Validate.personName(R.string.field_first_name, first),
            Validate.personName(R.string.field_last_name, last),
            Validate.dateOfBirth(dob),
            if (street.isEmpty()) Validate.Problem(R.string.error_street_required) else null,
            Validate.city(city),
            Validate.postalCode(zip),
            if (country.isEmpty()) Validate.Problem(R.string.error_country_required) else null,
            Validate.iban(iban),
        ).firstOrNull()
        if (error != null) {
            showError(error.text(this))
            return
        }
        val body = LinkedHashMap<String, Any?>()
        body["sellerType"] = if (sellerType.selectedItemPosition == 1) "trader" else "private"
        body["fullName"] = "$first $last"
        body["dateOfBirth"] = dob
        body["street"] = street
        body["city"] = city
        body["postalCode"] = zip
        body["country"] = country
        val taxId = text(R.id.tax_id)
        if (taxId.isNotEmpty()) body["taxId"] = taxId
        val ico = text(R.id.ico)
        if (ico.isNotEmpty()) body["ico"] = ico
        body["iban"] = Validate.ibanCompact(iban)
        body["selfCertification"] = selfCert.isChecked

        val save = findViewById<MaterialButton>(R.id.save_profile)
        save.isEnabled = false
        client.api().sellerInfo(body).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    save.isEnabled = true
                    val saved = response.body()
                    if (response.isSuccessful && saved != null) {
                        showMessage(getString(R.string.account_tax_profile_saved))
                        verificationBox.visibility = if (sellerType.selectedItemPosition == 1) View.VISIBLE else View.GONE
                        loadDac7Status()
                        loadVerification()
                    } else {
                        showError(J.errMsg(response, getString(R.string.error_save_failed)))
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    save.isEnabled = true
                    showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    // ---------- ověření obchodníka: doklad ----------

    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) ?: uri.lastPathSegment ?: "doklad" else uri.lastPathSegment ?: "doklad"
        } ?: "doklad"
    } catch (_: Exception) {
        uri.lastPathSegment ?: "doklad"
    }

    private fun uploadDocument(uri: Uri) {
        showError("")
        msg.visibility = View.GONE
        uploadDoc.isEnabled = false
        val name = displayName(uri)
        Thread {
            try {
                val declared = Files.uriSize(contentResolver, uri)
                if (declared != null && declared > 5 * 1024 * 1024) {
                    runOnUiThread { uploadFailed(getString(R.string.doc_too_large)) }
                    return@Thread
                }
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) {
                    runOnUiThread { uploadFailed(getString(R.string.error_file_read)) }
                    return@Thread
                }
                if (bytes.size > 5 * 1024 * 1024) {
                    runOnUiThread { uploadFailed(getString(R.string.doc_too_large)) }
                    return@Thread
                }
                val mime = contentResolver.getType(uri) ?: Files.sniffMime(bytes) ?: "application/octet-stream"
                val part = MultipartBody.Part.createFormData(
                    "file", name, bytes.toRequestBody(mime.toMediaTypeOrNull()),
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    client.api().idDocument(part).enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                val body = response.body()
                                if (response.isSuccessful && body != null) {
                                    pickedDocUri = null
                                    docPicked.text = getString(R.string.no_file_selected)
                                    uploadDoc.isEnabled = false
                                    showMessage(getString(R.string.document_uploaded))
                                    loadVerification()
                                } else {
                                    uploadFailed(J.errMsg(response, getString(R.string.error_upload)))
                                }
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            runOnUiThread { uploadFailed(getString(R.string.error_network, t.message)) }
                        }
                    })
                }
            } catch (e: Exception) {
                runOnUiThread { uploadFailed(getString(R.string.error_file_read_detail, e.message)) }
            }
        }.start()
    }

    private fun uploadFailed(message: String) {
        uploadDoc.isEnabled = pickedDocUri != null
        showError(message)
    }

    // ---------- moje inzeráty ----------

    private fun loadMine(cursor: String?, append: Boolean) {
        if (mineLoading) return
        mineLoading = true
        mineMore.isEnabled = false
        mineMore.text = getString(R.string.loading)
        client.api().myListings(cursor, 50).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    mineLoading = false
                    mineMore.isEnabled = true
                    mineMore.text = getString(R.string.load_more_listings)
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        if (!append) renderMine()
                        return@runOnUiThread
                    }
                    val rows = J.data(body)
                    if (append) {
                        val existing = mine.map { J.lng(it, "id") }.toSet()
                        mine.addAll(rows.filter { J.lng(it, "id") !in existing })
                    } else {
                        mine.clear()
                        mine.addAll(rows)
                    }
                    mineCursor = J.nextCursor(body)
                    renderMine()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    mineLoading = false
                    mineMore.isEnabled = true
                    mineMore.text = getString(R.string.load_more_listings)
                }
            }
        })
    }

    private fun renderMine() {
        mineList.removeAllViews()
        val dp = { v: Int -> Widgets.dp(this, v) }
        if (mine.isEmpty()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(2))
            }
            row.addView(Widgets.tv(this, getString(R.string.account_listings_empty), 13f, R.color.text_muted))
            row.addView(Widgets.tv(this, getString(R.string.tab_sell), 13f, R.color.brand, true).apply {
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener { MainActivity.openTab(this@AccountActivity, R.id.tab_sell) }
            })
            mineList.addView(row)
            mineMore.visibility = View.GONE
            return
        }
        mine.forEachIndexed { idx, l ->
            val id = J.lng(l, "id")
            val active = J.str(l, "status") == "active"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val link = Widgets.tv(
                this,
                "${J.str(l, "title")} · ${J.price(J.dec(l, "priceCzk"))}",
                14f, R.color.text_primary,
            ).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setOnClickListener { DetailActivity.open(this@AccountActivity, id) }
            }
            row.addView(link, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            if (active) {
                val edit = Widgets.tv(this, getString(R.string.edit), 13f, R.color.navy, true).apply {
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setOnClickListener { EditActivity.open(this@AccountActivity, id) }
                }
                val delete = Widgets.tv(this, getString(R.string.delete), 13f, R.color.brand).apply {
                    setPadding(dp(8), dp(4), dp(2), dp(4))
                    setOnClickListener { confirmDeleteListing(l) }
                }
                row.addView(edit)
                row.addView(delete)
            } else {
                val badge = Widgets.badge(
                    this,
                    Catalog.listingStatusLabel(this, J.str(l, "status")),
                    R.drawable.bg_chip_gray_soft,
                    R.color.text_primary,
                )
                row.addView(badge)
            }
            mineList.addView(row)
            if (idx < mine.lastIndex) {
                mineList.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                    setBackgroundColor(ContextCompat.getColor(this@AccountActivity, R.color.border_light))
                })
            }
        }
        mineMore.visibility = if (mineCursor != null) View.VISIBLE else View.GONE
    }

    private fun confirmDeleteListing(l: JsonObject) {
        val id = J.lng(l, "id")
        val title = J.str(l, "title")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.confirm_delete_listing_named, title))
            .setMessage(getString(R.string.delete_listing_warning))
            .setPositiveButton(getString(R.string.delete_listing)) { _, _ ->
                showError("")
                client.api().deleteListing(id).enqueue(object : Callback<JsonObject> {
                    override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val body = response.body()
                            if (response.isSuccessful && body != null) {
                                mine.removeAll { J.lng(it, "id") == id }
                                showMessage(getString(R.string.listing_deleted))
                                renderMine()
                            } else showError(J.errMsg(response, getString(R.string.error_delete_failed)))
                        }
                    }

                    override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) showError(getString(R.string.error_network, t.message))
                        }
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ---------- oblíbené ----------

    private fun loadFavoritesSummary() {
        Favorites.loadIds(this, client) { ids ->
            if (isFinishing || isDestroyed) return@loadIds
            favoritesTitle.text = if (ids.isNotEmpty()) getString(R.string.saved_listings_count, ids.size) else getString(R.string.saved_listings)
            if (ids.isEmpty()) {
                favoritesSummary.text = getString(R.string.saved_listings_empty)
                favoritesSummary.visibility = View.VISIBLE
                showFavorites.visibility = View.GONE
            } else {
                favoritesSummary.visibility = View.GONE
                showFavorites.text = getString(R.string.account_show_saved_count, ids.size)
                showFavorites.visibility = View.VISIBLE
            }
        }
    }

    // ---------- souhlasy a GDPR ----------

    private fun loadConsents() {
        client.api().consents().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!response.isSuccessful || body == null) {
                        showError(J.errMsg(response, getString(R.string.error_consent_load)))
                        return@runOnUiThread
                    }
                    renderConsents(J.obj(body, "current"))
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showError(getString(R.string.error_consent_load))
                    }
                }
            }
        })
    }

    private fun grantedIn(current: JsonObject, purpose: String): Boolean {
        val e = current.get(purpose) ?: return false
        return try {
            if (e.isJsonPrimitive && e.asJsonPrimitive.isBoolean) e.asBoolean else false
        } catch (_: Exception) {
            false
        }
    }

    private fun tintSwitch(sw: MaterialSwitch) {
        sw.thumbTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.white))
        sw.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                ContextCompat.getColor(this, R.color.green),
                ContextCompat.getColor(this, R.color.border),
            ),
        )
    }

    private fun bindConsentSwitch(sw: MaterialSwitch, purpose: String, initial: Boolean) {
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = initial
        sw.isEnabled = true
        sw.setOnCheckedChangeListener { _, checked ->
            if (checked != initial) saveConsent(purpose, checked, sw, initial)
        }
    }

    private fun renderConsents(current: JsonObject) {
        consentsList.removeAllViews()
        val dp = { v: Int -> Widgets.dp(this, v) }

        for (purpose in Catalog.CONSENT_PURPOSES) {
            val recorded = current.has(purpose.code)
            val granted = grantedIn(current, purpose.code)
            val status = when {
                !recorded -> getString(R.string.consent_status_none)
                granted -> getString(R.string.consent_status_granted)
                else -> getString(R.string.consent_status_denied)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(this@AccountActivity, R.drawable.bg_box_gray_bg)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(Widgets.tv(this, getString(purpose.label), 14f, R.color.navydeep, true))
            left.addView(Widgets.tv(this, getString(purpose.description), 11f, R.color.text_muted).apply {
                setPadding(0, dp(2), 0, 0)
            })
            left.addView(Widgets.tv(this, status, 11f, R.color.text_primary).apply {
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            })
            val sw = MaterialSwitch(this).apply {
                contentDescription = getString(R.string.consent_toggle_description, getString(purpose.label))
                tintSwitch(this)
                bindConsentSwitch(this, purpose.code, granted)
            }
            row.addView(sw)
            consentsList.addView(row)
        }
    }

    private fun saveConsent(purpose: String, granted: Boolean, sw: MaterialSwitch, original: Boolean) {
        showError("")
        msg.visibility = View.GONE
        sw.isEnabled = false
        client.api().consent(mapOf("purpose" to purpose, "granted" to granted)).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!response.isSuccessful || response.body() == null) {
                        bindConsentSwitch(sw, purpose, original)
                        showError(J.errMsg(response, getString(R.string.error_consent_save)))
                    } else {
                        showMessage(getString(R.string.consent_saved))
                        loadConsents()
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    bindConsentSwitch(sw, purpose, original)
                    showError(getString(R.string.error_consent_save))
                }
            }
        })
    }

    private fun exportMe() {
        showError("")
        msg.visibility = View.GONE
        client.api().exportMe().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        showError(J.errMsg(response, getString(R.string.error_export_failed)))
                        return@runOnUiThread
                    }
                    val pretty = GsonBuilder().setPrettyPrinting().create().toJson(body)
                    PendingFile.put(this@AccountActivity, PENDING_EXPORT, pretty.toByteArray(Charsets.UTF_8))
                    try {
                        createExport.launch("moje-data.json")
                    } catch (e: Exception) {
                        PendingFile.clear(this@AccountActivity, PENDING_EXPORT)
                        showError(getString(R.string.error_export_start, e.message))
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    private fun confirmDeleteAccount() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.confirm_delete_account_title))
            .setMessage(getString(R.string.confirm_delete_account_text))
            .setPositiveButton(getString(R.string.delete_account)) { _, _ ->
                showError("")
                client.api().deleteMe().enqueue(object : Callback<JsonObject> {
                    override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val body = response.body()
                            if (response.isSuccessful && body != null) {
                                client.clearAuth()
                                MainActivity.openHome(this@AccountActivity)
                            } else showError(J.errMsg(response, getString(R.string.error_delete_account)))
                        }
                    }

                    override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) showError(getString(R.string.error_network, t.message))
                        }
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private companion object {
        const val STATE_DOC_URI = "account_doc_uri"
        const val PENDING_EXPORT = "account_export.json"
    }
}
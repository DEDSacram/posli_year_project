package cz.bazar.android.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.J
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Ui
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.views.MapView
import java.io.File
import java.io.FileOutputStream

/**
 * Detail inzerátu: galerie + lightbox, počet zájemců, sdílení (odkaz / WhatsApp / Google Lens),
 * akce (koupit / zájem / nabídka / oblíbené), spotřebitelská práva a recenze.
 */
class DetailActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private var listingId = -1L
    private var item: JsonObject? = null
    private var currentPhotoIndex = 0
    private var galleryUrls = ArrayList<String>()

    /** Po návratu z úpravy inzerát znovu načíst, aby detail ukazoval nové údaje i fotky. */
    private var reloadOnResume = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Maps.init(this)
        setContentView(R.layout.activity_detail)
        Maps.setup(findViewById(R.id.listing_map))
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener {
            finish()
        }
        listingId = intent.getLongExtra("id", -1)
        setupShareActions()
        load()
    }

    override fun onResume() {
        super.onResume()
        client = BazarClient.get(this)
        findViewById<MapView>(R.id.listing_map).onResume()
        if (reloadOnResume) {
            reloadOnResume = false
            load()
        }
    }

    override fun onPause() {
        findViewById<MapView>(R.id.listing_map).onPause()
        super.onPause()
    }

    private fun load() {
        client.api().listing(listingId).enqueue(
            object : Ui<JsonObject>(this, "Inzerát nenačten") {
                override fun ok(data: JsonObject) {
                    item = data
                    render()
                }
            },
        )
    }

    private fun render() {
        val item = item ?: return
        title = J.str(item, "title")
        findViewById<TextView>(R.id.title).text = J.str(item, "title")
        findViewById<TextView>(R.id.price).text = J.price(J.lng(item, "priceCzk"))
        findViewById<TextView>(R.id.meta).text =
            J.str(item, "condition") + " · " + J.str(item, "category") + " · " + J.str(item, "city")
        findViewById<TextView>(R.id.desc).text = J.str(item, "description")

        val seller = J.str(item, "sellerName").ifEmpty { "#${J.lng(item, "sellerId")}" }
        val sellerView = findViewById<TextView>(R.id.seller)
        sellerView.text = getString(R.string.seller_label, seller)
        val sellerId = J.lng(item, "sellerId")
        sellerView.setOnClickListener { ProfileActivity.open(this, sellerId) }

        renderGallery(item)
        renderMap(item)
        renderRights(item)
        loadInterestCount()

        val me = client.userId()
        val owner = me != null && me == sellerId
        findViewById<View>(R.id.owner_box).visibility = if (owner) View.VISIBLE else View.GONE
        listOf(R.id.btn_buy, R.id.btn_interest, R.id.btn_fav, R.id.btn_contact, R.id.btn_offer_row)
            .forEach { findViewById<View>(it).visibility = if (owner) View.GONE else View.VISIBLE }

        findViewById<Button>(R.id.btn_buy).setOnClickListener { buy() }
        findViewById<Button>(R.id.btn_interest).setOnClickListener {
            openChatWith(getString(R.string.msg_interest))
        }
        findViewById<Button>(R.id.btn_contact).setOnClickListener { openChatWith(null) }
        findViewById<Button>(R.id.btn_fav).setOnClickListener { toggleFav() }
        findViewById<Button>(R.id.btn_offer).setOnClickListener { offer() }
        findViewById<Button>(R.id.btn_edit).setOnClickListener {
            reloadOnResume = true
            EditActivity.open(this, listingId)
        }
        findViewById<Button>(R.id.btn_delete).setOnClickListener { confirmDelete() }
        findViewById<Button>(R.id.btn_report).setOnClickListener { sendReport() }

        refreshFavLabel()
        loadRating(sellerId)
        loadReviews(sellerId)
        checkReviewEligibility(sellerId, owner)
    }

    // ---------- 1. Počet zájemců (GET /chat/interest) ----------

    private fun loadInterestCount() {
        val badge = findViewById<TextView>(R.id.interest_badge)
        badge.visibility = View.GONE
        client.api().interest(listingId).enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(body: JsonObject) {
                    val count = listOf("count", "interestCount", "interestedCount", "total")
                        .map { J.lng(body, it) }
                        .firstOrNull { it > 0L }
                        ?: 0L
                    if (count > 0L) {
                        badge.text = "$count zájemců"
                        badge.visibility = View.VISIBLE
                    } else {
                        badge.visibility = View.GONE
                    }
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                    badge.visibility = View.GONE
                }
            },
        )
    }

    // ---------- 2. Galerie + plnohodnotný lightbox ----------

    private fun renderGallery(item: JsonObject) {
        val gallery = findViewById<LinearLayout>(R.id.gallery)
        gallery.removeAllViews()
        galleryUrls.clear()
        currentPhotoIndex = 0

        val images = J.arr(item, "images")
        if (images.isEmpty()) {
            gallery.addView(TextView(this).apply { setText(R.string.no_photos) })
            return
        }

        images.forEachIndexed { idx, img ->
            val url = ImageLoader.url(client.baseUrl(), listingId, J.lng(img, "id"))
            galleryUrls.add(url)
            val iv = ImageView(this).apply {
                contentDescription = getString(R.string.photo_description)
                layoutParams = LinearLayout.LayoutParams(600, 450)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(0, 0, 8, 0)
                setOnClickListener {
                    currentPhotoIndex = idx
                    openLightbox(idx)
                }
            }
            ImageLoader.load(iv, url, client)
            gallery.addView(iv)
        }
    }

    private fun openLightbox(startIndex: Int) {
        if (galleryUrls.isEmpty()) return
        GalleryLightboxDialog.newInstance(galleryUrls, startIndex) { selected ->
            currentPhotoIndex = selected
        }.show(supportFragmentManager, "gallery_lightbox")
    }

    // ---------- 3. Rychlé sdílení (odkaz / schránka / WhatsApp / Google Lens) ----------

    private fun listingShareUrl(): String {
        val base = client.baseUrl().trimEnd('/')
        val root = if (base.endsWith("/api")) base.removeSuffix("/api") else base
        return "$root/listings/$listingId"
    }

    private fun listingShareText(): String {
        val titleText = item?.let { J.str(it, "title") }.orEmpty().ifEmpty { "Inzerát" }
        val priceVal = item?.let { J.lng(it, "priceCzk") } ?: 0L
        val pricePart = if (priceVal > 0L) " (${J.price(priceVal)})" else ""
        return "$titleText$pricePart — ${listingShareUrl()}"
    }

    private fun setupShareActions() {
        findViewById<Button>(R.id.btn_share).setOnClickListener {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, item?.let { J.str(it, "title") }.orEmpty())
                putExtra(Intent.EXTRA_TEXT, listingShareText())
            }
            startActivity(Intent.createChooser(intent, "Sdílet inzerát"))
        }

        findViewById<Button>(R.id.btn_copy_link).setOnClickListener {
            val url = listingShareUrl()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Odkaz na inzerát", url))
            Toast.makeText(this, "Odkaz zkopírován", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btn_whatsapp).setOnClickListener {
            val text = listingShareText()
            val waIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                setPackage("com.whatsapp")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            if (waIntent.resolveActivity(packageManager) != null) {
                startActivity(waIntent)
            } else {
                val fallback = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(fallback, "Sdílet přes"))
            }
        }

        findViewById<Button>(R.id.btn_lens).setOnClickListener {
            shareActivePhotoToGoogleLens()
        }
    }

    private fun shareActivePhotoToGoogleLens() {
        if (galleryUrls.isEmpty()) {
            Toast.makeText(this, "Inzerát nemá žádnou fotku", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = currentPhotoIndex.coerceIn(0, galleryUrls.lastIndex)
        val photoUrl = galleryUrls[idx]

        Thread {
            try {
                val outDir = File(cacheDir, "shared_images").apply { mkdirs() }
                val outFile = File(outDir, "lens_${listingId}_$idx.jpg")
                val reqBuilder = Request.Builder().url(photoUrl)
                val authToken = client.token()
                if (!authToken.isNullOrBlank()) {
                    reqBuilder.addHeader("Authorization", "Bearer $authToken")
                }
                val okHttp = OkHttpClient()
                okHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Prázdné tělo")
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                }

                val authority = "${packageName}.fileprovider"
                val contentUri: Uri = FileProvider.getUriForFile(this, authority, outFile)

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    launchLensWithUri(contentUri)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, "Nepodařilo se připravit fotku pro Google Lens", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun launchLensWithUri(uri: Uri) {
        val lensPackages = listOf(
            "com.google.ar.lens",
            "com.google.android.googlequicksearchbox",
        )
        for (pkg in lensPackages) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                setPackage(pkg)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                return
            }
        }

        val fallback = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(fallback, "Vyhledat obrázek"))
    }

    // ---------- 4. Recenze po dokončeném nákupu ----------

    private fun checkReviewEligibility(sellerId: Long, isOwner: Boolean) {
        val btn = findViewById<Button>(R.id.btn_write_review)
        btn.visibility = View.GONE
        if (isOwner || !client.isLoggedIn()) return

        client.api().myTransactions("buyer").enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(page: JsonObject) {
                    val txList = J.data(page)
                    val completedTx = txList.firstOrNull { tx ->
                        J.lng(tx, "listingId") == listingId &&
                                J.str(tx, "status").lowercase() in setOf("completed", "done", "finished")
                    } ?: return

                    val txId = J.lng(completedTx, "id")
                    client.api().reviews(sellerId, null, 30).enqueue(
                        object : Ui<JsonObject>(this@DetailActivity, "") {
                            override fun ok(revPage: JsonObject) {
                                val me = client.userId()
                                val alreadyReviewed = J.data(revPage).any { r ->
                                    val sameTx = txId > 0L && J.lng(r, "transactionId") == txId
                                    val byMe = me != null && J.lng(r, "reviewerId") == me &&
                                            J.lng(r, "listingId") == listingId
                                    sameTx || byMe
                                }
                                if (!alreadyReviewed) {
                                    btn.visibility = View.VISIBLE
                                    btn.setOnClickListener { openWriteReviewDialog(txId, sellerId) }
                                }
                            }

                            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
                        },
                    )
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    private fun openWriteReviewDialog(transactionId: Long, sellerId: Long) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val ratingGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val radioIds = mutableListOf<Int>()
        for (score in 1..5) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = "$score ★"
                if (score == 5) isChecked = true
            }
            radioIds.add(rb.id)
            ratingGroup.addView(rb)
        }
        val commentInput = EditText(this).apply {
            hint = "Napište své hodnocení nákupu"
            minLines = 2
        }
        box.addView(ratingGroup)
        box.addView(commentInput)

        AlertDialog.Builder(this)
            .setTitle("Napsat recenzi")
            .setView(box)
            .setPositiveButton("Odeslat") { _, _ ->
                val checkedIdx = radioIds.indexOf(ratingGroup.checkedRadioButtonId)
                val ratingValue = if (checkedIdx >= 0) checkedIdx + 1 else 5
                val textValue = commentInput.text.toString().trim()
                if (textValue.isEmpty()) {
                    Toast.makeText(this, "Vyplňte text recenze", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val payload = mutableMapOf<String, Any>(
                    "rating" to ratingValue,
                    "text" to textValue,
                    "listingId" to listingId,
                )
                if (transactionId > 0L) payload["transactionId"] = transactionId

                client.api().review(transactionId.coerceAtLeast(listingId), payload).enqueue(
                    object : Ui<JsonObject>(this, "Recenzi se nepodařilo odeslat") {
                        override fun ok(body: JsonObject) {
                            Toast.makeText(this@DetailActivity, "Recenze byla uložena", Toast.LENGTH_SHORT).show()
                            loadRating(sellerId)
                            loadReviews(sellerId)
                            checkReviewEligibility(sellerId, false)
                        }
                    },
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- Existující logika detailu ----------

    /** Upozornění na právo odstoupení (u obchodníka 14 dní dle § 1829 OZ). */
    private fun renderRights(item: JsonObject) {
        client.api().rightsInfo(listingId).enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(info: JsonObject) {
                    findViewById<TextView>(R.id.rights).text = J.str(info, "explanationCs")
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    private fun needLogin(): Boolean {
        if (client.isLoggedIn()) return false
        Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
        AuthActivity.open(this)
        return true
    }

    private fun buy() {
        if (needLogin()) return
        client.api().reserve(mapOf("listingId" to listingId)).enqueue(
            object : Ui<JsonObject>(this, "Rezervace selhala") {
                override fun ok(tx: JsonObject) {
                    val item = item ?: return
                    openChatWith(
                        getString(
                            R.string.msg_reserve,
                            J.str(item, "title"),
                            J.price(J.lng(item, "priceCzk")),
                            J.lng(tx, "id"),
                        ),
                    )
                }
            },
        )
    }

    /** Otevře konverzaci a případně pošle předvyplněnou zprávu. */
    private fun openChatWith(message: String?) {
        if (needLogin()) return
        client.api().conversation(mapOf("listingId" to listingId)).enqueue(
            object : Ui<JsonObject>(this, "Chat selhal") {
                override fun ok(conv: JsonObject) {
                    val convId = J.lng(conv, "id")
                    if (message.isNullOrEmpty()) {
                        ChatActivity.openThread(this@DetailActivity, convId)
                        return
                    }
                    client.api().message(
                        mapOf("conversationId" to convId, "bodyText" to message),
                    ).enqueue(
                        object : Ui<JsonObject>(this@DetailActivity, "Zpráva se neposlala") {
                            override fun ok(body: JsonObject) =
                                ChatActivity.openThread(this@DetailActivity, convId)
                        },
                    )
                }
            },
        )
    }

    private fun offer() {
        val value = findViewById<EditText>(R.id.offer).text.toString().trim()
        if (value.isEmpty()) {
            Toast.makeText(this, R.string.offer_required, Toast.LENGTH_LONG).show()
            return
        }
        val item = item ?: return
        openChatWith(getString(R.string.msg_offer, value, J.str(item, "title")))
    }

    private fun toggleFav() {
        if (!client.isLoggedIn()) {
            val nowFavorite = cz.bazar.android.util.GuestFavorites.toggle(this, listingId)
            findViewById<Button>(R.id.btn_fav).apply {
                tag = nowFavorite
                setText(if (nowFavorite) R.string.in_fav else R.string.add_fav)
            }
            return
        }
        val button = findViewById<Button>(R.id.btn_fav)
        val has = button.tag as? Boolean ?: false
        val callback = object : Ui<JsonObject>(this, "Akce selhala") {
            override fun ok(body: JsonObject) = refreshFavLabel()
        }
        if (has) client.api().removeFavorite(listingId).enqueue(callback)
        else client.api().addFavorite(listingId).enqueue(callback)
    }

    private fun refreshFavLabel() {
        if (!client.isLoggedIn()) {
            val has = cz.bazar.android.util.GuestFavorites.isFavorite(this, listingId)
            findViewById<Button>(R.id.btn_fav).apply {
                tag = has
                setText(if (has) R.string.in_fav else R.string.add_fav)
            }
            return
        }
        client.api().favoriteIds().enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(body: JsonObject) {
                    val has = J.longs(body, "ids").contains(listingId)
                    findViewById<Button>(R.id.btn_fav).apply {
                        tag = has
                        setText(if (has) R.string.in_fav else R.string.add_fav)
                    }
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    /** Místo vyzvednutí — stejně jako web: mapa jen se souřadnicemi, jinak jen hláška. */
    private fun renderMap(item: JsonObject) {
        val map = findViewById<MapView>(R.id.listing_map)
        val note = findViewById<TextView>(R.id.listing_map_note)
        val lat = J.dbl(item, "lat", Double.NaN)
        val lon = J.dbl(item, "lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) {
            map.visibility = View.GONE
            note.setText(R.string.listing_no_location)
            return
        }
        map.visibility = View.VISIBLE
        map.controller.setZoom(Maps.POINT_ZOOM)
        map.controller.setCenter(org.osmdroid.util.GeoPoint(lat, lon))
        Maps.showPoint(map, lat, lon, J.str(item, "title"), recenter = false)
        note.setText(R.string.listing_map_note)
    }

    private fun loadRating(sellerId: Long) {
        client.api().rating(sellerId).enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(body: JsonObject) {
                    val view = findViewById<TextView>(R.id.seller)
                    view.text = "${view.text}  ★ ${J.num1(body, "average")} (${J.lng(body, "count")})"
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    private fun loadReviews(sellerId: Long) {
        client.api().reviews(sellerId, null, 10).enqueue(
            object : Ui<JsonObject>(this, "") {
                override fun ok(page: JsonObject) {
                    val box = findViewById<LinearLayout>(R.id.reviews)
                    box.removeAllViews()
                    val reviews = J.data(page)
                    val me = client.userId()
                    if (reviews.isEmpty()) {
                        box.addView(TextView(this@DetailActivity).apply { setText(R.string.no_reviews) })
                        return
                    }
                    for (r in reviews) {
                        box.addView(reviewRow(r))
                        if (me != null && J.lng(r, "revieweeId") == me) {
                            box.addView(reviewActions(r))
                        }
                    }
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    private fun reviewRow(r: JsonObject): TextView {
        val text = buildString {
            append("★ ").append(J.str(r, "rating")).append(" — ").append(J.str(r, "text"))
            val response = J.str(r, "responseText")
            if (response.isNotEmpty()) append("\n↳ ").append(response)
            when (J.str(r, "disputeStatus")) {
                "open" -> append("\n(námitka se řeší)")
                "rejected" -> append("\n(námitka zamítnuta)")
                else -> Unit
            }
        }
        return TextView(this).apply {
            this.text = text
            setPadding(0, 8, 0, 8)
        }
    }

    private fun reviewActions(r: JsonObject): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val reviewId = J.lng(r, "id")

        if (J.str(r, "responseText").isEmpty()) {
            box.addView(
                Button(this).apply {
                    setText(R.string.reply)
                    setOnClickListener { replyTo(reviewId) }
                },
            )
        }
        if (J.str(r, "disputeStatus").isEmpty()) {
            box.addView(
                Button(this).apply {
                    setText(R.string.dispute)
                    setOnClickListener { dispute(reviewId) }
                },
            )
        }
        return box
    }

    private fun replyTo(reviewId: Long) {
        val input = EditText(this).apply { hint = getString(R.string.reply_hint) }
        AlertDialog.Builder(this)
            .setTitle(R.string.reply)
            .setView(input)
            .setPositiveButton(R.string.send) { _, _ ->
                client.api().respond(reviewId, mapOf("text" to input.text.toString().trim()))
                    .enqueue(
                        object : Ui<JsonObject>(this, "Odpověď se neuložila") {
                            override fun ok(body: JsonObject) {
                                loadRating(J.lng(item ?: JsonObject(), "sellerId"))
                                load()
                            }
                        },
                    )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Námitka proti hodnocení — rozhodne administrátor. */
    private fun dispute(reviewId: Long) {
        val input = EditText(this).apply { hint = getString(R.string.dispute_hint) }
        AlertDialog.Builder(this)
            .setTitle(R.string.dispute)
            .setMessage(R.string.dispute_explained)
            .setView(input)
            .setPositiveButton(R.string.dispute) { _, _ ->
                val reason = input.text.toString().trim()
                if (reason.length < 10) {
                    Toast.makeText(this, R.string.dispute_too_short, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                client.api().disputeReview(reviewId, mapOf("reason" to reason)).enqueue(
                    object : Ui<JsonObject>(this, "Námitka se neposlala") {
                        override fun ok(body: JsonObject) {
                            Toast.makeText(this@DetailActivity, R.string.dispute_sent, Toast.LENGTH_LONG).show()
                            load()
                        }
                    },
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage(R.string.confirm_delete_listing)
            .setPositiveButton(R.string.delete_listing) { _, _ ->
                client.api().deleteListing(listingId).enqueue(
                    object : Ui<JsonObject>(this, "Smazání selhalo") {
                        override fun ok(body: JsonObject) = finish()
                    },
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun sendReport() {
        if (needLogin()) return
        val reason = findViewById<EditText>(R.id.report).text.toString().trim()
        if (reason.isEmpty()) {
            Toast.makeText(this, R.string.report_reason_required, Toast.LENGTH_LONG).show()
            return
        }
        client.api().report(
            mapOf("targetType" to "listing", "targetId" to listingId, "reason" to reason),
        ).enqueue(
            object : Ui<JsonObject>(this, "Hlášení selhalo") {
                override fun ok(body: JsonObject) {
                    findViewById<EditText>(R.id.report).setText("")
                    Toast.makeText(this@DetailActivity, R.string.report_sent, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    companion object {
        fun open(ctx: Context, id: Long) {
            ctx.startActivity(
                Intent(ctx, DetailActivity::class.java).putExtra("id", id),
            )
        }
    }
}
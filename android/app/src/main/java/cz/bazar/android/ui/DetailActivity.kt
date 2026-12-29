package cz.bazar.android.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AspectImageView
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.ImageVariant
import cz.bazar.android.util.J
import cz.bazar.android.util.Maps
import cz.bazar.android.util.RecentStore
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.views.MapView
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder

/**
 * Detail inzerátu — pořadí a funkce jako web `ListingDetail.tsx`:
 * galerie + lightbox, titulek, popis, odznaky, údaje, cena, akce podle role
 * a stavu, prodejce s hodnocením/odznaky, právo odstoupení, mapa, recenze
 * (vč. odpovědi/námitky), recenze po nákupu a nahlášení.
 */
class DetailActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private var listingId = -1L
    private var item: JsonObject? = null
    private var currentPhotoIndex = 0
    /** Fotka vybraná před otočením telefonu — použije se po načtení galerie. */
    private var restorePhotoIndex: Int? = null
    /** ID fotek v galerii (pořadí jako na serveru); URL se staví podle potřebné velikosti. */
    private val galleryIds = ArrayList<Long>()
    private val thumbViews = ArrayList<FrameLayout>()
    private var isFav = false
    private var reloadOnResume = false
    private var firstResume = true

    private var eligibleTxIds = ArrayList<Long>()

    private lateinit var titleView: TextView
    private lateinit var imageMain: AspectImageView
    private lateinit var galleryEmpty: TextView
    private lateinit var map: MapView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Maps.init(this)
        setContentView(R.layout.activity_detail)
        SystemBars.apply(this)
        Maps.setup(findViewById(R.id.listing_map))
        map = findViewById(R.id.listing_map)
        client = BazarClient.get(this)
        listingId = intent.getLongExtra("id", -1)
        titleView = findViewById(R.id.title)
        imageMain = findViewById(R.id.image_main)
        galleryEmpty = findViewById(R.id.gallery_empty)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        imageMain.setOnClickListener { openLightbox() }
        findViewById<View>(R.id.detail_prev).setOnClickListener {
            if (galleryIds.isNotEmpty()) selectPhoto((currentPhotoIndex - 1 + galleryIds.size) % galleryIds.size)
        }
        findViewById<View>(R.id.detail_next).setOnClickListener {
            if (galleryIds.isNotEmpty()) selectPhoto((currentPhotoIndex + 1) % galleryIds.size)
        }

        setupActions()
        restorePhotoIndex = savedInstanceState?.getInt(STATE_PHOTO_INDEX)
        // Galerii na celou obrazovku obnoví FragmentManager sám, jen bez odkazu zpět
        // na tuto (novou) instanci — znovu ho připojit, ať listování mění i hlavní fotku.
        (supportFragmentManager.findFragmentByTag(LIGHTBOX_TAG) as? GalleryLightboxDialog)
            ?.setOnPageChanged { selected -> if (selected in galleryIds.indices) selectPhoto(selected) }
        titleView.text = getString(R.string.loading)
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PHOTO_INDEX, currentPhotoIndex)
    }

    override fun onResume() {
        super.onResume()
        client = BazarClient.get(this)
        map.onResume()
        if (firstResume) {
            firstResume = false
            refreshFavorites()
        } else {
            reloadOnResume = false
            load()
        }
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    private fun load() {
        findViewById<TextView>(R.id.detail_error).visibility = View.GONE
        client.api().listing(listingId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    val err = findViewById<TextView>(R.id.detail_error)
                    err.text = J.errMsg(response, getString(R.string.error_listing_not_loaded))
                    err.visibility = View.VISIBLE
                    titleView.text = ""
                    return
                }
                item = body
                RecentStore.add(this@DetailActivity, listingId)
                render()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                val err = findViewById<TextView>(R.id.detail_error)
                err.text = getString(R.string.error_network, t.message)
                err.visibility = View.VISIBLE
                titleView.text = ""
            }
        })
    }

    private fun render() {
        val data = item ?: return
        val titleText = J.str(data, "title")
        titleView.text = titleText
        this.title = titleText
        val description = J.str(data, "description")
        findViewById<TextView>(R.id.desc_box).text = description
        findViewById<TextView>(R.id.facts).text = getString(
            R.string.detail_facts,
            J.str(data, "condition"),
            Catalog.catLabel(this, J.str(data, "category")),
            J.str(data, "city"),
        )
        findViewById<TextView>(R.id.price).text = J.price(J.dec(data, "priceCzk"))

        val sellerId = J.lng(data, "sellerId")
        val me = client.userId()
        val owner = client.isLoggedIn() && me == sellerId
        val status = J.str(data, "status").ifEmpty { "active" }
        val isActive = status == "active"
        val statusLabel = Catalog.listingStatusLabel(this, status)

        val statusBadge = findViewById<TextView>(R.id.status_badge)
        if (isActive) {
            statusBadge.visibility = View.GONE
        } else {
            statusBadge.text = statusLabel
            statusBadge.visibility = View.VISIBLE
        }
        val reserved = isActive && J.bool(data, "reserved")
        val reservedForMe = reserved && J.bool(data, "reservedForMe")
        val reservedForOther = reserved && !reservedForMe && !owner
        val reservedBadge = findViewById<TextView>(R.id.reserved_badge)
        if (reserved) {
            reservedBadge.text = when {
                reservedForMe -> getString(R.string.reserved_for_you)
                owner && J.str(data, "reservedBuyerName").isNotBlank() ->
                    getString(R.string.reserved_for_named, J.str(data, "reservedBuyerName"))
                else -> getString(R.string.reserved_short)
            }
            reservedBadge.visibility = View.VISIBLE
        } else {
            reservedBadge.visibility = View.GONE
        }
        val buyButton = findViewById<MaterialButton>(R.id.btn_buy)
        buyButton.isEnabled = !reservedForOther
        buyButton.text = when {
            reservedForOther -> getString(R.string.reserved_other)
            reservedForMe -> getString(R.string.reserved_for_you)
            else -> getString(R.string.buy_now)
        }

        renderGallery(data)
        renderMap(data)
        renderSeller(data, sellerId)

        findViewById<View>(R.id.buyer_actions).visibility = if (!owner && isActive) View.VISIBLE else View.GONE
        val inactiveNotice = findViewById<TextView>(R.id.inactive_notice_box)
        val inactiveActions = findViewById<View>(R.id.inactive_actions)
        if (!owner && !isActive) {
            inactiveNotice.text = getString(R.string.detail_inactive, statusLabel)
            inactiveNotice.visibility = View.VISIBLE
            inactiveActions.visibility = View.VISIBLE
        } else {
            inactiveNotice.visibility = View.GONE
            inactiveActions.visibility = View.GONE
        }

        val ownerActions = findViewById<View>(R.id.owner_actions)
        ownerActions.visibility = if (owner) View.VISIBLE else View.GONE
        val ownerNotice = findViewById<TextView>(R.id.owner_inactive_notice)
        if (owner && !isActive) {
            ownerNotice.text = getString(R.string.detail_not_editable, statusLabel)
            ownerNotice.visibility = View.VISIBLE
        } else ownerNotice.visibility = View.GONE
        findViewById<View>(R.id.btn_edit).visibility = if (owner && isActive) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_delete).visibility = if (owner && isActive) View.VISIBLE else View.GONE

        findViewById<View>(R.id.report_section).visibility =
            if (client.isLoggedIn() && !owner && isActive) View.VISIBLE else View.GONE

        refreshFavorites()
        loadInterestCount()
        loadRating(sellerId)
        loadBadges(sellerId)
        loadRights(owner)
        loadReviews(sellerId)
        checkReviewEligibility(sellerId, owner, isActive)
    }

    // ---------- galerie + lightbox ----------

    private fun renderGallery(data: JsonObject) {
        val images = J.arr(data, "images")
        galleryIds.clear()
        thumbViews.clear()
        val thumbs = findViewById<LinearLayout>(R.id.thumbs)
        thumbs.removeAllViews()
        val thumbScroll = findViewById<View>(R.id.thumb_scroll)
        currentPhotoIndex = 0

        if (images.isEmpty()) {
            findViewById<View>(R.id.gallery_frame).visibility = View.GONE
            thumbScroll.visibility = View.GONE
            return
        }
        findViewById<View>(R.id.gallery_frame).visibility = View.VISIBLE
        galleryEmpty.visibility = View.GONE
        imageMain.visibility = View.VISIBLE
        thumbScroll.visibility = View.VISIBLE

        val dp = { v: Int -> Widgets.dp(this, v) }
        images.forEachIndexed { idx, img ->
            galleryIds.add(J.lng(img, "id"))
        }
        // Náhledy jen dalších fotek (hlavní fotka už je nahoře — žádná duplicita).
        images.drop(1).forEachIndexed { extraIdx, img ->
            val idx = extraIdx + 1
            val box = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(78), dp(58)).apply { marginEnd = dp(6) }
                background = ContextCompat.getDrawable(this@DetailActivity, R.drawable.bg_thumb_normal)
                clipToOutline = true
                setPadding(dp(2), dp(2), dp(2), dp(2))
                contentDescription = getString(R.string.photo_n, idx + 1)
                setOnClickListener { selectPhoto(idx) }
            }
            val iv = AspectImageView(this).apply {
                aspectRatio = 4f / 3f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = null
            }
            ImageLoader.load(iv, photoUrl(idx, ImageVariant.THUMB), client)
            box.addView(iv)
            thumbViews.add(box)
            thumbs.addView(box)
        }
        thumbScroll.visibility = if (images.size > 1) View.VISIBLE else View.GONE
        val multiple = images.size > 1
        findViewById<View>(R.id.detail_prev).visibility = if (multiple) View.VISIBLE else View.GONE
        findViewById<View>(R.id.detail_next).visibility = if (multiple) View.VISIBLE else View.GONE
        findViewById<View>(R.id.detail_counter).visibility = if (multiple) View.VISIBLE else View.GONE
        selectPhoto(restorePhotoIndex ?: 0)
        restorePhotoIndex = null
    }

    private fun selectPhoto(index: Int) {
        if (galleryIds.isEmpty()) return
        currentPhotoIndex = index.coerceIn(0, galleryIds.lastIndex)
        ImageLoader.load(imageMain, photoUrl(currentPhotoIndex, ImageVariant.MEDIUM), client)
        thumbViews.forEachIndexed { i, view ->
            view.background = ContextCompat.getDrawable(
                this,
                if (i + 1 == currentPhotoIndex) R.drawable.bg_thumb_selected else R.drawable.bg_thumb_normal,
            )
        }
        findViewById<TextView>(R.id.detail_counter).text = "${currentPhotoIndex + 1} / ${galleryIds.size}"
    }

    private fun openLightbox() {
        if (galleryIds.isEmpty()) return
        // Galerie na celou obrazovku se zoomem jako jediná stahuje plnou velikost.
        val fullUrls = ArrayList(galleryIds.indices.map { photoUrl(it, ImageVariant.FULL) })
        GalleryLightboxDialog.newInstance(fullUrls, currentPhotoIndex) { selected ->
            if (selected in galleryIds.indices) selectPhoto(selected)
        }.show(supportFragmentManager, LIGHTBOX_TAG)
    }

    private fun photoUrl(index: Int, variant: ImageVariant): String =
        ImageLoader.url(client.baseUrl(), listingId, galleryIds[index], variant)

    // ---------- prodejce: jméno, hodnocení, odznaky ----------

    private fun renderSeller(data: JsonObject, sellerId: Long) {
        val name = J.str(data, "sellerName").ifEmpty { "#$sellerId" }
        val sellerView = findViewById<TextView>(R.id.seller)
        sellerView.text = getString(R.string.seller_label, name)
        sellerView.setOnClickListener { ProfileActivity.open(this, sellerId) }
    }

    private fun loadRating(sellerId: Long) {
        val view = findViewById<TextView>(R.id.seller_rating)
        view.visibility = View.GONE
        SellerInfoCache.rating(client, sellerId) { r ->
            if (isFinishing || isDestroyed) return@rating
            if (r != null && r.count > 0) {
                view.text = getString(R.string.rating_value_count, SellerInfoCache.formatRating(r.average), r.count)
                view.setTextColor(ContextCompat.getColor(this, R.color.green))
                view.visibility = View.VISIBLE
            } else if (r != null) {
                view.text = getString(R.string.rating_empty)
                view.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
                view.visibility = View.VISIBLE
            } else view.visibility = View.GONE
        }
    }

    private fun loadBadges(sellerId: Long) {
        val scroll = findViewById<View>(R.id.seller_badges_scroll)
        val row = findViewById<LinearLayout>(R.id.seller_badges)
        scroll.visibility = View.GONE
        row.removeAllViews()
        SellerInfoCache.badges(client, sellerId) { b ->
            if (isFinishing || isDestroyed || b == null) return@badges
            row.removeAllViews()
            val dp = { v: Int -> Widgets.dp(this, v) }
            fun addChip(text: String, bgRes: Int, textColorRes: Int) {
                val chip = Widgets.badge(this, text, bgRes, textColorRes)
                chip.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(4) }
                row.addView(chip)
            }
            if (J.bool(b, "trader")) addChip(getString(R.string.seller_type_trader), R.drawable.bg_chip_navy, R.color.white)
            else addChip(getString(R.string.seller_type_private), R.drawable.bg_chip_gray, R.color.text_primary)
            if (J.bool(b, "verifiedTrader")) addChip(getString(R.string.badge_verified_trader), R.drawable.bg_chip_navy, R.color.white)
            if (J.bool(b, "trustedSeller")) addChip(getString(R.string.badge_trusted_seller), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "highlyRated")) addChip(getString(R.string.badge_high_rating), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "experienced")) addChip(getString(R.string.badge_experienced), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "cleanRecord")) addChip(getString(R.string.badge_no_complaints), R.drawable.bg_chip_green, R.color.white)
            scroll.visibility = if (row.childCount > 0) View.VISIBLE else View.GONE
        }
    }

    // ---------- počet zájemců ----------

    private fun loadInterestCount() {
        val badge = findViewById<TextView>(R.id.interest_badge)
        badge.visibility = View.GONE
        client.api().interest(listingId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) return
                // Backend (ChatService.interest) vrací počet různých zájemců jako `interestCount`.
                val count = J.lng(body, "interestCount")
                if (count > 0L) {
                    badge.text = getString(R.string.detail_interest_count, count)
                    badge.visibility = View.VISIBLE
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    // ---------- právo odstoupení od smlouvy ----------

    private fun loadRights(isOwner: Boolean) {
        val box = findViewById<LinearLayout>(R.id.withdrawal_box)
        box.removeAllViews()
        box.visibility = View.GONE
        if (isOwner) return
        client.api().rightsInfo(listingId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) return
                val applies = J.bool(body, "withdrawalApplies")
                box.background = ContextCompat.getDrawable(
                    this@DetailActivity,
                    if (applies) R.drawable.bg_box_blue_bg else R.drawable.bg_box_gray_bg,
                )
                val dp = { v: Int -> Widgets.dp(this@DetailActivity, v) }
                box.setPadding(dp(12), dp(10), dp(12), dp(10))
                box.addView(Widgets.tv(
                    this@DetailActivity,
                    if (applies) getString(R.string.detail_withdrawal_applies) else getString(R.string.detail_no_withdrawal),
                    14f, if (applies) R.color.navydeep else R.color.text_primary, true,
                ))
                box.addView(Widgets.tv(
                    this@DetailActivity,
                    J.str(body, "explanationCs"),
                    13f, if (applies) R.color.navydeep else R.color.text_primary,
                ).apply { setPadding(0, dp(3), 0, 0) })
                box.visibility = View.VISIBLE
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    // ---------- mapa ----------

    private fun renderMap(data: JsonObject) {
        val note = findViewById<TextView>(R.id.listing_map_note)
        val lat = J.dbl(data, "lat", Double.NaN)
        val lon = J.dbl(data, "lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) {
            map.visibility = View.GONE
            val dp = { v: Int -> Widgets.dp(this, v) }
            note.setBackgroundResource(R.drawable.bg_box_gray_bg)
            note.setPadding(dp(12), dp(10), dp(12), dp(10))
            note.setText(R.string.listing_no_location)
            return
        }
        map.visibility = View.VISIBLE
        note.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        note.setPadding(0, Widgets.dp(this, 4), 0, 0)
        note.setText(R.string.listing_map_note)
        Maps.clearPoint(map)
        map.controller.setZoom(Maps.POINT_ZOOM)
        map.controller.setCenter(org.osmdroid.util.GeoPoint(lat, lon))
        Maps.showPoint(map, lat, lon, J.str(data, "title"), recenter = false)
    }

    // ---------- akce ----------

    private fun setupActions() {
        findViewById<View>(R.id.btn_buy).setOnClickListener {
            item?.let { ListingActions.buy(this, client, it) }
        }
        findViewById<View>(R.id.btn_contact).setOnClickListener {
            item?.let { ListingActions.contact(this, client, it, sendInterest = false) }
        }
        findViewById<View>(R.id.btn_fav).setOnClickListener { toggleFavorite() }
        findViewById<View>(R.id.btn_inactive_fav).setOnClickListener { toggleFavorite() }
        findViewById<View>(R.id.btn_offer).setOnClickListener {
            item?.let {
                ListingActions.makeOffer(this, client, it, findViewById<EditText>(R.id.offer).text.toString())
            }
        }
        findViewById<View>(R.id.btn_share).setOnClickListener { copyShareLink() }
        findViewById<View>(R.id.btn_whatsapp).setOnClickListener { shareWhatsApp() }
        findViewById<View>(R.id.btn_lens).setOnClickListener { shareActivePhotoToGoogleLens() }
        findViewById<View>(R.id.btn_edit).setOnClickListener {
            reloadOnResume = true
            EditActivity.open(this, listingId)
        }
        findViewById<View>(R.id.btn_duplicate).setOnClickListener {
            MainActivity.openSellCopy(this, listingId)
        }
        findViewById<View>(R.id.btn_delete).setOnClickListener { confirmDelete() }
        findViewById<View>(R.id.btn_send_review).setOnClickListener { sendReview() }
        findViewById<View>(R.id.btn_report).setOnClickListener { sendReport() }
        findViewById<View>(R.id.btn_deals_link).setOnClickListener { DealsActivity.open(this) }
    }

    private fun refreshFavorites() {
        Favorites.loadIds(this, client) { ids ->
            if (isFinishing || isDestroyed) return@loadIds
            isFav = ids.contains(listingId)
            paintFavorite()
        }
    }

    private fun paintFavorite() {
        val label = if (isFav) "★ " + getString(R.string.in_fav) else "☆ " + getString(R.string.add_fav)
        findViewById<MaterialButton>(R.id.btn_fav).text = label
        findViewById<MaterialButton>(R.id.btn_inactive_fav).text = label
    }

    private fun toggleFavorite() {
        Favorites.toggle(
            this, client, listingId, isFav,
            onDone = { now ->
                isFav = now
                paintFavorite()
            },
            onError = { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show() },
        )
    }

    private fun copyShareLink() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.detail_share_title), listingShareUrl()))
        val button = findViewById<MaterialButton>(R.id.btn_share)
        button.text = getString(R.string.detail_link_copied)
        button.postDelayed({
            if (!isFinishing && !isDestroyed) button.text = getString(R.string.detail_share_link)
        }, 2000)
    }

    private fun shareWhatsApp() {
        val data = item ?: return
        val text = "${J.str(data, "title")} — ${J.price(J.dec(data, "priceCzk"))} ${listingShareUrl()}"
        val url = "https://wa.me/?text=" + URLEncoder.encode(text, "UTF-8")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.detail_error_whatsapp), Toast.LENGTH_LONG).show()
        }
    }

    private fun listingShareUrl(): String {
        val base = client.baseUrl().trimEnd('/')
        val root = if (base.endsWith("/api")) base.removeSuffix("/api") else base
        return "$root/listings/$listingId"
    }

    private fun shareActivePhotoToGoogleLens() {
        if (galleryIds.isEmpty()) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://lens.google.com/upload")))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.detail_error_lens), Toast.LENGTH_LONG).show()
            }
            return
        }
        val idx = currentPhotoIndex.coerceIn(0, galleryIds.lastIndex)
        // Pro rozpoznání v Google Lens stačí medium (≤ 1280 px) — rychlejší než originál.
        val lensUrl = photoUrl(idx, ImageVariant.MEDIUM)
        Toast.makeText(this, getString(R.string.detail_lens_preparing), Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val outDir = File(cacheDir, "shared_images").apply { mkdirs() }
                val outFile = File(outDir, "lens_${listingId}_$idx.jpg")
                val reqBuilder = Request.Builder().url(lensUrl)
                val authToken = client.token()
                if (!authToken.isNullOrBlank()) {
                    reqBuilder.addHeader("Authorization", "Bearer $authToken")
                }
                OkHttpClient().newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Prázdné tělo")
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                }
                val contentUri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    launchLensWithUri(contentUri)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, getString(R.string.detail_error_lens_photo), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun launchLensWithUri(uri: Uri) {
        val lensPackages = listOf("com.google.ar.lens", "com.google.android.googlequicksearchbox")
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
        startActivity(Intent.createChooser(fallback, getString(R.string.detail_search_image)))
    }

    private fun confirmDelete() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.confirm_delete_listing))
            .setMessage(getString(R.string.delete_listing_warning))
            .setPositiveButton(R.string.delete_listing) { _, _ ->
                client.api().deleteListing(listingId).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_delete_failed)) {
                    override fun ok(body: JsonObject) {
                        MainActivity.openHome(this@DetailActivity)
                    }
                })
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ---------- recenze, odpovědi a námitky ----------

    private fun loadReviews(sellerId: Long) {
        client.api().reviews(sellerId, "seller", null, 20).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                val container = findViewById<LinearLayout>(R.id.reviews)
                if (!response.isSuccessful || body == null) {
                    container.removeAllViews()
                    container.addView(Widgets.tv(this@DetailActivity, getString(R.string.no_reviews), 14f, R.color.text_muted))
                    return
                }
                ReviewsRenderer(this@DetailActivity, client, container, getString(R.string.no_reviews)) {
                    loadReviews(sellerId)
                }.render(J.data(body))
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun checkReviewEligibility(sellerId: Long, isOwner: Boolean, isActive: Boolean) {
        val section = findViewById<View>(R.id.review_section)
        val noEligible = findViewById<View>(R.id.review_no_eligible)
        val dealsLink = findViewById<View>(R.id.btn_deals_link)
        val form = findViewById<View>(R.id.review_form)
        section.visibility = View.GONE
        if (isOwner || !client.isLoggedIn()) return
        val myId = client.userId() ?: return
        client.api().myTransactions("buyer").enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) return
                val eligible = J.data(body).filter { tx ->
                    J.lng(tx, "buyerId") == myId &&
                            J.lng(tx, "listingId") == listingId &&
                            J.str(tx, "status") == "completed" &&
                            !(if (tx.has("hasMyReview")) J.bool(tx, "hasMyReview") else J.bool(tx, "hasReview"))
                }
                if (!isActive && eligible.isEmpty()) {
                    section.visibility = View.GONE
                    return
                }
                section.visibility = View.VISIBLE
                eligibleTxIds = ArrayList(eligible.map { J.lng(it, "id") })
                if (eligible.isEmpty()) {
                    noEligible.visibility = View.VISIBLE
                    dealsLink.visibility = View.VISIBLE
                    form.visibility = View.GONE
                    return
                }
                noEligible.visibility = View.GONE
                dealsLink.visibility = View.GONE
                form.visibility = View.VISIBLE
                val labels = eligible.map { tx ->
                    val title = J.str(tx, "listingTitle").ifEmpty {
                        getString(R.string.listing_fallback, J.lng(tx, "listingId"))
                    }
                    "#${J.lng(tx, "id")} · $title · ${J.price(J.dec(tx, "priceCzk"))}"
                }
                findViewById<Spinner>(R.id.review_tx).adapter = Widgets.spinnerAdapter(this@DetailActivity, labels)
                findViewById<Spinner>(R.id.review_rating).adapter =
                    Widgets.spinnerAdapter(this@DetailActivity, listOf("5 ★", "4 ★", "3 ★", "2 ★", "1 ★"))
                findViewById<Spinner>(R.id.review_rating).setSelection(0)
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun sendReview() {
        val txPos = findViewById<Spinner>(R.id.review_tx).selectedItemPosition
        val txId = eligibleTxIds.getOrNull(txPos)
        if (txId == null) {
            Toast.makeText(this, getString(R.string.detail_pick_purchase), Toast.LENGTH_LONG).show()
            return
        }
        val text = findViewById<EditText>(R.id.review_text).text.toString().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, getString(R.string.review_text_required), Toast.LENGTH_LONG).show()
            return
        }
        val rating = 5 - findViewById<Spinner>(R.id.review_rating).selectedItemPosition.coerceIn(0, 4)
        val button = findViewById<MaterialButton>(R.id.btn_send_review)
        button.isEnabled = false
        client.api().review(txId, mapOf("rating" to rating, "text" to text)).enqueue(
            object : Ui<JsonObject>(this, getString(R.string.error_review_send)) {
                override fun settle() = run { button.isEnabled = true }

                override fun ok(body: JsonObject) {
                    item?.let {
                        val sellerId = J.lng(it, "sellerId")
                        SellerInfoCache.bust(sellerId)
                        findViewById<EditText>(R.id.review_text).setText("")
                        loadRating(sellerId)
                        loadReviews(sellerId)
                        checkReviewEligibility(
                            sellerId,
                            client.userId() == sellerId,
                            J.str(it, "status").ifEmpty { "active" } == "active",
                        )
                    }
                    Toast.makeText(this@DetailActivity, getString(R.string.review_sent), Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    private fun sendReport() {
        if (!client.isLoggedIn()) {
            AuthActivity.open(this)
            return
        }
        val input = findViewById<EditText>(R.id.report)
        val reason = input.text.toString().trim()
        if (reason.isEmpty()) {
            Toast.makeText(this, R.string.report_reason_required, Toast.LENGTH_LONG).show()
            return
        }
        val button = findViewById<MaterialButton>(R.id.btn_report)
        button.isEnabled = false
        client.api().report(
            mapOf("targetType" to "listing", "targetId" to listingId, "reason" to reason),
        ).enqueue(object : Ui<JsonObject>(this, getString(R.string.detail_error_report)) {
            override fun settle() = run { button.isEnabled = true }

            override fun ok(body: JsonObject) {
                input.setText("")
                Toast.makeText(this@DetailActivity, R.string.report_sent, Toast.LENGTH_SHORT).show()
            }
        })
    }

    companion object {
        private const val STATE_PHOTO_INDEX = "detail_photo_index"
        private const val LIGHTBOX_TAG = "gallery_lightbox"

        fun open(ctx: Context, id: Long) {
            ctx.startActivity(Intent(ctx, DetailActivity::class.java).putExtra("id", id))
        }
    }
}
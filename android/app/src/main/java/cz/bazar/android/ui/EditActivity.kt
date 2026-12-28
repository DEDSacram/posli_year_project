package cz.bazar.android.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Czk
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.ImageVariant
import cz.bazar.android.util.J
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Photos
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Úprava vlastního inzerátu — stejné pořadí polí a chování jako web
 * `EditListing.tsx`: existující fotky se mažou hned, nové se přidají do
 * fronty s náhledy a nahrají se až po uložení (s obnovou po chybě).
 */
class EditActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private var listingId = -1L
    private lateinit var location: LocationPicker
    private lateinit var saveLocationPrompt: SaveLocationPrompt
    private lateinit var photoStrip: PhotoStrip
    private lateinit var category: Spinner
    private lateinit var condition: Spinner
    private lateinit var existingBox: View
    private lateinit var existingPhotos: LinearLayout
    private lateinit var errorBox: TextView
    private lateinit var saveButton: MaterialButton
    private lateinit var progress: ProgressBar
    private lateinit var btnProfileLocation: TextView

    private val categoryValues = Catalog.CATEGORY_VALUES.toMutableList()
    private val categoryLabels by lazy { Catalog.sellCategoryLabels(this).toMutableList() }
    private val conditionValues = Catalog.CONDITION_VALUES.toMutableList()
    private val conditionLabels by lazy { Catalog.conditionLabels(this).toMutableList() }

    private val images = ArrayList<JsonObject>()
    private val uploadedUris = HashSet<Uri>()

    /**
     * Stav z předchozí instance (otočení telefonu). Rozepsané změny mají přednost
     * před daty ze serveru — jinak by je načtení inzerátu přepsalo.
     */
    private var restoredState: Bundle? = null
    private var loaded = false
    private var saving = false
    private var profilePostal: String? = null

    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (::location.isInitialized) location.onPermissionResult(result.values.any { it })
    }

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (::photoStrip.isInitialized && uris.isNotEmpty()) photoStrip.addUris(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Maps.init(this)
        setContentView(R.layout.activity_edit)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        listingId = intent.getLongExtra("id", -1)

        category = findViewById(R.id.category)
        condition = findViewById(R.id.condition)
        existingBox = findViewById(R.id.existing_box)
        existingPhotos = findViewById(R.id.existing_photos)
        errorBox = findViewById(R.id.error_box)
        saveButton = findViewById(R.id.save)
        progress = findViewById(R.id.edit_progress)
        btnProfileLocation = findViewById(R.id.btn_profile_location)

        location = LocationPicker(
            activity = this,
            root = findViewById(R.id.location_picker),
            client = { client },
            requestPermission = { askLocation.launch(LocationPicker.PERMISSIONS) },
            allowClear = false,
        ) { placeCity, zip ->
            if (placeCity.isNotEmpty()) field(R.id.city).setText(placeCity)
            saveLocationPrompt.onPlacePicked(placeCity, zip)
            updateProfileButton()
        }
        saveLocationPrompt = SaveLocationPrompt(
            activity = this,
            container = findViewById(R.id.save_location_prompt),
            client = { client },
            onSaved = { refreshProfileLocation() },
        )
        photoStrip = PhotoStrip(
            activity = this,
            root = findViewById(R.id.photo_strip),
            existingCount = { images.size },
            onPickClick = { pickPhotos.launch("image/*") },
        )

        saveButton.setOnClickListener { save() }
        saveButton.isEnabled = false
        btnProfileLocation.setOnClickListener { useProfileLocation() }

        restoredState = savedInstanceState
        savedInstanceState?.let { state ->
            BundleCompat.getParcelableArrayList(state, STATE_PHOTOS, Uri::class.java)?.let {
                photoStrip.restoreUris(it)
            }
            BundleCompat.getParcelableArrayList(state, STATE_UPLOADED, Uri::class.java)?.let {
                uploadedUris.addAll(it)
            }
            state.getString(STATE_ERROR)?.let { showError(it) }
        }

        refreshProfileLocation()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::photoStrip.isInitialized) return
        outState.putParcelableArrayList(STATE_PHOTOS, ArrayList(photoStrip.uris()))
        outState.putParcelableArrayList(STATE_UPLOADED, ArrayList(uploadedUris))
        if (loaded) {
            // Před načtením inzerátu jsou výběry i poloha jen výchozí — neukládat je.
            outState.putBoolean(STATE_LOADED, true)
            location.saveState(outState)
            outState.putString(STATE_CATEGORY, categoryValues.getOrNull(category.selectedItemPosition))
            outState.putString(STATE_CONDITION, conditionValues.getOrNull(condition.selectedItemPosition))
        }
        if (errorBox.visibility == View.VISIBLE) outState.putString(STATE_ERROR, errorBox.text.toString())
    }

    private fun field(id: Int): EditText = findViewById(id)

    private fun load() {
        client.api().listing(listingId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val item = response.body()
                    if (!response.isSuccessful || item == null) {
                        showError(J.errMsg(response, getString(R.string.error_listing_not_loaded)))
                        saveButton.isEnabled = false
                        return@runOnUiThread
                    }
                    val me = client.userId()
                    if (me == null || J.lng(item, "sellerId") != me) {
                        Toast.makeText(this@EditActivity, getString(R.string.edit_not_owner), Toast.LENGTH_LONG).show()
                        finish()
                        return@runOnUiThread
                    }
                    val state = restoredState?.takeIf { it.getBoolean(STATE_LOADED) }
                    restoredState = null
                    if (state == null) {
                        field(R.id.title).setText(J.str(item, "title"))
                        field(R.id.desc).setText(J.str(item, "description"))
                        field(R.id.price).setText(Czk.formatInput(J.dec(item, "priceCzk")))
                        field(R.id.city).setText(J.str(item, "city"))
                    }
                    // Texty po otočení obnoví Android sám; výběry a polohu vezmeme z uloženého stavu.
                    setupSpinners(J.str(item, "category"), J.str(item, "condition"))
                    state?.getString(STATE_CATEGORY)?.let { selectValue(category, categoryValues, it) }
                    state?.getString(STATE_CONDITION)?.let { selectValue(condition, conditionValues, it) }
                    if (state == null || !location.restoreState(state)) {
                        val lat = J.dbl(item, "lat", Double.NaN)
                        val lon = J.dbl(item, "lon", Double.NaN)
                        if (!lat.isNaN() && !lon.isNaN()) {
                            location.setPosition(lat, lon, J.str(item, "city"))
                        }
                    }
                    loaded = true
                    images.clear()
                    images.addAll(J.arr(item, "images"))
                    renderExisting()
                    updateProfileButton()
                    saveButton.isEnabled = true
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    private fun setupSpinners(currentCategory: String, currentCondition: String) {
        if (currentCategory.isNotEmpty() && currentCategory !in categoryValues) {
            categoryValues.add(currentCategory)
            categoryLabels.add(currentCategory)
        }
        if (currentCondition.isNotEmpty() && currentCondition !in conditionValues) {
            conditionValues.add(currentCondition)
            conditionLabels.add(currentCondition)
        }
        category.adapter = Widgets.spinnerAdapter(this, categoryLabels)
        condition.adapter = Widgets.spinnerAdapter(this, conditionLabels)
        category.setSelection(categoryValues.indexOf(currentCategory).coerceAtLeast(0))
        condition.setSelection(conditionValues.indexOf(currentCondition).coerceAtLeast(0))
    }

    private fun selectValue(spinner: Spinner, values: List<String>, value: String) {
        val idx = values.indexOf(value)
        if (idx >= 0) spinner.setSelection(idx)
    }

    // ---------- profilová poloha ----------

    private fun refreshProfileLocation() {
        client.api().location().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) return
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    saveLocationPrompt.setProfile(body)
                    profilePostal = if (J.bool(body, "hasProfile")) J.str(body, "postalCode").takeIf { it.isNotBlank() } else null
                    updateProfileButton()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun updateProfileButton() {
        val postal = profilePostal
        if (postal != null && !location.hasPosition) {
            btnProfileLocation.text = getString(R.string.edit_use_profile_location, postal)
            btnProfileLocation.visibility = View.VISIBLE
        } else {
            btnProfileLocation.visibility = View.GONE
        }
    }

    private fun useProfileLocation() {
        val postal = profilePostal ?: return
        val clean = postal.replace(Regex("\\s"), "")
        client.api().zip(clean).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_zip_not_found)) {
            override fun ok(body: JsonObject) {
                location.setPosition(J.dbl(body, "lat", 0.0), J.dbl(body, "lon", 0.0), J.str(body, "city"))
                updateProfileButton()
            }
        })
    }

    // ---------- existující fotky (mazání hned) ----------

    private fun renderExisting() {
        existingPhotos.removeAllViews()
        existingBox.visibility = if (images.isEmpty()) View.GONE else View.VISIBLE
        val dp = { v: Int -> Widgets.dp(this, v) }
        for (img in images) {
            val imgId = J.lng(img, "id")
            val box = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(82), dp(82)).apply {
                    marginEnd = dp(8)
                }
                background = ContextCompat.getDrawable(this@EditActivity, R.drawable.bg_thumb_normal)
                clipToOutline = true
            }
            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = getString(R.string.photo_description)
            }
            ImageLoader.load(iv, ImageLoader.url(client.baseUrl(), listingId, imgId, ImageVariant.THUMB), client)
            box.addView(iv)
            box.addView(TextView(this).apply {
                text = "✕"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@EditActivity, R.color.white))
                background = ContextCompat.getDrawable(this@EditActivity, R.drawable.bg_circle_dark)
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(3), dp(3), 0)
                }
                contentDescription = getString(R.string.photo_delete_long)
                setOnClickListener { confirmDeletePhoto(imgId) }
            })
            existingPhotos.addView(box)
        }
    }

    private fun confirmDeletePhoto(imgId: Long) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.photo_delete_confirm))
            .setPositiveButton(getString(R.string.photo_delete_long)) { _, _ -> deletePhoto(imgId) }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun deletePhoto(imgId: Long) {
        client.api().deleteImage(listingId, imgId).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_photo_delete)) {
            override fun ok(body: JsonObject) {
                images.removeAll { J.lng(it, "id") == imgId }
                renderExisting()
                showError("")
                Toast.makeText(this@EditActivity, R.string.photo_deleted, Toast.LENGTH_SHORT).show()
            }
        })
    }

    // ---------- uložení změn + nahrání nových fotek ----------

    private fun save() {
        if (saving) return
        val titleValue = field(R.id.title).text.toString().trim()
        val descValue = field(R.id.desc).text.toString().trim()
        val cityValue = field(R.id.city).text.toString().trim()
        val priceValue = field(R.id.price).text.toString().trim()
        val catValue = categoryValues.getOrElse(category.selectedItemPosition) { "" }
        val condValue = conditionValues.getOrElse(condition.selectedItemPosition) { "" }
        val error = listOfNotNull(
            Validate.title(titleValue),
            Validate.description(descValue),
            Validate.price(priceValue),
            Validate.requiredChoice(R.string.category_label, catValue),
            Validate.requiredChoice(R.string.condition_label, condValue),
            Validate.city(cityValue),
        ).firstOrNull()
        if (error != null) {
            showError(getString(R.string.form_check_fields, error.text(this)))
            return
        }
        showError("")
        val body = linkedMapOf<String, Any>(
            "title" to titleValue,
            "description" to descValue,
            "priceCzk" to (Czk.parse(priceValue) ?: return),
            "category" to catValue,
            "condition" to condValue,
            "city" to cityValue,
        )
        val lat = location.lat
        val lon = location.lon
        if (lat != null && lon != null) {
            body["lat"] = lat
            body["lon"] = lon
        }
        setSaving(true)
        client.api().updateListing(listingId, body).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (response.isSuccessful) {
                        uploadNext()
                    } else {
                        setSaving(false)
                        showError(parseError(response, getString(R.string.error_save_failed)))
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setSaving(false)
                    showError(getString(R.string.error_network, t.message))
                }
            }
        })
    }

    private fun uploadNext() {
        val next = photoStrip.uris().firstOrNull { !uploadedUris.contains(it) }
        if (next == null) {
            setSaving(false)
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val resolver = contentResolver
        Thread {
            val read = Photos.readPart(resolver, next)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (read) {
                    is Photos.Read.Error -> {
                        setSaving(false)
                        val msg = getString(read.messageRes) + (read.detail?.let { ": $it" } ?: "")
                        showError(msg)
                    }
                    is Photos.Read.Ok -> client.api().addImage(listingId, read.part).enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (response.isSuccessful && response.body() != null) {
                                    uploadedUris.add(next)
                                    uploadNext()
                                } else {
                                    setSaving(false)
                                    showError(parseError(response, getString(R.string.error_photo_upload)))
                                }
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                setSaving(false)
                                showError(getString(R.string.error_network, t.message))
                            }
                        }
                    })
                }
            }
        }.start()
    }

    private fun setSaving(value: Boolean) {
        saving = value
        progress.visibility = if (value) View.VISIBLE else View.GONE
        saveButton.isEnabled = !value
        saveButton.text = if (value) getString(R.string.saving) else getString(R.string.save_changes)
    }

    private fun parseError(response: Response<*>, fallback: String): String {
        val tail = "$fallback (${response.code()})"
        return try {
            val raw = response.errorBody()?.string() ?: return tail
            val json = JsonParser.parseString(raw)
            if (!json.isJsonObject) return tail
            json.asJsonObject.get("messageCs")?.takeIf { !it.isJsonNull }?.asString ?: tail
        } catch (_: Exception) {
            tail
        }
    }

    private fun showError(message: String) {
        if (message.isBlank()) {
            errorBox.visibility = View.GONE
        } else {
            errorBox.text = message
            errorBox.visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        location.onResume()
    }

    override fun onPause() {
        location.onPause()
        super.onPause()
    }

    companion object {
        private const val STATE_PHOTOS = "edit_photos"
        private const val STATE_UPLOADED = "edit_uploaded"
        private const val STATE_LOADED = "edit_loaded"
        private const val STATE_CATEGORY = "edit_category"
        private const val STATE_CONDITION = "edit_condition"
        private const val STATE_ERROR = "edit_error"

        fun open(ctx: Context, id: Long) {
            ctx.startActivity(Intent(ctx, EditActivity::class.java).putExtra("id", id))
        }
    }
}
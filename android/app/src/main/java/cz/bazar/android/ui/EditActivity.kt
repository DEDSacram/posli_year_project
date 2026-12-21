package cz.bazar.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.J
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Photos
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate

/**
 * Úprava vlastního inzerátu: texty, cena, kategorie, stav, město, poloha i fotky.
 * Snížení ceny rozešle upozornění jeho sledujícím.
 *
 * Fotky mají na serveru vlastní endpointy, proto se jejich přidání a smazání uloží
 * hned (stejně jako na webu); ostatní pole se uloží tlačítkem Uložit.
 */
class EditActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private var listingId = -1L
    private lateinit var location: LocationPicker
    private lateinit var category: Spinner
    private lateinit var condition: Spinner
    private lateinit var gallery: LinearLayout
    private lateinit var photosInfo: TextView
    private lateinit var addPhotoButton: Button
    private lateinit var photoProgress: ProgressBar
    private lateinit var saveButton: Button

    /** Hodnoty pro API ve stejném pořadí jako položky ve spinnerech. */
    private val categoryValues = ArrayList(SellFragment.SELL_CATS)
    private val categoryLabels = ArrayList(SellFragment.SELL_CAT_LABELS)
    private val conditionValues = ArrayList(SellFragment.CONDITIONS.toList())

    /** ID fotek inzerátu v pořadí, jak je vrací server. */
    private val imageIds = ArrayList<Long>()
    private var photoBusy = false

    private val askLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            location.onPermissionResult(result.values.any { it })
        }

    private val pickPhoto =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) uploadPhoto(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Maps.init(this)
        setContentView(R.layout.activity_edit)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener {
            finish()
        }
        listingId = intent.getLongExtra("id", -1)
        setTitle(R.string.edit_listing)

        category = findViewById(R.id.category)
        condition = findViewById(R.id.condition)
        gallery = findViewById(R.id.edit_gallery)
        photosInfo = findViewById(R.id.photos_info)
        addPhotoButton = findViewById(R.id.add_photo)
        photoProgress = findViewById(R.id.photo_progress)
        saveButton = findViewById(R.id.save)

        // Server při úpravě polohu jen mění (lat/lon null = beze změny), odebrat ji neumí.
        location = LocationPicker(
            activity = this,
            root = findViewById(R.id.location_picker),
            client = { client },
            requestPermission = { askLocation.launch(LocationPicker.PERMISSIONS) },
            allowClear = false,
        ) { placeCity, _ ->
            if (placeCity.isNotEmpty()) field(R.id.city).setText(placeCity)
        }

        addPhotoButton.setOnClickListener {
            if (imageIds.size >= Photos.MAX_PHOTOS) {
                Toast.makeText(this, getString(R.string.photos_limit, Photos.MAX_PHOTOS), Toast.LENGTH_LONG).show()
            } else {
                pickPhoto.launch(Photos.pickIntent(getString(R.string.pick_photo)))
            }
        }
        saveButton.setOnClickListener { save() }
        saveButton.isEnabled = false // až po načtení inzerátu

        load()
    }

    private fun load() {
        client.api().listing(listingId).enqueue(
            object : Ui<JsonObject>(this, "Inzerát nenačten") {
                override fun ok(item: JsonObject) {
                    field(R.id.title).setText(J.str(item, "title"))
                    field(R.id.desc).setText(J.str(item, "description"))
                    field(R.id.price).setText(J.lng(item, "priceCzk").toString())
                    field(R.id.city).setText(J.str(item, "city"))
                    setupSpinners(J.str(item, "category"), J.str(item, "condition"))
                    val lat = J.dbl(item, "lat", Double.NaN)
                    val lon = J.dbl(item, "lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        location.setPosition(lat, lon, J.str(item, "city"))
                    }
                    imageIds.clear()
                    J.arr(item, "images").forEach { imageIds.add(J.lng(it, "id")) }
                    renderPhotos()
                    saveButton.isEnabled = true
                }
            },
        )
    }

    /**
     * Předvyplní kategorii a stav. Hodnotu, kterou seznam nezná (např. starší kategorie),
     * přidáme na konec — jinak by uložení inzerátu kategorii potichu změnilo.
     */
    private fun setupSpinners(currentCategory: String, currentCondition: String) {
        if (currentCategory.isNotEmpty() && currentCategory !in categoryValues) {
            categoryValues.add(currentCategory)
            categoryLabels.add(currentCategory)
        }
        if (currentCondition.isNotEmpty() && currentCondition !in conditionValues) {
            conditionValues.add(currentCondition)
        }
        category.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, categoryLabels)
        condition.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, conditionValues)
        category.setSelection(categoryValues.indexOf(currentCategory).coerceAtLeast(0))
        condition.setSelection(conditionValues.indexOf(currentCondition).coerceAtLeast(0))
    }

    // ---------- fotky ----------

    private fun renderPhotos() {
        gallery.removeAllViews()
        photosInfo.text = getString(R.string.photos_edit_info, imageIds.size, Photos.MAX_PHOTOS)
        if (imageIds.isEmpty()) {
            gallery.addView(TextView(this).apply { setText(R.string.no_photos) })
        }
        for (imgId in imageIds) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 12, 0)
            }
            val image = ImageView(this).apply {
                contentDescription = getString(R.string.photo_description)
                layoutParams = LinearLayout.LayoutParams(PHOTO_W, PHOTO_H)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            ImageLoader.load(image, ImageLoader.url(client.baseUrl(), listingId, imgId), client)
            val delete = Button(this).apply {
                setText(R.string.photo_delete)
                isEnabled = !photoBusy
                setOnClickListener { confirmDeletePhoto(imgId) }
            }
            box.addView(image)
            box.addView(delete, LinearLayout.LayoutParams(PHOTO_W, LinearLayout.LayoutParams.WRAP_CONTENT))
            gallery.addView(box)
        }
        addPhotoButton.isEnabled = !photoBusy
        photoProgress.visibility = if (photoBusy) View.VISIBLE else View.GONE
    }

    private fun setPhotoBusy(busy: Boolean) {
        photoBusy = busy
        renderPhotos()
    }

    private fun confirmDeletePhoto(imgId: Long) {
        AlertDialog.Builder(this)
            .setMessage(R.string.confirm_delete_photo)
            .setPositiveButton(R.string.photo_delete) { _, _ -> deletePhoto(imgId) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deletePhoto(imgId: Long) {
        setPhotoBusy(true)
        client.api().deleteImage(listingId, imgId).enqueue(
            object : Ui<JsonObject>(this, "Fotku se nepodařilo smazat") {
                override fun settle() = setPhotoBusy(false)

                override fun ok(body: JsonObject) {
                    imageIds.remove(imgId)
                    renderPhotos()
                    Toast.makeText(this@EditActivity, R.string.photo_deleted, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    private fun uploadPhoto(uri: Uri) {
        setPhotoBusy(true)
        val resolver = contentResolver
        Thread {
            val read = Photos.readPart(resolver, uri)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (read) {
                    is Photos.Read.Error -> {
                        setPhotoBusy(false)
                        val message = getString(read.messageRes) + (read.detail?.let { ": $it" } ?: "")
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                    is Photos.Read.Ok -> client.api().addImage(listingId, read.part).enqueue(
                        object : Ui<JsonObject>(this, "Fotka se nenahrála") {
                            override fun settle() = setPhotoBusy(false)

                            override fun ok(body: JsonObject) {
                                imageIds.add(J.lng(body, "id"))
                                renderPhotos()
                                Toast.makeText(this@EditActivity, R.string.photo_added, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
        }.start()
    }

    // ---------- uložení ----------

    private fun save() {
        val title = field(R.id.title).text.toString().trim()
        val description = field(R.id.desc).text.toString().trim()
        val city = field(R.id.city).text.toString().trim()
        val price = field(R.id.price).text.toString().trim()

        val error = listOf(
            Validate.title(title),
            Validate.description(description),
            Validate.price(price),
            Validate.city(city),
        ).firstOrNull { it.isNotEmpty() }
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            return
        }

        val body = linkedMapOf<String, Any>(
            "title" to title,
            "description" to description,
            "priceCzk" to price.toInt(),
            "city" to city,
        )
        categoryValues.getOrNull(category.selectedItemPosition)?.let { body["category"] = it }
        conditionValues.getOrNull(condition.selectedItemPosition)?.let { body["condition"] = it }
        val lat = location.lat
        val lon = location.lon
        if (lat != null && lon != null) {
            body["lat"] = lat
            body["lon"] = lon
        }

        saveButton.isEnabled = false
        client.api().updateListing(listingId, body).enqueue(
            object : Ui<JsonObject>(this, "Uložení selhalo") {
                override fun settle() {
                    saveButton.isEnabled = true
                }

                override fun ok(body: JsonObject) {
                    Toast.makeText(this@EditActivity, R.string.saved, Toast.LENGTH_SHORT).show()
                    finish()
                }
            },
        )
    }

    override fun onResume() {
        super.onResume()
        location.onResume()
    }

    override fun onPause() {
        location.onPause()
        super.onPause()
    }

    private fun field(id: Int): EditText = findViewById(id)

    companion object {
        private const val PHOTO_W = 300
        private const val PHOTO_H = 225

        fun open(ctx: Context, id: Long) {
            ctx.startActivity(Intent(ctx, EditActivity::class.java).putExtra("id", id))
        }
    }
}
package cz.bazar.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.ListingDraftStore
import cz.bazar.android.util.ListingHints
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Photos
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate

/** Prodej: formulář, koncepty, duplikace (?copy=), čárový kód, odhad kategorie/ceny a náhled. */
class SellFragment : Fragment() {

    private lateinit var client: BazarClient
    private lateinit var title: EditText
    private lateinit var description: EditText
    private lateinit var price: EditText
    private lateinit var city: EditText
    private lateinit var categorySpinner: Spinner
    private lateinit var conditionSpinner: Spinner
    private lateinit var location: LocationPicker
    private lateinit var photosInfo: TextView
    private lateinit var progress: ProgressBar
    private lateinit var publishButton: Button

    private var barcodeField: EditText? = null
    private var suggestBox: View? = null
    private var suggestText: TextView? = null
    private var applyCategoryButton: Button? = null
    private var applyPriceButton: Button? = null
    private var draftBanner: View? = null

    private val photos = ArrayList<Uri>()
    private var copiedFromListingId: Long? = null
    private var suggestedCategory: String? = null
    private var suggestedPriceCzk: Long? = null

    private val suggestHandler = Handler(Looper.getMainLooper())
    private val suggestRunnable = Runnable { requestSuggestion() }

    private lateinit var pickPhoto: ActivityResultLauncher<Intent>
    private lateinit var askLocation: ActivityResultLauncher<Array<String>>
    private lateinit var scanBarcode: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        copiedFromListingId = arguments?.getLong(ARG_COPY_ID, -1L)?.takeIf { it > 0L }
            ?: activity?.intent?.getLongExtra(EXTRA_COPY_ID, -1L)?.takeIf { it > 0L }

        pickPhoto = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                if (photos.size >= Photos.MAX_PHOTOS) {
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.photos_limit, Photos.MAX_PHOTOS),
                        Toast.LENGTH_LONG,
                    ).show()
                    return@registerForActivityResult
                }
                photos.add(uri)
                updatePhotosInfo()
                offerTitleFromFileName(uri)
                scheduleSuggestion()
                saveDraftNow()
            }
        }

        askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (::location.isInitialized) location.onPermissionResult(result.values.any { it })
        }

        scanBarcode = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val code = result.data?.getStringExtra(BarcodeScanActivity.EXTRA_BARCODE).orEmpty().trim()
                if (code.isNotEmpty()) {
                    barcodeField?.setText(code)
                    requestSuggestion(overrideBarcode = code)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        Maps.init(requireContext())
        val view = inflater.inflate(R.layout.fragment_sell, container, false)
        client = BazarClient.get(requireContext())

        title = view.findViewById(R.id.title)
        description = view.findViewById(R.id.desc)
        price = view.findViewById(R.id.price)
        city = view.findViewById(R.id.city)
        categorySpinner = view.findViewById(R.id.category)
        conditionSpinner = view.findViewById(R.id.condition)
        photosInfo = view.findViewById(R.id.photos_info)
        progress = view.findViewById(R.id.progress)
        publishButton = view.findViewById(R.id.publish)

        barcodeField = view.findViewById(R.id.et_barcode)
        suggestBox = view.findViewById(R.id.suggest_box)
        suggestText = view.findViewById(R.id.suggest_text)
        applyCategoryButton = view.findViewById(R.id.btn_apply_category)
        applyPriceButton = view.findViewById(R.id.btn_apply_price)
        draftBanner = view.findViewById(R.id.draft_banner)

        location = LocationPicker(
            activity = requireActivity(),
            root = view.findViewById(R.id.location_picker),
            client = { client },
            requestPermission = { askLocation.launch(LocationPicker.PERMISSIONS) },
        ) { placeCity, _ ->
            if (placeCity.isNotEmpty()) city.setText(placeCity)
            saveDraftNow()
        }

        categorySpinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, SELL_CAT_LABELS,
        )
        conditionSpinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, CONDITIONS,
        )

        view.findViewById<Button>(R.id.add_photo).setOnClickListener {
            pickPhoto.launch(Photos.pickIntent(getString(R.string.pick_photo)))
        }
        view.findViewById<View>(R.id.btn_scan_barcode)?.setOnClickListener {
            scanBarcode.launch(Intent(requireContext(), BarcodeScanActivity::class.java))
        }
        view.findViewById<View>(R.id.btn_preview)?.setOnClickListener {
            showPreviewDialog()
        }
        applyCategoryButton?.setOnClickListener { applySuggestedCategory() }
        applyPriceButton?.setOnClickListener { applySuggestedPrice() }

        view.findViewById<View>(R.id.btn_resume_draft)?.setOnClickListener {
            ListingDraftStore.load(requireContext())?.let { applyDraft(it) }
            draftBanner?.visibility = View.GONE
        }
        view.findViewById<View>(R.id.btn_discard_draft)?.setOnClickListener {
            ListingDraftStore.clear(requireContext())
            draftBanner?.visibility = View.GONE
        }

        publishButton.setOnClickListener { publish() }

        setupFormWatchers()
        updatePhotosInfo()

        val copyId = copiedFromListingId
        if (copyId != null) {
            loadCopySource(copyId)
        } else {
            prefillLocation()
            if (ListingDraftStore.load(requireContext()) != null) {
                draftBanner?.visibility = View.VISIBLE
            }
        }

        return view
    }

    override fun onResume() {
        super.onResume()
        location.onResume()
    }

    override fun onPause() {
        suggestHandler.removeCallbacks(suggestRunnable)
        location.onPause()
        saveDraftNow()
        super.onPause()
    }

    private fun setupFormWatchers() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                scheduleSuggestion()
            }
        }
        title.addTextChangedListener(watcher)
        description.addTextChangedListener(watcher)
        barcodeField?.addTextChangedListener(watcher)
    }

    /** Nápověda názvu z vybraného souboru — pokud je název prázdný, rovnou nabídneme/vyplníme. */
    private fun offerTitleFromFileName(uri: Uri) {
        val hint = ListingHints.suggestTitleFromUri(requireContext().contentResolver, uri)
        if (hint.isEmpty()) return
        if (title.text.isNullOrBlank()) {
            title.setText(hint)
            Toast.makeText(requireContext(), "Předvyplněn název ze souboru: $hint", Toast.LENGTH_SHORT).show()
        } else if (title.text.toString().trim() != hint) {
            AlertDialog.Builder(requireContext())
                .setTitle("Návrh z názvu souboru")
                .setMessage("Použít název „$hint“?")
                .setPositiveButton("Použít") { _, _ ->
                    title.setText(hint)
                    saveDraftNow()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Duplikace existujícího inzerátu (?copy=ID): načte data, ale vytváří nový inzerát bez starého ID. */
    private fun loadCopySource(sourceId: Long) {
        setBusy(true)
        client.api().listing(sourceId).enqueue(
            object : Ui<JsonObject>(requireActivity(), "Inzerát pro zkopírování se nenačtl") {
                override fun settle() = setBusy(false)

                override fun ok(item: JsonObject) {
                    if (!isAdded) return
                    val baseTitle = J.str(item, "title")
                    title.setText(if (baseTitle.isNotEmpty()) "$baseTitle (kopie)" else "")
                    description.setText(J.str(item, "description"))
                    val rawPrice = J.lng(item, "priceCzk")
                    if (rawPrice > 0) price.setText(rawPrice.toString())
                    city.setText(J.str(item, "city"))

                    val catIdx = SELL_CATS.indexOf(J.str(item, "category"))
                    if (catIdx >= 0) categorySpinner.setSelection(catIdx)

                    val condIdx = CONDITIONS.indexOf(J.str(item, "condition"))
                    if (condIdx >= 0) conditionSpinner.setSelection(condIdx)

                    val lat = J.dbl(item, "lat", Double.NaN)
                    val lon = J.dbl(item, "lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        location.setPosition(lat, lon, J.str(item, "city"))
                    } else {
                        prefillLocation()
                    }
                    saveDraftNow()
                }
            },
        )
    }

    private fun applyDraft(draft: ListingDraftStore.Draft) {
        copiedFromListingId = draft.copiedFromListingId
        if (draft.title.isNotEmpty()) title.setText(draft.title)
        if (draft.description.isNotEmpty()) description.setText(draft.description)
        if (draft.price.isNotEmpty()) price.setText(draft.price)
        if (draft.city.isNotEmpty()) city.setText(draft.city)
        if (draft.zip.isNotEmpty()) location.setZipIfEmpty(draft.zip)

        val catIdx = SELL_CATS.indexOf(draft.category)
        if (catIdx >= 0) categorySpinner.setSelection(catIdx)

        val condIdx = CONDITIONS.indexOf(draft.condition)
        if (condIdx >= 0) conditionSpinner.setSelection(condIdx)

        if (draft.lat != null && draft.lon != null) {
            location.setPosition(draft.lat, draft.lon, draft.city.ifEmpty { null })
        }

        photos.clear()
        draft.photoUris.take(Photos.MAX_PHOTOS).forEach { uriStr ->
            try {
                photos.add(Uri.parse(uriStr))
            } catch (_: Exception) {
                // neplatné URI přeskočíme
            }
        }
        updatePhotosInfo()
    }

    private fun saveDraftNow() {
        if (!isAdded || !::title.isInitialized) return
        val draft = ListingDraftStore.Draft(
            title = title.text.toString(),
            description = description.text.toString(),
            price = price.text.toString(),
            category = SELL_CATS.getOrElse(categorySpinner.selectedItemPosition) { "" },
            condition = CONDITIONS.getOrElse(conditionSpinner.selectedItemPosition) { "" },
            city = city.text.toString(),
            zip = location.zipText(),
            lat = location.lat,
            lon = location.lon,
            photoUris = photos.map { it.toString() },
            copiedFromListingId = copiedFromListingId,
        )
        ListingDraftStore.save(requireContext(), draft)
    }

    // ---------- odhad kategorie a ceny (GET /listings/suggest) ----------

    private fun scheduleSuggestion() {
        suggestHandler.removeCallbacks(suggestRunnable)
        suggestHandler.postDelayed(suggestRunnable, 500L)
    }

    private fun requestSuggestion(overrideBarcode: String? = null) {
        if (!isAdded) return
        val q = title.text.toString().trim().takeIf { it.length >= 2 }
        val desc = description.text.toString().trim().takeIf { it.length >= 5 }
        val code = (overrideBarcode ?: barcodeField?.text?.toString().orEmpty()).trim().ifEmpty { null }
        val cat = SELL_CATS.getOrElse(categorySpinner.selectedItemPosition) { "" }.ifEmpty { null }
        val cond = CONDITIONS.getOrElse(conditionSpinner.selectedItemPosition) { "" }.ifEmpty { null }

        if (q == null && desc == null && code == null) {
            suggestBox?.visibility = View.GONE
            return
        }

        client.api().suggest(title = q, category = cat, description = desc, barcode = code,)
            .enqueue(
                object : retrofit2.Callback<JsonObject> {
                    override fun onResponse(
                        call: retrofit2.Call<JsonObject>,
                        response: retrofit2.Response<JsonObject>,
                    ) {
                        if (!isAdded || !response.isSuccessful) return
                        val raw = response.body() ?: return
                        val payload = if (raw.has("data") && raw.get("data").isJsonObject) {
                            raw.getAsJsonObject("data")
                        } else {
                            raw
                        }
                        renderSuggestion(payload)
                    }

                    override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
                },
            )
    }

    private fun renderSuggestion(o: JsonObject) {
        val cat = J.str(o, "category").ifEmpty { J.str(o, "suggestedCategory") }
        val estPrice = J.lng(o, "suggestedPriceCzk").takeIf { it > 0 }
            ?: J.lng(o, "priceCzk").takeIf { it > 0 }
        val minP = J.lng(o, "minPriceCzk")
        val maxP = J.lng(o, "maxPriceCzk")

        suggestedCategory = cat.takeIf { it.isNotEmpty() }
        suggestedPriceCzk = estPrice ?: if (minP > 0 && maxP > 0) (minP + maxP) / 2 else null

        val catLabel = suggestedCategory?.let { code ->
            val idx = SELL_CATS.indexOf(code)
            if (idx >= 0) SELL_CAT_LABELS[idx] else code
        }
        val priceSummary = when {
            estPrice != null && minP > 0 && maxP > 0 ->
                "Odhad ceny: ${J.price(estPrice)} (rozpětí ${J.price(minP)} – ${J.price(maxP)})"
            estPrice != null -> "Odhad ceny: ${J.price(estPrice)}"
            minP > 0 && maxP > 0 -> "Cenové rozpětí: ${J.price(minP)} – ${J.price(maxP)}"
            else -> null
        }

        val lines = listOfNotNull(
            catLabel?.let { "Navrhovaná kategorie: $it" },
            priceSummary,
        )
        if (lines.isEmpty()) {
            suggestBox?.visibility = View.GONE
            return
        }
        suggestText?.text = lines.joinToString(" · ")
        applyCategoryButton?.visibility = if (suggestedCategory != null) View.VISIBLE else View.GONE
        applyPriceButton?.visibility = if (suggestedPriceCzk != null) View.VISIBLE else View.GONE
        suggestBox?.visibility = View.VISIBLE
    }

    private fun applySuggestedCategory() {
        val cat = suggestedCategory ?: return
        val idx = SELL_CAT_S_INDEX(cat)
        if (idx >= 0) {
            categorySpinner.setSelection(idx)
            saveDraftNow()
        }
    }

    private fun SELL_CAT_S_INDEX(code: String): Int = SELL_CAT_S.indexOf(code)

    private fun applySuggestedPrice() {
        val p = suggestedPriceCzk ?: return
        price.setText(p.toString())
        saveDraftNow()
    }

    // ---------- náhled před publikací ----------

    private fun showPreviewDialog() {
        val titleVal = title.text.toString().trim().ifEmpty { "(Bez názvu)" }
        val priceVal = price.text.toString().trim().toLongOrNull()?.let { J.price(it) } ?: "Cena neuvedena"
        val catLabel = SELL_CAT_LABELS.getOrElse(categorySpinner.selectedItemPosition) { "" }
        val condLabel = CONDITIONS.getOrElse(conditionSpinner.selectedItemPosition) { "" }
        val cityVal = city.text.toString().trim().ifEmpty { "Město neuvedeno" }
        val descVal = description.text.toString().trim().ifEmpty { "(Bez popisu)" }

        val message = buildString {
            appendLine(priceVal)
            appendLine("$condLabel · $catLabel · $cityVal")
            appendLine("Počet fotek: ${photos.size} / ${Photos.MAX_PHOTOS}")
            if (location.lat != null && location.lon != null) {
                appendLine("Poloha na mapě: ${location.lat}, ${location.lon}")
            }
            appendLine()
            append(descVal)
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Náhled: $titleVal")
            .setMessage(message)
            .setPositiveButton("Publikovat") { _, _ -> publish() }
            .setNegativeButton("Zpět k úpravám", null)
            .show()
    }

    // ---------- existující logika uložení + smazání konceptu po úspěchu ----------

    private fun prefillLocation() {
        if (!client.isLoggedIn()) return
        client.api().location().enqueue(
            object : Ui<JsonObject>(requireActivity(), "") {
                override fun ok(body: JsonObject) {
                    if (!J.bool(body, "hasProfile")) return
                    if (city.text.isNullOrEmpty()) city.setText(J.str(body, "city"))
                    location.setZipIfEmpty(J.str(body, "postalCode"))
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
            },
        )
    }

    private fun updatePhotosInfo() {
        photosInfo.text = getString(R.string.photos_count, photos.size, Photos.MAX_PHOTOS)
    }

    private fun publish() {
        if (!client.isLoggedIn()) {
            Toast.makeText(requireContext(), R.string.login_required, Toast.LENGTH_LONG).show()
            startActivity(Intent(requireContext(), AuthActivity::class.java))
            return
        }

        val titleValue = title.text.toString().trim()
        val descValue = description.text.toString().trim()
        val priceValue = price.text.toString().trim()
        val cityValue = city.text.toString().trim()
        val error = listOf(
            Validate.title(titleValue),
            Validate.description(descValue),
            Validate.price(priceValue),
            Validate.city(cityValue),
        ).firstOrNull { it.isNotEmpty() }
        if (error != null) {
            Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
            return
        }

        val body = LinkedHashMap<String, Any>()
        body["title"] = titleValue
        body["description"] = descValue
        body["priceCzk"] = priceValue.toInt()
        body["category"] = SELL_CAT_S[categorySpinner.selectedItemPosition]
        body["condition"] = CONDITIONS[conditionSpinner.selectedItemPosition]
        body["city"] = cityValue
        barcodeField?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { body["barcode"] = it }

        setBusy(true)
        val lat = location.lat
        val lon = location.lon
        val z = location.zipText()
        if (lat != null && lon != null) {
            body["lat"] = lat
            body["lon"] = lon
            client.api().createListing(body).enqueue(publishCallback())
        } else if (z.isEmpty()) {
            client.api().createListing(body).enqueue(publishCallback())
        } else {
            client.api().zip(z).enqueue(
                object : Ui<JsonObject>(requireActivity(), "PSČ nenalezeno") {
                    override fun ok(place: JsonObject) {
                        body["lat"] = J.dbl(place, "lat", 0.0)
                        body["lon"] = J.dbl(place, "lon", 0.0)
                        client.api().createListing(body).enqueue(publishCallback())
                    }

                    override fun httpError(response: retrofit2.Response<JsonObject>) = setBusy(false)
                    override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = setBusy(false)
                },
            )
        }
    }

    private fun setBusy(busy: Boolean) {
        if (!isAdded) return
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        publishButton.isEnabled = !busy
    }

    private fun publishCallback(): Ui<JsonObject> =
        object : Ui<JsonObject>(requireActivity(), "Publikace selhala") {
            override fun ok(created: JsonObject) {
                uploadPhotos(J.lng(created, "id"), 0)
            }

            override fun httpError(response: retrofit2.Response<JsonObject>) = setBusy(false)
            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = setBusy(false)
        }

    private fun uploadPhotos(listingId: Long, index: Int) {
        if (!isAdded) return
        if (index >= photos.size) {
            setBusy(false)
            copiedFromListingId = null
            ListingDraftStore.clear(requireContext())
            draftBanner?.visibility = View.GONE
            Toast.makeText(requireContext(), R.string.published, Toast.LENGTH_SHORT).show()
            DetailActivity.open(requireContext(), listingId)
            title.setText("")
            description.setText("")
            price.setText("")
            barcodeField?.setText("")
            suggestBox?.visibility = View.GONE
            photos.clear()
            updatePhotosInfo()
            return
        }
        val uri = photos[index]
        val resolver = requireContext().contentResolver
        Thread {
            val read = Photos.readPart(resolver, uri)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                when (read) {
                    is Photos.Read.Error -> onPhotoReadError(read)
                    is Photos.Read.Ok -> client.api().addImage(listingId, read.part).enqueue(
                        object : Ui<JsonObject>(requireActivity(), "Fotka se nenahrála") {
                            override fun ok(body: JsonObject) = uploadPhotos(listingId, index + 1)
                            override fun httpError(response: retrofit2.Response<JsonObject>) = setBusy(false)
                            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = setBusy(false)
                        },
                    )
                }
            }
        }.start()
    }

    private fun onPhotoReadError(error: Photos.Read.Error) {
        setBusy(false)
        val message = getString(error.messageRes) + (error.detail?.let { ": $it" } ?: "")
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val ARG_COPY_ID = "copy_from_listing_id"
        const val EXTRA_COPY_ID = "copy_from_listing_id"

        val CONDITIONS = arrayOf("Nové", "Výborný", "Velmi dobrý", "Dobrý")
        val SELL_CAT_S = SearchFragment.CATS.drop(1)
        val SELL_CATS = SELL_CAT_S
        val SELL_CAT_LABELS = SearchFragment.CAT_LABELS.drop(1)

        fun newCopyInstance(listingId: Long): SellFragment =
            SellFragment().apply {
                arguments = Bundle().apply { putLong(ARG_COPY_ID, listingId) }
            }
    }
}
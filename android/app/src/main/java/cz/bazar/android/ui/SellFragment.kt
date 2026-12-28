package cz.bazar.android.ui

import android.app.Activity
import android.content.ActivityNotFoundException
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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AspectImageView
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Czk
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.J
import cz.bazar.android.util.ListingDraftStore
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Photos
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate
import org.osmdroid.views.MapView
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Prodat: formulář s konceptem, volitelnou polohou, fotkami a náhledem před
 * publikací; rychlé doplnění je jen sbalitelná připomínka Google Lens (jako web).
 */
class SellFragment : Fragment() {

    private lateinit var client: BazarClient
    private lateinit var scroll: ScrollView
    private lateinit var formContainer: View
    private lateinit var previewContainer: View
    private lateinit var title: EditText
    private lateinit var description: EditText
    private lateinit var price: EditText
    private lateinit var city: EditText
    private lateinit var categorySpinner: Spinner
    private lateinit var conditionSpinner: Spinner
    private lateinit var location: LocationPicker
    private lateinit var photoStrip: PhotoStrip
    private lateinit var saveLocationPrompt: SaveLocationPrompt
    private lateinit var errorBox: TextView
    private lateinit var linkAccount: TextView
    private lateinit var draftBanner: View
    private lateinit var profileNote: TextView
    private lateinit var smartPanel: View
    private lateinit var smartArrow: TextView
    private lateinit var previewMap: MapView
    private lateinit var previewMapNote: TextView
    private lateinit var previewMainImage: AspectImageView
    private lateinit var previewNoImage: TextView
    private lateinit var previewThumbsScroll: View
    private lateinit var previewThumbs: LinearLayout
    private lateinit var btnPublish: MaterialButton
    private lateinit var btnBackEdit: MaterialButton
    private lateinit var publishProgress: ProgressBar

    private var copiedFromListingId: Long? = null
    private var binding = false
    private var draftRestored = false
    private var profile: JsonObject? = null
    /**
     * Rozpracovaná publikace (vytvořený inzerát + už nahrané fotky) je mimo instanci
     * fragmentu — viz [progressCreatedId]. Odpověď serveru, která dorazí až po otočení
     * telefonu, se tak neztratí a další kliknutí nevytvoří duplicitní inzerát.
     */
    private var createdId: Long?
        get() = progressCreatedId
        set(value) {
            progressCreatedId = value
        }
    private val uploadedUris: MutableSet<Uri> get() = progressUploaded
    private var publishing = false
    private var hasLoadedInitialData = false

    private val draftHandler = Handler(Looper.getMainLooper())
    private val saveDraftRunnable = Runnable { saveDraftNow() }

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (::photoStrip.isInitialized && uris.isNotEmpty()) photoStrip.addUris(uris)
    }

    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (::location.isInitialized) location.onPermissionResult(result.values.any { it })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        copiedFromListingId = arguments?.getLong(ARG_COPY_ID, -1L)?.takeIf { it > 0L }
            ?: activity?.intent?.getLongExtra(EXTRA_COPY_ID, -1L)?.takeIf { it > 0L }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        Maps.init(requireContext())
        val view = inflater.inflate(R.layout.fragment_sell, container, false)
        client = BazarClient.get(requireContext())

        scroll = view.findViewById(R.id.sell_scroll)
        formContainer = view.findViewById(R.id.form_container)
        previewContainer = view.findViewById(R.id.preview_container)
        title = view.findViewById(R.id.title)
        description = view.findViewById(R.id.desc)
        price = view.findViewById(R.id.price)
        city = view.findViewById(R.id.city)
        categorySpinner = view.findViewById(R.id.category)
        conditionSpinner = view.findViewById(R.id.condition)
        errorBox = view.findViewById(R.id.error_box)
        linkAccount = view.findViewById(R.id.link_account)
        draftBanner = view.findViewById(R.id.draft_banner)
        profileNote = view.findViewById(R.id.profile_note)
        smartPanel = view.findViewById(R.id.smart_panel)
        smartArrow = view.findViewById(R.id.smart_arrow)
        previewMap = view.findViewById(R.id.preview_map)
        previewMapNote = view.findViewById(R.id.preview_map_note)
        previewMainImage = view.findViewById(R.id.preview_main_image)
        previewNoImage = view.findViewById(R.id.preview_no_image)
        previewThumbsScroll = view.findViewById(R.id.preview_thumbs_scroll)
        previewThumbs = view.findViewById(R.id.preview_thumbs)
        btnPublish = view.findViewById(R.id.btn_publish)
        btnBackEdit = view.findViewById(R.id.btn_back_edit)
        publishProgress = view.findViewById(R.id.publish_progress)

        Maps.setup(previewMap)
        categorySpinner.adapter = cz.bazar.android.util.Widgets.spinnerAdapter(requireContext(), Catalog.sellCategoryLabels(requireContext()))
        conditionSpinner.adapter = cz.bazar.android.util.Widgets.spinnerAdapter(requireContext(), Catalog.conditionLabels(requireContext()))

        location = LocationPicker(
            activity = requireActivity(),
            root = view.findViewById(R.id.location_picker),
            client = { client },
            requestPermission = { askLocation.launch(LocationPicker.PERMISSIONS) },
        ) { placeCity, zip ->
            if (placeCity.isNotEmpty()) city.setText(placeCity)
            saveLocationPrompt.onPlacePicked(placeCity, zip)
            scheduleDraftSave()
        }

        saveLocationPrompt = SaveLocationPrompt(
            activity = requireActivity() as AppCompatActivity,
            container = view.findViewById(R.id.save_location_prompt),
            client = { client },
            onSaved = { refreshProfileLocation(applyPrefill = false) },
        )

        photoStrip = PhotoStrip(
            activity = requireActivity() as AppCompatActivity,
            root = view.findViewById(R.id.photo_strip),
            existingCount = { 0 },
            onPickClick = { pickPhotos.launch("image/*") },
        )

        // Rychlé doplnění — jen sbalitelná připomínka Google Lens, bez iframu (Google ho blokuje).
        view.findViewById<View>(R.id.smart_toggle).setOnClickListener {
            val open = smartPanel.visibility != View.VISIBLE
            smartPanel.visibility = if (open) View.VISIBLE else View.GONE
            smartArrow.text = if (open) "▾" else "▸"
        }
        view.findViewById<View>(R.id.btn_lens).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://lens.google.com/upload")))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(requireContext(), getString(R.string.error_open_link), Toast.LENGTH_LONG).show()
            }
        }

        view.findViewById<View>(R.id.btn_continue).setOnClickListener {
            if (validateForm()) showPreview() else scroll.smoothScrollTo(0, 0)
        }
        linkAccount.setOnClickListener {
            startActivity(Intent(requireContext(), AccountActivity::class.java))
        }
        view.findViewById<View>(R.id.btn_start_over).setOnClickListener { startOver() }
        btnBackEdit.setOnClickListener {
            previewContainer.visibility = View.GONE
            formContainer.visibility = View.VISIBLE
            scroll.smoothScrollTo(0, 0)
        }
        btnPublish.setOnClickListener { publish() }

        installWatchers()

        if (savedInstanceState != null) {
            // Znovuvytvoření (otočení telefonu): texty a výběry obnoví Android sám,
            // fotky, poloha a stav publikace jsou v savedInstanceState.
            restoreState(savedInstanceState)
            refreshProfileLocation(applyPrefill = false)
        } else {
            // Nový formulář — nezačínat s rozpracovanou publikací z dřívějška.
            createdId = null
            uploadedUris.clear()
            if (copiedFromListingId != null) {
                loadCopySource(copiedFromListingId!!)
                refreshProfileLocation(applyPrefill = false)
            } else {
                restoreDraft()
                refreshProfileLocation(applyPrefill = true)
            }
        }
        hasLoadedInitialData = true
        return view
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // Náhled se skládá z textů formuláře — ty jsou obnovené až teď.
        if (savedInstanceState?.getBoolean(STATE_PREVIEW) == true) showPreview()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::photoStrip.isInitialized) return
        outState.putParcelableArrayList(STATE_PHOTOS, ArrayList(photoStrip.uris()))
        location.saveState(outState)
        createdId?.let { outState.putLong(STATE_CREATED_ID, it) }
        outState.putParcelableArrayList(STATE_UPLOADED, ArrayList(uploadedUris))
        outState.putBoolean(STATE_PREVIEW, previewContainer.visibility == View.VISIBLE)
        outState.putBoolean(STATE_DRAFT_BANNER, draftBanner.visibility == View.VISIBLE)
        if (profileNote.visibility == View.VISIBLE) {
            outState.putString(STATE_PROFILE_NOTE, profileNote.text.toString())
        }
        if (errorBox.visibility == View.VISIBLE) {
            outState.putString(STATE_ERROR, errorBox.text.toString())
            outState.putBoolean(STATE_ACCOUNT_LINK, linkAccount.visibility == View.VISIBLE)
        }
    }

    private fun restoreState(state: Bundle) {
        binding = true
        BundleCompat.getParcelableArrayList(state, STATE_PHOTOS, Uri::class.java)?.let {
            photoStrip.restoreUris(it)
        }
        location.restoreState(state)
        binding = false
        // Po ukončení procesu systémem drží rozpracovanou publikaci jen Bundle.
        if (createdId == null && state.containsKey(STATE_CREATED_ID)) {
            createdId = state.getLong(STATE_CREATED_ID)
            BundleCompat.getParcelableArrayList(state, STATE_UPLOADED, Uri::class.java)?.let {
                uploadedUris.addAll(it)
            }
        }
        draftRestored = state.getBoolean(STATE_DRAFT_BANNER)
        draftBanner.visibility = if (draftRestored) View.VISIBLE else View.GONE
        state.getString(STATE_PROFILE_NOTE)?.let { showProfileNote(it) }
        state.getString(STATE_ERROR)?.let { message ->
            errorBox.text = message
            errorBox.visibility = View.VISIBLE
            linkAccount.visibility = if (state.getBoolean(STATE_ACCOUNT_LINK)) View.VISIBLE else View.GONE
        }
    }

    override fun onResume() {
        super.onResume()
        if (::location.isInitialized) {
            client = BazarClient.get(requireContext())
            location.onResume()
            previewMap.onResume()
            if (hasLoadedInitialData) refreshProfileLocation(applyPrefill = false)
        }
    }

    override fun onPause() {
        if (::location.isInitialized) {
            draftHandler.removeCallbacks(saveDraftRunnable)
            saveDraftNow()
            location.onPause()
            previewMap.onPause()
        }
        super.onPause()
    }

    override fun onDestroyView() {
        draftHandler.removeCallbacks(saveDraftRunnable)
        if (::previewMap.isInitialized) previewMap.onDetach()
        super.onDestroyView()
    }

    // ---------- koncept a předvyplnění ----------

    private fun restoreDraft() {
        val draft = ListingDraftStore.load(requireContext(), client.userId()) ?: return
        binding = true
        if (draft.title.isNotBlank()) title.setText(draft.title)
        if (draft.description.isNotBlank()) description.setText(draft.description)
        if (draft.price.isNotBlank()) price.setText(draft.price)
        if (draft.city.isNotBlank()) city.setText(draft.city)
        if (draft.zip.isNotBlank()) location.setZipIfEmpty(draft.zip)
        val catIdx = Catalog.CATEGORY_VALUES.indexOf(draft.category)
        if (catIdx > 0) categorySpinner.setSelection(catIdx)
        val condIdx = Catalog.CONDITION_VALUES.indexOf(draft.condition)
        if (condIdx > 0) conditionSpinner.setSelection(condIdx)
        if (draft.lat != null && draft.lon != null) {
            location.setPosition(draft.lat, draft.lon, draft.city.ifEmpty { null })
        }
        binding = false
        draftRestored = true
        draftBanner.visibility = View.VISIBLE
    }

    private fun installWatchers() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = scheduleDraftSave()
        }
        title.addTextChangedListener(watcher)
        description.addTextChangedListener(watcher)
        price.addTextChangedListener(watcher)
        city.addTextChangedListener(watcher)
        val selection = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = scheduleDraftSave()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        categorySpinner.onItemSelectedListener = selection
        conditionSpinner.onItemSelectedListener = selection
    }

    private fun scheduleDraftSave() {
        if (binding || publishing) return
        draftHandler.removeCallbacks(saveDraftRunnable)
        draftHandler.postDelayed(saveDraftRunnable, 500L)
    }

    private fun saveDraftNow() {
        if (!isAdded || binding || publishing || !::title.isInitialized) return
        val cat = Catalog.CATEGORY_VALUES.getOrElse(categorySpinner.selectedItemPosition) { "" }
        val cond = Catalog.CONDITION_VALUES.getOrElse(conditionSpinner.selectedItemPosition) { "" }
        val draft = ListingDraftStore.Draft(
            title = title.text.toString(),
            description = description.text.toString(),
            price = price.text.toString(),
            category = cat,
            condition = cond,
            city = city.text.toString(),
            zip = location.zipText(),
            lat = location.lat,
            lon = location.lon,
        )
        ListingDraftStore.save(requireContext(), client.userId(), draft)
    }

    private fun startOver() {
        binding = true
        title.setText("")
        description.setText("")
        price.setText("")
        city.setText("")
        categorySpinner.setSelection(0)
        conditionSpinner.setSelection(0)
        location.clearPosition()
        binding = false
        photoStrip.clear()
        profileNote.visibility = View.GONE
        draftBanner.visibility = View.GONE
        errorBox.visibility = View.GONE
        linkAccount.visibility = View.GONE
        draftRestored = false
        createdId = null
        uploadedUris.clear()
        ListingDraftStore.clear(requireContext(), client.userId())
        saveLocationPrompt.reset()
    }

    private fun refreshProfileLocation(applyPrefill: Boolean) {
        if (!client.isLoggedIn()) return
        client.api().location().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) return
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    profile = body
                    saveLocationPrompt.setProfile(body)
                    if (applyPrefill) prefillFromProfile(body)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun prefillFromProfile(p: JsonObject) {
        if (!J.bool(p, "hasProfile")) return
        val profileCity = J.str(p, "city")
        val postal = J.str(p, "postalCode")
        if (profileCity.isNotBlank() && city.text.isNullOrBlank()) city.setText(profileCity)
        if (postal.isNotBlank()) {
            location.setZipIfEmpty(postal)
            val clean = postal.replace(Regex("\\s"), "")
            val resolve = client.api().zip(clean)
            resolve.enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    val g = response.body()
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        if (response.isSuccessful && g != null && location.lat == null && location.lon == null) {
                            location.setPosition(J.dbl(g, "lat", 0.0), J.dbl(g, "lon", 0.0), profileCity)
                            val resolvedCity = J.str(g, "city").ifEmpty { profileCity }
                            showProfileNote(getString(R.string.sell_location_prefilled, postal, resolvedCity))
                            saveDraftNow()
                        } else if (response.isSuccessful) {
                            // Uživatel mezitím polohu vyplnil sám.
                        } else if (profileCity.isNotBlank()) {
                            showProfileNote(getString(R.string.sell_city_prefilled_add_location))
                        }
                    }
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    activity?.runOnUiThread {
                        if (isAdded && profileCity.isNotBlank()) {
                            showProfileNote(getString(R.string.sell_city_prefilled_add_location))
                        }
                    }
                }
            })
        } else if (profileCity.isNotBlank()) {
            showProfileNote(getString(R.string.sell_city_prefilled))
        }
    }

    private fun showProfileNote(text: String) {
        profileNote.text = text
        profileNote.visibility = View.VISIBLE
    }

    private fun loadCopySource(sourceId: Long) {
        client.api().listing(sourceId).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val item = response.body()
                if (!response.isSuccessful || item == null) return
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    val me = client.userId()
                    if (me == null || J.lng(item, "sellerId") != me) return@runOnUiThread
                    binding = true
                    val baseTitle = J.str(item, "title")
                    title.setText(if (baseTitle.isNotEmpty()) getString(R.string.sell_copy_title, baseTitle) else "")
                    description.setText(J.str(item, "description"))
                    val rawPrice = J.dec(item, "priceCzk")
                    if (rawPrice != null && rawPrice.signum() > 0) {
                        price.setText(Czk.formatInput(rawPrice))
                    }
                    city.setText(J.str(item, "city"))
                    val catIdx = Catalog.CATEGORY_VALUES.indexOf(J.str(item, "category"))
                    if (catIdx >= 0) categorySpinner.setSelection(catIdx)
                    val condIdx = Catalog.CONDITION_VALUES.indexOf(J.str(item, "condition"))
                    if (condIdx >= 0) conditionSpinner.setSelection(condIdx)
                    val lat = J.dbl(item, "lat", Double.NaN)
                    val lon = J.dbl(item, "lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) location.setPosition(lat, lon, J.str(item, "city"))
                    binding = false
                    showProfileNote(getString(R.string.sell_prefilled_from_copy))
                    draftRestored = false
                    draftBanner.visibility = View.GONE
                    scheduleDraftSave()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    // ---------- validace a náhled ----------

    private fun selectedCategory(): String =
        Catalog.CATEGORY_VALUES.getOrElse(categorySpinner.selectedItemPosition) { "" }

    private fun selectedCondition(): String =
        Catalog.CONDITION_VALUES.getOrElse(conditionSpinner.selectedItemPosition) { "" }

    private fun validateForm(): Boolean {
        val firstError = listOfNotNull(
            Validate.title(title.text.toString()),
            Validate.description(description.text.toString()),
            Validate.price(price.text.toString()),
            Validate.requiredChoice(R.string.category_label, selectedCategory()),
            Validate.requiredChoice(R.string.condition_label, selectedCondition()),
            Validate.city(city.text.toString()),
        ).firstOrNull()
        if (firstError != null) {
            showFormError(getString(R.string.form_check_fields, firstError.text(requireContext())), accountLink = false)
            return false
        }
        errorBox.visibility = View.GONE
        linkAccount.visibility = View.GONE
        return true
    }

    private fun showFormError(message: String, accountLink: Boolean) {
        formContainer.visibility = View.VISIBLE
        previewContainer.visibility = View.GONE
        errorBox.text = message
        errorBox.visibility = View.VISIBLE
        linkAccount.visibility = if (accountLink || message.contains("Daňový profil")) View.VISIBLE else View.GONE
        scroll.post { scroll.smoothScrollTo(0, 0) }
    }

    private fun toPayload(): LinkedHashMap<String, Any> {
        val body = LinkedHashMap<String, Any>()
        body["title"] = title.text.toString().trim()
        body["description"] = description.text.toString().trim()
        body["priceCzk"] = Czk.parse(price.text.toString()) ?: return body
        body["category"] = selectedCategory()
        body["condition"] = selectedCondition()
        body["city"] = city.text.toString().trim()
        val lat = location.lat
        val lon = location.lon
        if (lat != null && lon != null) {
            body["lat"] = lat
            body["lon"] = lon
        }
        return body
    }

    private fun showPreview() {
        val body = toPayload()
        formContainer.visibility = View.GONE
        previewContainer.visibility = View.VISIBLE
        scroll.post { scroll.scrollTo(0, 0) }

        previewMainImage.setImageDrawable(null)
        previewThumbs.removeAllViews()
        val uris = photoStrip.uris()
        if (uris.isNotEmpty()) {
            previewNoImage.visibility = View.GONE
            previewMainImage.visibility = View.VISIBLE
            ImageLoader.loadLocal(requireContext(), previewMainImage, uris[0])
            val rest = uris.drop(1)
            if (rest.isNotEmpty()) {
                previewThumbsScroll.visibility = View.VISIBLE
                for (uri in rest) {
                    val iv = AspectImageView(requireContext()).apply {
                        aspectRatio = 1f
                        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                            marginEnd = dp(4)
                        }
                        contentDescription = null
                    }
                    ImageLoader.loadLocal(requireContext(), iv, uri)
                    previewThumbs.addView(iv)
                }
            } else previewThumbsScroll.visibility = View.GONE
        } else {
            previewMainImage.visibility = View.GONE
            previewNoImage.visibility = View.VISIBLE
            previewThumbsScroll.visibility = View.GONE
        }

        previewContainer.findViewById<TextView>(R.id.preview_title).text = body["title"] as String
        previewContainer.findViewById<TextView>(R.id.preview_price).text = J.price(body["priceCzk"] as? java.math.BigDecimal)
        previewContainer.findViewById<TextView>(R.id.preview_facts).text = getString(
            R.string.sell_preview_facts,
            body["condition"],
            Catalog.catLabel(requireContext(), body["category"] as String),
            body["city"],
        )
        previewContainer.findViewById<TextView>(R.id.preview_desc).text = body["description"] as String

        val lat = location.lat
        val lon = location.lon
        if (lat != null && lon != null) {
            previewMap.visibility = View.VISIBLE
            previewMapNote.text = getString(R.string.listing_map_note)
            Maps.clearPoint(previewMap)
            Maps.showPoint(previewMap, lat, lon, body["title"] as String, recenter = true)
        } else {
            previewMap.visibility = View.GONE
            previewMapNote.text = getString(R.string.listing_no_location)
        }
    }

    // ---------- publikace (s obnovou po částečném selhání) ----------

    private fun setPublishing(busy: Boolean) {
        if (!isAdded) return
        publishing = busy
        publishProgress.visibility = if (busy) View.VISIBLE else View.GONE
        btnPublish.isEnabled = !busy
        btnBackEdit.isEnabled = !busy
        btnPublish.text = if (busy) getString(R.string.publishing) else getString(R.string.publish_listing)
    }

    private fun publish() {
        if (publishing) return
        if (!validateForm()) return
        setPublishing(true)
        val body = toPayload()
        val target = createdId
        if (target == null) {
            client.api().createListing(body).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    val created = response.body()
                    // Zapsat hned — i když se fragment mezitím znovu vytvořil (otočení),
                    // další pokus pak inzerát jen doplní místo vytvoření duplicitního.
                    if (response.isSuccessful && created != null) createdId = J.lng(created, "id")
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        if (response.isSuccessful && created != null) {
                            uploadNext(J.lng(created, "id"))
                        } else {
                            val (code, msg) = parseError(response, getString(R.string.error_publish))
                            failPublish(code, msg)
                        }
                    }
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    activity?.runOnUiThread {
                        if (isAdded) failPublish(null, getString(R.string.error_network, t.message))
                    }
                }
            })
        } else {
            client.api().updateListing(target, body).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        if (response.isSuccessful) uploadNext(target)
                        else {
                            val (code, msg) = parseError(response, getString(R.string.error_publish))
                            failPublish(code, msg)
                        }
                    }
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    activity?.runOnUiThread {
                        if (isAdded) failPublish(null, getString(R.string.error_network, t.message))
                    }
                }
            })
        }
    }

    private fun uploadNext(listingId: Long) {
        val next = photoStrip.uris().firstOrNull { !uploadedUris.contains(it) }
        if (next == null) {
            finishPublish(listingId)
            return
        }
        val resolver = requireContext().contentResolver
        Thread {
            val read = Photos.readPart(resolver, next)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                when (read) {
                    is Photos.Read.Error -> {
                        val message = getString(read.messageRes) + (read.detail?.let { ": $it" } ?: "")
                        failPublish(null, message)
                    }
                    is Photos.Read.Ok -> client.api().addImage(listingId, read.part).enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            // Nahranou fotku si poznamenat hned (viz createdId výše).
                            if (response.isSuccessful && response.body() != null) uploadedUris.add(next)
                            activity?.runOnUiThread {
                                if (!isAdded) return@runOnUiThread
                                if (response.isSuccessful && response.body() != null) {
                                    uploadNext(listingId)
                                } else {
                                    val (code, msg) = parseError(response, getString(R.string.error_photo_upload))
                                    failPublish(code, msg)
                                }
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            activity?.runOnUiThread {
                                if (isAdded) failPublish(null, getString(R.string.error_network, t.message))
                            }
                        }
                    })
                }
            }
        }.start()
    }

    private fun parseError(response: Response<*>, fallback: String): Pair<String?, String> {
        val tail = "$fallback (${response.code()})"
        return try {
            val raw = response.errorBody()?.string() ?: return null to tail
            val json = JsonParser.parseString(raw)
            if (!json.isJsonObject) return null to tail
            val obj = json.asJsonObject
            val code = obj.get("code")?.takeIf { !it.isJsonNull }?.asString
            val msg = obj.get("messageCs")?.takeIf { !it.isJsonNull }?.asString ?: tail
            code to msg
        } catch (_: Exception) {
            null to tail
        }
    }

    private fun failPublish(code: String?, message: String) {
        setPublishing(false)
        var text = if (code == "DAC7_PROFILE_REQUIRED") {
            getString(R.string.sell_dac7_required, message)
        } else message
        if (createdId != null) {
            text += getString(R.string.sell_partial_created)
        }
        showFormError(text, accountLink = code == "DAC7_PROFILE_REQUIRED")
    }

    private fun finishPublish(listingId: Long) {
        setPublishing(false)
        ListingDraftStore.clear(requireContext(), client.userId())
        binding = true
        title.setText("")
        description.setText("")
        price.setText("")
        city.setText("")
        categorySpinner.setSelection(0)
        conditionSpinner.setSelection(0)
        location.clearPosition()
        binding = false
        photoStrip.clear()
        saveLocationPrompt.reset()
        profileNote.visibility = View.GONE
        draftBanner.visibility = View.GONE
        errorBox.visibility = View.GONE
        linkAccount.visibility = View.GONE
        previewContainer.visibility = View.GONE
        formContainer.visibility = View.VISIBLE
        createdId = null
        uploadedUris.clear()
        draftRestored = false
        scroll.post { scroll.scrollTo(0, 0) }
        Toast.makeText(requireContext(), R.string.published, Toast.LENGTH_SHORT).show()
        DetailActivity.open(requireContext(), listingId)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val ARG_COPY_ID = "copy_from_listing_id"
        const val EXTRA_COPY_ID = "copy_from_listing_id"

        private const val STATE_PHOTOS = "sell_photos"
        private const val STATE_CREATED_ID = "sell_created_id"
        private const val STATE_UPLOADED = "sell_uploaded"
        private const val STATE_PREVIEW = "sell_preview"
        private const val STATE_DRAFT_BANNER = "sell_draft_banner"
        private const val STATE_PROFILE_NOTE = "sell_profile_note"
        private const val STATE_ERROR = "sell_error"
        private const val STATE_ACCOUNT_LINK = "sell_account_link"

        /** Rozpracovaná publikace — viz [createdId]. Platí pro jedinou obrazovku Prodat. */
        @Volatile
        private var progressCreatedId: Long? = null
        private val progressUploaded: MutableSet<Uri> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        fun newCopyInstance(listingId: Long): SellFragment =
            SellFragment().apply {
                arguments = Bundle().apply { putLong(ARG_COPY_ID, listingId) }
            }
    }
}
package cz.bazar.android.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Czk
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.J
import cz.bazar.android.util.RecentStore
import cz.bazar.android.util.Validate
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Úvodní obrazovka = webový Home + Search: formulář hledání, naposledy zobrazené,
 * výsledky a stránkování. Nahrazuje dřívější samostatnou záložku Hledat.
 */
class HomeFragment : Fragment() {

    private data class Criteria(
        val q: String = "",
        val category: String = "",
        val minPrice: String = "",
        val maxPrice: String = "",
        val sort: String = "relevance",
        val lat: Double? = null,
        val lon: Double? = null,
        val radiusKm: String = "25",
        val geoLabel: String = "",
        val geoFromProfile: Boolean = false,
    ) {
        val searching: Boolean
            get() = q.isNotBlank() || category.isNotBlank() || minPrice.isNotBlank() ||
                    maxPrice.isNotBlank() || sort != "relevance" || (lat != null && lon != null)
    }

    private lateinit var client: BazarClient
    private lateinit var q: EditText
    private lateinit var category: Spinner
    private lateinit var sort: Spinner
    private lateinit var minPrice: EditText
    private lateinit var maxPrice: EditText
    private lateinit var zip: EditText
    private lateinit var radius: EditText
    private lateinit var btnGeo: MaterialButton
    private lateinit var geoChip: TextView
    private lateinit var geoError: TextView
    private lateinit var resultsTitle: TextView
    private lateinit var btnClear: TextView
    private lateinit var loading: TextView
    private lateinit var errorView: TextView
    private lateinit var results: LinearLayout
    private lateinit var empty: TextView
    private lateinit var loadMore: MaterialButton
    private lateinit var recentBox: View
    private lateinit var recentRow: LinearLayout
    private lateinit var cards: ListingCards

    private var applied = Criteria()
    private val items = ArrayList<JsonObject>()
    private var favoriteIds: Set<Long> = emptySet()
    private var nextCursor: String? = null
    private var loadingItems = false
    private var loadingMore = false
    private var requestSeq = 0
    private var profileGeoDone = false
    private var firstResume = true
    private var hasLoadedOnce = false

    // Rozpracovaný filtr okolí (potvrzený tlačítkem Použít okolí / z profilu).
    private var geoLat: Double? = null
    private var geoLon: Double? = null
    private var geoLabel: String = ""
    private var geoFromProfile = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.fragment_home, container, false)
        client = BazarClient.get(requireContext())

        q = view.findViewById(R.id.q)
        category = view.findViewById(R.id.category)
        sort = view.findViewById(R.id.sort)
        minPrice = view.findViewById(R.id.minPrice)
        maxPrice = view.findViewById(R.id.maxPrice)
        zip = view.findViewById(R.id.zip)
        radius = view.findViewById(R.id.radius)
        btnGeo = view.findViewById(R.id.btn_geo)
        geoChip = view.findViewById(R.id.geo_chip)
        geoError = view.findViewById(R.id.geo_error)
        resultsTitle = view.findViewById(R.id.results_title)
        btnClear = view.findViewById(R.id.btn_clear_filters)
        loading = view.findViewById(R.id.loading)
        errorView = view.findViewById(R.id.error)
        results = view.findViewById(R.id.results)
        empty = view.findViewById(R.id.empty)
        loadMore = view.findViewById(R.id.load_more)
        recentBox = view.findViewById(R.id.recent_box)
        recentRow = view.findViewById(R.id.recent_row)

        category.adapter = cz.bazar.android.util.Widgets.spinnerAdapter(requireContext(), Catalog.categoryLabels(requireContext()))
        sort.adapter = cz.bazar.android.util.Widgets.spinnerAdapter(requireContext(), Catalog.sortLabels(requireContext()))

        cards = ListingCards(requireActivity() as androidx.appcompat.app.AppCompatActivity, client, results) {
            refreshFavorites()
        }

        view.findViewById<MaterialButton>(R.id.btn_search).setOnClickListener { submit() }
        q.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submit()
                true
            } else false
        }
        btnGeo.setOnClickListener { applyZipFromInput() }
        geoChip.setOnClickListener { clearGeo() }
        btnClear.setOnClickListener { clearFilters() }
        loadMore.setOnClickListener { loadNextPage() }

        refreshRecent()
        refreshFavorites()
        if (savedInstanceState != null) {
            // Otočení telefonu: pole formuláře obnoví Android sám, výsledky ale musí
            // odpovídat naposledy použitým filtrům, ne výchozímu výpisu.
            restoreState(savedInstanceState)
            if (geoLat != null && geoLon != null) showGeoChip()
            prefillProfileGeo()
            runSearch(applied, null, append = false)
        } else {
            prefillProfileGeo()
            runSearch(Criteria(), null, append = false)
        }
        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        with(applied) {
            outState.putString(STATE_Q, q)
            outState.putString(STATE_CATEGORY, category)
            outState.putString(STATE_MIN, minPrice)
            outState.putString(STATE_MAX, maxPrice)
            outState.putString(STATE_SORT, sort)
            outState.putString(STATE_RADIUS, radiusKm)
            lat?.let { outState.putDouble(STATE_APPLIED_LAT, it) }
            lon?.let { outState.putDouble(STATE_APPLIED_LON, it) }
            outState.putString(STATE_APPLIED_GEO_LABEL, geoLabel)
            outState.putBoolean(STATE_APPLIED_GEO_PROFILE, geoFromProfile)
        }
        // Okolí vybrané ve formuláři (ještě nemusí být použité tlačítkem Hledat).
        geoLat?.let { outState.putDouble(STATE_GEO_LAT, it) }
        geoLon?.let { outState.putDouble(STATE_GEO_LON, it) }
        outState.putString(STATE_GEO_LABEL, geoLabel)
        outState.putBoolean(STATE_GEO_PROFILE, geoFromProfile)
        outState.putBoolean(STATE_PROFILE_GEO_DONE, profileGeoDone)
    }

    private fun restoreState(state: Bundle) {
        fun double(key: String): Double? = if (state.containsKey(key)) state.getDouble(key) else null
        applied = Criteria(
            q = state.getString(STATE_Q).orEmpty(),
            category = state.getString(STATE_CATEGORY).orEmpty(),
            minPrice = state.getString(STATE_MIN).orEmpty(),
            maxPrice = state.getString(STATE_MAX).orEmpty(),
            sort = state.getString(STATE_SORT) ?: "relevance",
            lat = double(STATE_APPLIED_LAT),
            lon = double(STATE_APPLIED_LON),
            radiusKm = state.getString(STATE_RADIUS) ?: "25",
            geoLabel = state.getString(STATE_APPLIED_GEO_LABEL).orEmpty(),
            geoFromProfile = state.getBoolean(STATE_APPLIED_GEO_PROFILE),
        )
        geoLat = double(STATE_GEO_LAT)
        geoLon = double(STATE_GEO_LON)
        geoLabel = state.getString(STATE_GEO_LABEL).orEmpty()
        geoFromProfile = state.getBoolean(STATE_GEO_PROFILE)
        profileGeoDone = state.getBoolean(STATE_PROFILE_GEO_DONE)
    }

    override fun onResume() {
        super.onResume()
        if (!::client.isInitialized) return
        client = BazarClient.get(requireContext())
        if (firstResume) {
            firstResume = false
            return
        }
        refreshRecent()
        refreshFavorites()
        if (!profileGeoDone) prefillProfileGeo()
        if (hasLoadedOnce) runSearch(applied, null, append = false)
    }

    // ---------- formulář a filtry ----------

    private fun submit() {
        val qv = q.text.toString().trim()
        val cat = Catalog.CATEGORY_VALUES.getOrElse(category.selectedItemPosition) { "" }
        val sortVal = Catalog.SORT_VALUES.getOrElse(sort.selectedItemPosition) { "relevance" }
        val min = minPrice.text.toString().trim()
        val max = maxPrice.text.toString().trim()
        val priceError = Validate.optionalPrice(min) ?: Validate.optionalPrice(max)
        if (priceError != null) {
            Toast.makeText(requireContext(), priceError.text(requireContext()), Toast.LENGTH_SHORT).show()
            return
        }
        val minNorm = if (min.isNotEmpty()) Czk.normalize(min) else null
        val maxNorm = if (max.isNotEmpty()) Czk.normalize(max) else null
        if (minNorm != null && maxNorm != null && Czk.parse(minNorm)!! > Czk.parse(maxNorm)!!) {
            Toast.makeText(requireContext(), getString(R.string.home_error_price_range), Toast.LENGTH_SHORT).show()
            return
        }
        val rad = radius.text.toString().trim().ifEmpty { "25" }
        geoError.visibility = View.GONE
        applied = Criteria(
            q = qv,
            category = cat,
            minPrice = minNorm.orEmpty(),
            maxPrice = maxNorm.orEmpty(),
            sort = sortVal,
            lat = geoLat,
            lon = geoLon,
            radiusKm = rad,
            geoLabel = geoLabel,
            geoFromProfile = geoFromProfile,
        )
        runSearch(applied, null, append = false)
    }

    private fun clearFilters() {
        q.setText("")
        category.setSelection(0)
        sort.setSelection(0)
        minPrice.setText("")
        maxPrice.setText("")
        radius.setText("")
        clearGeo()
        geoError.visibility = View.GONE
        applied = Criteria()
        runSearch(applied, null, append = false)
    }

    private fun applyZipFromInput() {
        val clean = zip.text.toString().replace(Regex("\\s"), "")
        if (!Regex("^\\d{3,10}$").matches(clean)) {
            geoError.text = getString(R.string.location_zip_invalid)
            geoError.visibility = View.VISIBLE
            return
        }
        geoError.visibility = View.GONE
        btnGeo.isEnabled = false
        btnGeo.text = getString(R.string.searching)
        client.api().zip(clean).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    btnGeo.isEnabled = true
                    btnGeo.text = getString(R.string.use_nearby)
                    val body = response.body()
                    if (response.isSuccessful && body != null) {
                        geoLat = J.dbl(body, "lat", Double.NaN)
                        geoLon = J.dbl(body, "lon", Double.NaN)
                        if (geoLat?.isNaN() == true || geoLon?.isNaN() == true) {
                            geoLat = null
                            geoLon = null
                            geoError.text = getString(R.string.home_error_zip)
                            geoError.visibility = View.VISIBLE
                            return@runOnUiThread
                        }
                        geoLabel = J.str(body, "city").ifEmpty { clean }
                        geoFromProfile = false
                        if (radius.text.isNullOrBlank()) radius.setText("25")
                        showGeoChip()
                    } else {
                        geoError.text = J.errMsg(response, getString(R.string.error_zip_not_found))
                        geoError.visibility = View.VISIBLE
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    btnGeo.isEnabled = true
                    btnGeo.text = getString(R.string.use_nearby)
                    geoError.text = getString(R.string.error_network, t.message)
                    geoError.visibility = View.VISIBLE
                }
            }
        })
    }

    private fun prefillProfileGeo() {
        if (profileGeoDone || !client.isLoggedIn()) return
        profileGeoDone = true
        client.api().location().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body() ?: return
                if (!response.isSuccessful || !J.bool(body, "hasProfile")) return
                val postal = J.str(body, "postalCode")
                if (postal.isBlank() || geoLat != null || geoLon != null) return
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    if (zip.text.isNullOrBlank()) zip.setText(postal)
                    val clean = postal.replace(Regex("\\s"), "")
                    client.api().zip(clean).enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response2: Response<JsonObject>) {
                            val g = response2.body() ?: return
                            if (!response2.isSuccessful) return
                            activity?.runOnUiThread {
                                if (!isAdded || geoLat != null) return@runOnUiThread
                                geoLat = J.dbl(g, "lat", Double.NaN)
                                geoLon = J.dbl(g, "lon", Double.NaN)
                                if (geoLat?.isNaN() == true || geoLon?.isNaN() == true) {
                                    geoLat = null; geoLon = null; return@runOnUiThread
                                }
                                geoLabel = J.str(g, "city").ifEmpty { clean }
                                geoFromProfile = true
                                if (radius.text.isNullOrBlank()) radius.setText("25")
                                if (zip.text.isNullOrBlank()) zip.setText(postal)
                                showGeoChip()
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
                    })
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun showGeoChip() {
        btnGeo.visibility = View.GONE
        geoChip.visibility = View.VISIBLE
        geoChip.text = getString(if (geoFromProfile) R.string.home_geo_chip_profile else R.string.home_geo_chip, geoLabel)
    }

    private fun clearGeo() {
        geoLat = null
        geoLon = null
        geoLabel = ""
        geoFromProfile = false
        zip.setText("")
        geoError.visibility = View.GONE
        geoChip.visibility = View.GONE
        btnGeo.visibility = View.VISIBLE
    }

    // ---------- hledání a stránkování ----------

    private fun runSearch(criteria: Criteria, cursor: String?, append: Boolean) {
        if (!append) {
            loadingItems = true
            loadingMore = false
            nextCursor = null
            items.clear()
            results.removeAllViews()
            errorView.visibility = View.GONE
            empty.visibility = View.GONE
            loadMore.visibility = View.GONE
            loading.visibility = View.VISIBLE
            loading.text = if (criteria.searching) getString(R.string.searching) else getString(R.string.loading)
        } else {
            loadingMore = true
            loadMore.isEnabled = false
            loadMore.text = getString(R.string.loading)
        }
        updateHeading(criteria)

        val params = LinkedHashMap<String, String>()
        if (criteria.q.isNotBlank()) params["q"] = criteria.q
        if (criteria.category.isNotBlank()) params["category"] = criteria.category
        if (criteria.minPrice.isNotBlank()) params["minPrice"] = criteria.minPrice
        if (criteria.maxPrice.isNotBlank()) params["maxPrice"] = criteria.maxPrice
        if (criteria.sort.isNotBlank()) params["sort"] = criteria.sort
        if (criteria.lat != null && criteria.lon != null) {
            params["lat"] = criteria.lat.toString()
            params["lon"] = criteria.lon.toString()
            params["radiusKm"] = criteria.radiusKm.ifBlank { "25" }
        }
        if (cursor != null) params["cursor"] = cursor
        params["limit"] = "24"

        val seq = ++requestSeq
        client.api().search(params).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                activity?.runOnUiThread {
                    if (!isAdded || seq != requestSeq) return@runOnUiThread
                    loadingItems = false
                    loadingMore = false
                    loading.visibility = View.GONE
                    if (loadMore.visibility == View.VISIBLE) {
                        loadMore.isEnabled = true
                        loadMore.text = getString(R.string.load_more)
                    }
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        errorView.text = J.errMsg(response, getString(R.string.home_error_search))
                        errorView.visibility = View.VISIBLE
                        return@runOnUiThread
                    }
                    val page = J.data(body)
                    items.addAll(page)
                    nextCursor = J.nextCursor(body)
                    hasLoadedOnce = true
                    refreshFavorites()
                    paintResults(criteria)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity?.runOnUiThread {
                    if (!isAdded || seq != requestSeq) return@runOnUiThread
                    loadingItems = false
                    loadingMore = false
                    loading.visibility = View.GONE
                    if (loadMore.visibility == View.VISIBLE) {
                        loadMore.isEnabled = true
                        loadMore.text = getString(R.string.load_more)
                    }
                    errorView.text = getString(R.string.error_network, t.message)
                    errorView.visibility = View.VISIBLE
                }
            }
        })
    }

    private fun loadNextPage() {
        val cursor = nextCursor ?: return
        if (loadingMore) return
        runSearch(applied, cursor, append = true)
    }

    private fun updateHeading(criteria: Criteria) {
        resultsTitle.text = if (criteria.searching) getString(R.string.home_results) else getString(R.string.home_newest)
        btnClear.visibility = if (criteria.searching) View.VISIBLE else View.GONE
    }

    private fun paintResults(criteria: Criteria) {
        cards.render(items, favoriteIds)
        val hasMore = nextCursor != null
        loadMore.visibility = if (!loadingItems && hasMore) View.VISIBLE else View.GONE
        loadMore.isEnabled = true
        loadMore.text = getString(R.string.load_more)
        if (!loadingItems && items.isEmpty() && errorView.visibility != View.VISIBLE) {
            empty.text = if (criteria.searching) {
                getString(R.string.home_nothing_found) + if (criteria.category.isNotBlank()) {
                    getString(R.string.home_try_other_category, Catalog.catLabel(requireContext(), criteria.category))
                } else getString(R.string.home_try_other_filters)
            } else getString(R.string.home_no_listings)
            empty.visibility = View.VISIBLE
        } else {
            empty.visibility = View.GONE
        }
    }

    private fun refreshFavorites() {
        if (!isAdded) return
        Favorites.loadIds(requireContext(), client) { ids ->
            if (!isAdded) return@loadIds
            favoriteIds = ids
            if (::cards.isInitialized && items.isNotEmpty()) cards.render(items, favoriteIds)
        }
    }

    // ---------- naposledy zobrazené ----------

    private fun refreshRecent() {
        if (!isAdded) return
        val ids = RecentStore.ids(requireContext()).take(8)
        if (ids.isEmpty()) {
            recentBox.visibility = View.GONE
            return
        }
        val found = arrayOfNulls<JsonObject>(ids.size)
        var remaining = ids.size
        val seq = ++recentSeq
        ids.forEachIndexed { idx, id ->
            client.api().listing(id).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    val body = response.body()
                    if (response.isSuccessful && body != null) found[idx] = body
                    finishRecent(ids, found, --remaining, seq)
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    finishRecent(ids, found, --remaining, seq)
                }
            })
        }
    }

    private var recentSeq = 0

    private fun finishRecent(ids: List<Long>, found: Array<JsonObject?>, remaining: Int, seq: Int) {
        if (remaining > 0) return
        activity?.runOnUiThread {
            if (!isAdded || seq != recentSeq) return@runOnUiThread
            recentRow.removeAllViews()
            val rows = found.filterNotNull()
            recentBox.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            for (row in rows) {
                val chip = TextView(requireContext()).apply {
                    text = J.str(row, "title")
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.text_primary))
                    background = androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.bg_box_white)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    maxWidth = dp(210)
                    setOnClickListener { DetailActivity.open(requireContext(), J.lng(row, "id")) }
                }
                recentRow.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) })
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val STATE_Q = "home_q"
        const val STATE_CATEGORY = "home_category"
        const val STATE_MIN = "home_min"
        const val STATE_MAX = "home_max"
        const val STATE_SORT = "home_sort"
        const val STATE_RADIUS = "home_radius"
        const val STATE_APPLIED_LAT = "home_applied_lat"
        const val STATE_APPLIED_LON = "home_applied_lon"
        const val STATE_APPLIED_GEO_LABEL = "home_applied_geo_label"
        const val STATE_APPLIED_GEO_PROFILE = "home_applied_geo_profile"
        const val STATE_GEO_LAT = "home_geo_lat"
        const val STATE_GEO_LON = "home_geo_lon"
        const val STATE_GEO_LABEL = "home_geo_label"
        const val STATE_GEO_PROFILE = "home_geo_profile"
        const val STATE_PROFILE_GEO_DONE = "home_profile_geo_done"
    }
}
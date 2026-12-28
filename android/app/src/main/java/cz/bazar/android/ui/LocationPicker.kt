package cz.bazar.android.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.Maps
import cz.bazar.android.util.Ui
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay

/**
 * Výběr polohy inzerátu (místo vyzvednutí) — obdoba webového `LocationPicker.tsx`:
 * PSČ → souřadnice, „Moje poloha“ ze zařízení, nebo klepnutí do mapy.
 * Z vybraného bodu se přes reverzní geokód doplní město a PSČ.
 *
 * Hostitel (fragment/aktivita) musí:
 *  - před inflate layoutu zavolat [Maps.init],
 *  - předávat [onResume]/[onPause] (MapView je potřebuje),
 *  - zaregistrovat žádost o oprávnění k poloze a výsledek předat do [onPermissionResult].
 *
 * @param allowClear zda nabízet „Odebrat polohu“ (server polohu při úpravě odebrat neumí).
 * @param onPlace zavolá se s městem a PSČ, když je uživatel určí mapou nebo polohou zařízení.
 */
class LocationPicker(
    private val activity: Activity,
    root: View,
    private val client: () -> BazarClient,
    private val requestPermission: () -> Unit,
    private val allowClear: Boolean = true,
    private val onPlace: (city: String, zip: String) -> Unit,
) {
    private val zip: EditText = root.findViewById(R.id.zip)
    private val findButton: Button = root.findViewById(R.id.btn_find_zip)
    private val myLocationButton: Button = root.findViewById(R.id.btn_my_location)
    private val clearButton: Button = root.findViewById(R.id.btn_clear_location)
    private val map: MapView = root.findViewById(R.id.location_map)
    private val status: TextView = root.findViewById(R.id.location_status)
    private val handler = Handler(Looper.getMainLooper())
    private var locationRequest: CancellationSignal? = null

    /** Název místa u vybrané polohy (pro hlášku pod mapou a obnovu po otočení). */
    private var placeLabel: String? = null

    /** Vybraná poloha; null = inzerát zveřejní jen město. */
    var lat: Double? = null
        private set
    var lon: Double? = null
        private set

    val hasPosition: Boolean get() = lat != null && lon != null

    init {
        Maps.setup(map)
        map.overlays.add(
            MapEventsOverlay(
                object : MapEventsReceiver {
                    override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                        pick(p.latitude, p.longitude, resolve = true, recenter = false)
                        return true
                    }

                    override fun longPressHelper(p: GeoPoint): Boolean = false
                },
            ),
        )
        findButton.setOnClickListener { findByZip() }
        zip.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                findByZip()
                true
            } else {
                false
            }
        }
        myLocationButton.setOnClickListener {
            if (hasLocationPermission()) fetchDeviceLocation() else requestPermission()
        }
        clearButton.setOnClickListener { clear() }
        updateUi(null)
    }

    /** Text v poli PSČ bez mezer (pro předvyplnění a dohledání při publikaci). */
    fun zipText(): String = zip.text.toString().replace(Regex("\\s"), "")

    fun setZipIfEmpty(value: String) {
        if (zip.text.isNullOrEmpty()) zip.setText(value)
    }

    /** Nastaví existující polohu (např. při úpravě inzerátu) bez dotazu na geokód. */
    fun setPosition(lat: Double, lon: Double, label: String?) {
        pick(lat, lon, resolve = false, recenter = true, label = label)
    }

    /** Uloží vybranou polohu — volá hostitel z `onSaveInstanceState`. */
    fun saveState(out: Bundle) {
        val la = lat
        val lo = lon
        if (la != null && lo != null) {
            out.putDouble(STATE_LAT, la)
            out.putDouble(STATE_LON, lo)
            out.putString(STATE_LABEL, placeLabel)
        }
    }

    /** Obnoví polohu uloženou [saveState]; vrací true, když nějaká byla. */
    fun restoreState(state: Bundle?): Boolean {
        if (state == null || !state.containsKey(STATE_LAT) || !state.containsKey(STATE_LON)) return false
        setPosition(state.getDouble(STATE_LAT), state.getDouble(STATE_LON), state.getString(STATE_LABEL))
        return true
    }

    fun onResume() = map.onResume()

    fun onPause() {
        map.onPause()
        cancelLocationRequest()
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted) {
            fetchDeviceLocation()
        } else {
            status.setText(R.string.location_permission_denied)
        }
    }

    private fun pick(
        lat: Double,
        lon: Double,
        resolve: Boolean,
        recenter: Boolean,
        label: String? = null,
    ) {
        this.lat = Maps.round(lat)
        this.lon = Maps.round(lon)
        Maps.showPoint(map, lat, lon, activity.getString(R.string.location_marker), recenter)
        updateUi(label)
        if (resolve) resolvePlace(lat, lon)
    }

    /** Veřejné vymazání polohy (např. „Začít znovu“ v prodejním formuláři). */
    fun clearPosition() {
        clear()
    }

    private fun clear() {
        lat = null
        lon = null
        Maps.clearPoint(map)
        map.controller.setZoom(Maps.DEFAULT_ZOOM)
        map.controller.animateTo(Maps.DEFAULT_CENTER)
        updateUi(null)
    }

    private fun updateUi(label: String?) {
        placeLabel = if (hasPosition) label else null
        clearButton.visibility = if (allowClear && hasPosition) View.VISIBLE else View.GONE
        status.text = when {
            !hasPosition -> activity.getString(R.string.location_hint_empty)
            !label.isNullOrBlank() -> activity.getString(R.string.location_hint_place, label)
            else -> activity.getString(R.string.location_hint_set)
        }
    }

    /** PSČ → souřadnice (stejný endpoint jako web: `GET /geo/zip`). */
    private fun findByZip() {
        val clean = zipText()
        if (!Regex("^\\d{3,10}$").matches(clean)) {
            status.setText(R.string.location_zip_invalid)
            return
        }
        findButton.isEnabled = false
        client().api().zip(clean).enqueue(
            object : Ui<JsonObject>(activity, activity.getString(R.string.error_zip_not_found)) {
                override fun settle() {
                    findButton.isEnabled = true
                }

                override fun ok(body: JsonObject) {
                    val city = J.str(body, "city")
                    pick(
                        J.dbl(body, "lat", 0.0),
                        J.dbl(body, "lon", 0.0),
                        resolve = false,
                        recenter = true,
                        label = city.ifEmpty { clean },
                    )
                    onPlace(city, clean)
                }
            },
        )
    }

    /** Souřadnice → město a PSČ (`GET /geo/reverse`); doplní je do formuláře. */
    private fun resolvePlace(lat: Double, lon: Double) {
        status.setText(R.string.location_resolving)
        client().api().reverseGeocode(lat, lon).enqueue(
            object : Ui<JsonObject>(activity, activity.getString(R.string.location_error_place_name)) {
                override fun ok(body: JsonObject) {
                    // Uživatel mezitím mohl vybrat jiné místo — starou odpověď zahodit.
                    if (this@LocationPicker.lat != Maps.round(lat) || this@LocationPicker.lon != Maps.round(lon)) return
                    val city = J.str(body, "city")
                    val placeZip = J.str(body, "zip")
                    if (placeZip.isNotEmpty()) zip.setText(placeZip)
                    updateUi(city.ifEmpty { placeZip })
                    if (city.isNotEmpty() || placeZip.isNotEmpty()) onPlace(city, placeZip)
                }

                override fun httpError(response: retrofit2.Response<JsonObject>) = updateUi(null)

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                    // Poloha zůstává nastavená, jen bez názvu místa — toast není potřeba.
                    activity.runOnUiThread { updateUi(null) }
                }
            },
        )
    }

    private fun hasLocationPermission(): Boolean =
        PERMISSIONS.any {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }

    @SuppressLint("MissingPermission") // ověřeno v hasLocationPermission()
    private fun fetchDeviceLocation() {
        if (!hasLocationPermission()) return
        val manager = activity.getSystemService(LocationManager::class.java) ?: return
        val provider = when {
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) {
            status.setText(R.string.location_disabled)
            return
        }
        cancelLocationRequest()
        val signal = CancellationSignal()
        locationRequest = signal
        myLocationButton.isEnabled = false
        status.setText(R.string.location_locating)

        LocationManagerCompat.getCurrentLocation(
            manager,
            provider,
            signal,
            ContextCompat.getMainExecutor(activity),
        ) { location: Location? ->
            if (locationRequest !== signal) return@getCurrentLocation
            finishLocationRequest()
            if (location == null) {
                status.setText(R.string.location_failed)
            } else {
                pick(location.latitude, location.longitude, resolve = true, recenter = true)
            }
        }
        handler.postDelayed({
            if (locationRequest === signal) {
                signal.cancel()
                finishLocationRequest()
                status.setText(R.string.location_timeout)
            }
        }, LOCATION_TIMEOUT_MS)
    }

    private fun finishLocationRequest() {
        locationRequest = null
        handler.removeCallbacksAndMessages(null)
        myLocationButton.isEnabled = true
    }

    private fun cancelLocationRequest() {
        locationRequest?.cancel()
        if (locationRequest != null) finishLocationRequest()
    }

    companion object {
        val PERMISSIONS = arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
        private const val LOCATION_TIMEOUT_MS = 15_000L
        private const val STATE_LAT = "location_picker_lat"
        private const val STATE_LON = "location_picker_lon"
        private const val STATE_LABEL = "location_picker_label"
    }
}
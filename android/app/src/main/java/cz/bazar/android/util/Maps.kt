package cz.bazar.android.util

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import cz.bazar.android.BuildConfig
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import kotlin.math.roundToLong

/**
 * Společné nastavení mapy (osmdroid) — stejný podklad jako web (Leaflet + OpenStreetMap),
 * bez API klíče.
 */
object Maps {

    /** Střed ČR a přiblížení, když inzerát polohu nemá (stejně jako web). */
    val DEFAULT_CENTER = GeoPoint(49.82, 15.47)
    const val DEFAULT_ZOOM = 7.0
    const val POINT_ZOOM = 13.0

    @Volatile
    private var configured = false

    /**
     * Musí proběhnout před vytvořením první MapView (tj. před inflate layoutu s mapou).
     * Pravidla OSM vyžadují vlastní User-Agent; cache dlaždic držíme v cache aplikace,
     * takže nejsou potřeba oprávnění k úložišti.
     */
    fun init(context: Context) {
        if (configured) return
        val app = context.applicationContext
        val config = Configuration.getInstance()
        config.load(app, app.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        config.userAgentValue = "${BuildConfig.APPLICATION_ID}/${BuildConfig.VERSION_NAME}"
        val base = File(app.cacheDir, "osmdroid")
        config.osmdroidBasePath = base
        config.osmdroidTileCache = File(base, "tiles")
        configured = true
    }

    /** Základní vzhled: OSM dlaždice, zoom gesty, bez plovoucích tlačítek +/-. */
    @SuppressLint("ClickableViewAccessibility")
    fun setup(map: MapView) {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.minZoomLevel = 4.0
        map.maxZoomLevel = 19.0
        map.controller.setZoom(DEFAULT_ZOOM)
        map.controller.setCenter(DEFAULT_CENTER)
        // Mapa je uvnitř ScrollView — tah prstem po mapě nemá posouvat celou obrazovku.
        map.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
    }

    /** Ukáže (nebo přesune) jediný špendlík na mapě; vrací ho pro další úpravy. */
    fun showPoint(map: MapView, lat: Double, lon: Double, title: String?, recenter: Boolean): Marker {
        val point = GeoPoint(lat, lon)
        val marker = map.overlays.filterIsInstance<Marker>().firstOrNull() ?: Marker(map).also {
            it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            map.overlays.add(it)
        }
        marker.position = point
        marker.title = title
        if (recenter) {
            if (map.zoomLevelDouble < POINT_ZOOM) map.controller.setZoom(POINT_ZOOM)
            map.controller.animateTo(point)
        }
        map.invalidate()
        return marker
    }

    fun clearPoint(map: MapView) {
        map.overlays.removeAll { it is Marker }
        map.invalidate()
    }

    /** Souřadnice na 4 desetinná místa (~11 m) — stejně jako web. */
    fun round(value: Double): Double = (value * 10_000).roundToLong() / 10_000.0
}

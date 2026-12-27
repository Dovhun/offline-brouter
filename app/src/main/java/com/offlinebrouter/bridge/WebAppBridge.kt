package com.offlinebrouter.bridge

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import com.offlinebrouter.data.MissingTileResolver
import com.offlinebrouter.server.BRouterEngine
import com.offlinebrouter.storage.ExportManager
import com.offlinebrouter.storage.FileStore
import com.offlinebrouter.storage.PmtilesBboxPlanner
import com.offlinebrouter.storage.SegmentManager
import com.offlinebrouter.storage.SegmentTileMath
import org.json.JSONArray
import org.json.JSONObject

/**
 * Strict JS <-> Kotlin boundary exposed to the local WebView as window.AndroidBridge.
 * Validates all parameters before forwarding to native components.
 */
class WebAppBridge(
    private val segmentManager: SegmentManager,
    private val fileStore: FileStore,
    private val bRouterEngine: BRouterEngine,
    private val onOpenDataManager: (lat: Double, lon: Double, bbox: PmtilesBboxPlanner.BBox?) -> Unit,
    private val onOpenExportDialog: (ExportManager.PendingRoute) -> Unit,
    private val onNoRouteToExport: () -> Unit,
    private val onExportError: (String) -> Unit,
    private val onSetNavHudEnabled: (Boolean) -> Unit = {},
    private val onViewportUpdated: (lat: Double, lon: Double, bbox: PmtilesBboxPlanner.BBox?) -> Unit = { _, _, _ -> },
    private val isOnlineProvider: () -> Boolean = { false },
    private val onOpenDataManagerTarget: (
        lat: Double, lon: Double, bbox: PmtilesBboxPlanner.BBox?,
        initialTab: Int, focusRegionId: String?, prefillTileId: String?,
    ) -> Unit = { lat, lon, bbox, _, _, _ -> onOpenDataManager(lat, lon, bbox) },
    private val onDownloadMissingRd5: (List<String>) -> Unit = {},
    private val onCancelMissingRd5: () -> Unit = {},
    private val languageProvider: () -> String = { "en" },
    private val onOpenLanguagePicker: () -> Unit = {},
    private val onWebModalOpen: (Boolean) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun openDataManager(lat: Double, lon: Double) {
        openDataManagerWithBounds(lat, lon, Double.NaN, Double.NaN, Double.NaN, Double.NaN)
    }

    @JavascriptInterface
    fun openDataManagerWithBounds(
        lat: Double, lon: Double, west: Double, south: Double, east: Double, north: Double,
    ) {
        openDataManagerForTarget(lat, lon, west, south, east, north, 0, "", "")
    }

    @JavascriptInterface
    fun openDataManagerForTarget(
        lat: Double, lon: Double, west: Double, south: Double, east: Double, north: Double,
        initialTab: Int, focusRegionId: String?, prefillTileId: String?,
    ) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        val bbox = parseValidBbox(west, south, east, north)
        val tab = initialTab.coerceIn(0, 2)
        val cleanRegion = focusRegionId?.trim()?.take(64)?.ifEmpty { null }
        val cleanTile = prefillTileId?.trim()?.let { SegmentTileMath.normalizeUserInput(it)?.removeSuffix(".rd5") }
        onViewportUpdated(lat, lon, bbox)
        mainHandler.post { onOpenDataManagerTarget(lat, lon, bbox, tab, cleanRegion, cleanTile) }
    }

    @JavascriptInterface
    fun isOnline(): Boolean = isOnlineProvider()

    @JavascriptInterface
    fun getAppLanguage(): String = languageProvider()

    @JavascriptInterface
    fun openLanguagePicker() {
        mainHandler.post { onOpenLanguagePicker() }
    }

    @JavascriptInterface
    fun setWebModalOpen(open: Boolean) {
        mainHandler.post { onWebModalOpen(open) }
    }

    @JavascriptInterface
    fun resolveMissingTile(errorMsg: String?, pointsStr: String?, centerLat: Double, centerLon: Double): String {
        val points = MissingTileResolver.parsePointsParam(pointsStr)
        val lat = centerLat.takeIf { it.isFinite() && it in -90.0..90.0 }
        val lon = centerLon.takeIf { it.isFinite() && it in -180.0..180.0 }
        val installed = segmentManager.listInstalledSegments().map { it.name }.toSet()
        val res = MissingTileResolver.resolve(errorMsg, points, lat, lon, installed) ?: return ""
        return MissingTileResolver.toJson(res)
    }

    @JavascriptInterface
    fun downloadMissingRd5(tilesJson: String?) {
        val tiles = MissingTileResolver.parseAndValidateTileList(tilesJson)
        mainHandler.post { onDownloadMissingRd5(tiles) }
    }

    @JavascriptInterface
    fun cancelMissingRd5Download() {
        mainHandler.post { onCancelMissingRd5() }
    }

    @JavascriptInterface
    fun updateViewport(lat: Double, lon: Double, west: Double, south: Double, east: Double, north: Double) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        onViewportUpdated(lat, lon, parseValidBbox(west, south, east, north))
    }

    private fun parseValidBbox(west: Double, south: Double, east: Double, north: Double): PmtilesBboxPlanner.BBox? =
        if (west.isFinite() && south.isFinite() && east.isFinite() && north.isFinite() &&
            west < east && south < north &&
            west >= -180.0 && east <= 180.0 && south >= -90.0 && north <= 90.0
        ) {
            PmtilesBboxPlanner.BBox(west, south, east, north)
        } else {
            null
        }

    @JavascriptInterface
    fun openExportDialog(name: String?, profile: String?, geoJson: String?, gpx: String?) {
        mainHandler.post {
            try {
                val cleanGeo = geoJson?.takeIf { it.isNotBlank() && it.length <= MAX_ROUTE_CHARS }
                    ?: bRouterEngine.lastGeoJsonRoute?.geoJson
                if (cleanGeo == null) {
                    onNoRouteToExport()
                    return@post
                }
                val cleanGpx = gpx?.takeIf { it.length <= MAX_ROUTE_CHARS }.orEmpty()
                val cached = bRouterEngine.lastGeoJsonRoute
                val cleanName = name?.trim()?.take(80)?.ifBlank { null } ?: cached?.trackName.orEmpty()
                val cleanProfile = profile?.trim()?.take(64)?.ifBlank { null } ?: cached?.profile.orEmpty()
                onOpenExportDialog(ExportManager.PendingRoute(cleanName, cleanProfile, cleanGeo, cleanGpx))
            } catch (t: Throwable) {
                onExportError(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    @JavascriptInterface
    fun openExportSheet(name: String?, profile: String?, geoJson: String?, gpx: String?) {
        openExportDialog(name, profile, geoJson, gpx)
    }

    @JavascriptInterface
    fun clearCachedRoute() {
        bRouterEngine.clearLastGeoJsonRoute()
    }

    @JavascriptInterface
    fun setNavHudEnabled(enabled: Boolean) {
        mainHandler.post { onSetNavHudEnabled(enabled) }
    }

    @JavascriptInterface
    fun notifyNoRouteToExport() {
        mainHandler.post { onNoRouteToExport() }
    }

    @JavascriptInterface
    fun reportJsError(message: String?) {
        val text = message?.trim()?.take(200).orEmpty().ifBlank { "Unknown JS error" }
        Log.e(JS_LOG_TAG, "JS bridge error: $text")
        mainHandler.post { onExportError(text) }
    }

    @JavascriptInterface
    fun getInstalledSegmentsJson(): String = JSONArray().apply {
        for (segment in segmentManager.listInstalledSegments()) put(segment.name)
    }.toString()

    @JavascriptInterface
    fun getProfilesJson(): String = JSONArray().apply {
        for (profile in fileStore.listProfiles()) put(profile.name)
    }.toString()

    @JavascriptInterface
    fun getLayerStatusJson(): String = JSONObject().apply {
        put("base", fileStore.hasAnyBaseMap())
        put("contours", fileStore.getTileSlotStatus(FileStore.TileSlot.CONTOURS) != null)
    }.toString()

    @JavascriptInterface
    fun getSuggestedTile(lat: Double, lon: Double): String {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return ""
        return SegmentTileMath.tileNameFor(lat, lon)
    }

    companion object {
        private const val MAX_ROUTE_CHARS = 12_000_000
        private const val JS_LOG_TAG = "WebViewJS"
    }
}

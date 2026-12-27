package com.offlinebrouter.nav

import com.offlinebrouter.fit.GeoJsonRouteParser
import com.offlinebrouter.server.BRouterEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Offloads GeoJSON route parsing to Dispatchers.Default and caches RouteProgressMath snapshots
 * by (route, lat, lon) so 7 Hz compass ticks avoid main-thread parsing and projection work.
 */
internal class AsyncRouteCache(
    private val bRouterEngine: BRouterEngine,
    private val scope: CoroutineScope,
    private val onRouteReady: () -> Unit,
) {
    private val progressCache = RouteProgressMath.ProgressCache()
    @Volatile
    private var cachedGeoJson: String? = null
    @Volatile
    private var cachedParsedRoute: GeoJsonRouteParser.ParsedRoute? = null
    private var parseJob: Job? = null

    fun reset() {
        parseJob?.cancel()
        parseJob = null
        cachedGeoJson = null
        cachedParsedRoute = null
        progressCache.reset()
    }

    fun computeProgress(lat: Double, lon: Double): RouteProgressMath.ProgressSnapshot? {
        val route = resolveRouteAsync()
        return progressCache.getOrCompute(route, lat, lon)
    }

    private fun resolveRouteAsync(): GeoJsonRouteParser.ParsedRoute? {
        val geo = bRouterEngine.lastGeoJsonRoute?.geoJson
        if (geo == null) {
            parseJob?.cancel()
            parseJob = null
            cachedGeoJson = null
            cachedParsedRoute = null
            progressCache.reset()
            return null
        }
        if (geo !== cachedGeoJson) {
            cachedGeoJson = geo
            cachedParsedRoute = null
            progressCache.reset()
            parseJob?.cancel()
            parseJob = scope.launch {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { GeoJsonRouteParser.parse(geo) }.getOrNull()
                }
                if (isActive && cachedGeoJson === geo) {
                    cachedParsedRoute = parsed
                    onRouteReady()
                }
            }
        }
        return cachedParsedRoute
    }
}

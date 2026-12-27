package com.offlinebrouter.data

import com.offlinebrouter.data.UkraineRegionsCatalog.RegionSpec
import com.offlinebrouter.storage.PmtilesBboxPlanner
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.PmtilesExtractor
import com.offlinebrouter.storage.SegmentManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * Orchestrates combined z15 PMTiles + BRouter .rd5 downloads and updates for single regions,
 * custom viewports, and deduplicated "Update All" batches with atomic .tmp swaps.
 */
class CombinedRegionDownloader(
    private val segmentManager: SegmentManager,
    private val regionStorage: RegionStorage,
    private val extractor: PmtilesExtractor,
) {
    data class Progress(
        val headline: String,
        val detail: String,
        val percent: Int?,
    )

    data class OpResult(
        val summary: String,
        val mapsChanged: Boolean,
    )

    @Volatile
    private var cachedProtomapsUrl: String? = null

    suspend fun resolveProtomapsUrl(overrideUrl: String? = null): String {
        val clean = overrideUrl?.trim().orEmpty()
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        cachedProtomapsUrl?.let { return it }
        val discovered = withContext(Dispatchers.IO) { PmtilesBboxPlanner.resolveLatestProtomapsUrl() }
            ?: throw IOException("Cannot reach build.protomaps.com — check internet or set URL in Advanced")
        cachedProtomapsUrl = discovered
        return discovered
    }

    suspend fun installOrUpdateRegion(
        region: RegionSpec,
        forceUpdate: Boolean,
        sourceUrlOverride: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val verb = if (forceUpdate) "Updating" else "Downloading"
        val requiredTiles = UkraineRegionsCatalog.requiredRd5Tiles(region.bbox)
        val tilesToFetch = if (forceUpdate) requiredTiles else requiredTiles.filter { !segmentManager.isInstalled(it) }

        downloadRoutingTiles(tilesToFetch, verb, isCancelled, onProgress)

        checkCancelled(isCancelled)
        onProgress(Progress("$verb map: ${region.nameUk}", "Resolving latest Protomaps build…", null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        val outFile = regionStorage.regionFile(region.id)
        val res = extractRegionMap(sourceUrl, region.bbox, outFile, "$verb map: ${region.nameUk}", isCancelled, onProgress)
        OpResult(
            summary = "${region.nameUk}: ${RegionStorage.formatBytes(res.sizeBytes)} (z15) • ${requiredTiles.size} routing tile(s)",
            mapsChanged = true,
        )
    }

    suspend fun installViewport(
        bbox: BBox,
        sourceUrlOverride: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val requiredTiles = UkraineRegionsCatalog.requiredRd5Tiles(bbox)
        val missingTiles = requiredTiles.filter { !segmentManager.isInstalled(it) }
        downloadRoutingTiles(missingTiles, "Downloading", isCancelled, onProgress, ignoreNotFound = true)

        checkCancelled(isCancelled)
        onProgress(Progress("Downloading viewport map", "Resolving latest Protomaps build…", null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        val outFile = regionStorage.regionFile(UkraineRegionsCatalog.CUSTOM_VIEWPORT_ID)
        val res = extractRegionMap(sourceUrl, bbox, outFile, "Downloading viewport map", isCancelled, onProgress)
        OpResult(
            summary = "Viewport saved: ${RegionStorage.formatBytes(res.sizeBytes)} (z15) • routing ready",
            mapsChanged = true,
        )
    }

    suspend fun updateAllInstalledRegions(
        sourceUrlOverride: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val installed = regionStorage.listInstalledRegions()
        if (installed.isEmpty()) return@withContext OpResult("No installed regions to update", mapsChanged = false)

        val catalogIds = installed.mapNotNull { r -> UkraineRegionsCatalog.findById(r.regionId)?.id }
        val uniqueTiles = LinkedHashSet(UkraineRegionsCatalog.uniqueRequiredRd5Tiles(catalogIds))
        for (r in installed) {
            if (UkraineRegionsCatalog.findById(r.regionId) == null && r.bbox != null) {
                uniqueTiles.addAll(UkraineRegionsCatalog.requiredRd5Tiles(r.bbox))
            }
        }
        val tileList = uniqueTiles.sorted()
        downloadRoutingTiles(tileList, "Updating", isCancelled, onProgress, ignoreNotFound = true)

        checkCancelled(isCancelled)
        onProgress(Progress("Updating maps", "Resolving latest Protomaps build…", null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        var updatedMaps = 0
        for ((idx, item) in installed.withIndex()) {
            checkCancelled(isCancelled)
            val spec = UkraineRegionsCatalog.findById(item.regionId)
            val bbox = spec?.bbox ?: item.bbox ?: continue
            val label = spec?.nameUk ?: VIEWPORT_LABEL
            val headline = "Updating maps ${idx + 1}/${installed.size}: $label"
            extractRegionMap(sourceUrl, bbox, regionStorage.regionFile(item.regionId), headline, isCancelled, onProgress)
            updatedMaps++
        }

        OpResult(
            summary = "Updated $updatedMaps region(s) & ${tileList.size} routing tile(s)",
            mapsChanged = updatedMaps > 0,
        )
    }

    suspend fun downloadSingleSegment(
        tileName: String,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        downloadRoutingTiles(listOf(tileName), "Downloading", isCancelled, onProgress)
        val size = segmentManager.listInstalledSegments().firstOrNull { it.name == tileName }?.sizeBytes ?: 0L
        OpResult("Downloaded $tileName (${RegionStorage.formatBytes(size)})", mapsChanged = false)
    }

    private suspend fun downloadRoutingTiles(
        tiles: List<String>,
        verb: String,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
        ignoreNotFound: Boolean = false,
    ) {
        if (tiles.isEmpty()) return
        for ((idx, tile) in tiles.withIndex()) {
            checkCancelled(isCancelled)
            val headline = "$verb routing ${idx + 1}/${tiles.size}: $tile"
            onProgress(Progress(headline, "Connecting to brouter.de…", null))
            val result = segmentManager.downloadSegment(tile) { downloaded, total ->
                val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else null
                val detail = if (pct != null) {
                    "$pct% (${RegionStorage.formatBytes(downloaded)} / ${RegionStorage.formatBytes(total)})"
                } else {
                    RegionStorage.formatBytes(downloaded)
                }
                onProgress(Progress(headline, detail, pct))
            }
            result.onFailure { err ->
                if (err is CancellationException) throw err
                val isOcean404 = ignoreNotFound && err.message?.contains("not found", ignoreCase = true) == true
                if (!isOcean404) throw IOException("Routing tile $tile failed: ${err.message}", err)
            }
        }
    }

    private suspend fun extractRegionMap(
        sourceUrl: String,
        bbox: BBox,
        outFile: java.io.File,
        headline: String,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): PmtilesExtractor.ExtractResult {
        checkCancelled(isCancelled)
        return extractor.extract(
            sourceUrl = sourceUrl,
            bbox = bbox,
            maxZoom = ALWAYS_MAX_ZOOM,
            outputFile = outFile,
            isCancelled = isCancelled,
            onProgress = { p ->
                val pct = if (p.totalBytes > 0L) ((p.downloadedBytes * 100L) / p.totalBytes).toInt().coerceIn(0, 100) else null
                val detail = if (pct != null) {
                    String.format(
                        Locale.US, "%d%% (%s / %s)",
                        pct, RegionStorage.formatBytes(p.downloadedBytes), RegionStorage.formatBytes(p.totalBytes),
                    )
                } else {
                    p.phase
                }
                onProgress(Progress(headline, detail, pct))
            },
        )
    }

    private suspend fun checkCancelled(isCancelled: () -> Boolean) {
        currentCoroutineContext().ensureActive()
        if (isCancelled()) throw CancellationException("Cancelled")
    }

    companion object {
        const val ALWAYS_MAX_ZOOM = 15
        const val VIEWPORT_LABEL = "Область карти / Viewport"
    }
}

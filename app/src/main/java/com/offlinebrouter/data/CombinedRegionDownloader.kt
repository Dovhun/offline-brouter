package com.offlinebrouter.data

import android.content.Context
import com.offlinebrouter.AppLocaleManager
import com.offlinebrouter.R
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
    private val appContext: Context,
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
    fun peekCachedProtomapsUrl(): String? = cachedProtomapsUrl

    private fun lctx(): Context = AppLocaleManager.localizedContext(appContext)
    private fun lang(): String = AppLocaleManager.effectiveLanguage(appContext)

    suspend fun resolveProtomapsUrl(overrideUrl: String? = null): String {
        val clean = overrideUrl?.trim().orEmpty()
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        cachedProtomapsUrl?.let { return it }
        val discovered = withContext(Dispatchers.IO) { PmtilesBboxPlanner.resolveLatestProtomapsUrl() }
            ?: throw IOException(lctx().getString(R.string.dl_protomaps_unreachable))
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
        val ctx = lctx()
        val regionName = region.displayName(lang())
        val requiredTiles = UkraineRegionsCatalog.requiredRd5Tiles(region.bbox)
        val tilesToFetch = if (forceUpdate) requiredTiles else requiredTiles.filter { !segmentManager.isInstalled(it) }

        downloadRoutingTiles(ctx, tilesToFetch, forceUpdate, isCancelled, onProgress)

        checkCancelled(isCancelled)
        val mapHeadline = ctx.getString(
            if (forceUpdate) R.string.dl_headline_map_updating else R.string.dl_headline_map_downloading,
            regionName,
        )
        onProgress(Progress(mapHeadline, ctx.getString(R.string.dl_resolving_protomaps), null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        val outFile = regionStorage.regionFile(region.id)
        val res = extractRegionMap(sourceUrl, region.bbox, outFile, mapHeadline, isCancelled, onProgress)
        OpResult(
            summary = ctx.getString(R.string.dl_summary_region, regionName, RegionStorage.formatBytes(res.sizeBytes), requiredTiles.size),
            mapsChanged = true,
        )
    }

    suspend fun installViewport(
        bbox: BBox,
        sourceUrlOverride: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val ctx = lctx()
        val requiredTiles = UkraineRegionsCatalog.requiredRd5Tiles(bbox)
        val missingTiles = requiredTiles.filter { !segmentManager.isInstalled(it) }
        downloadRoutingTiles(ctx, missingTiles, isUpdate = false, isCancelled, onProgress, ignoreNotFound = true)

        checkCancelled(isCancelled)
        val mapHeadline = ctx.getString(R.string.dl_headline_viewport_map)
        onProgress(Progress(mapHeadline, ctx.getString(R.string.dl_resolving_protomaps), null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        val outFile = regionStorage.regionFile(UkraineRegionsCatalog.CUSTOM_VIEWPORT_ID)
        val res = extractRegionMap(sourceUrl, bbox, outFile, mapHeadline, isCancelled, onProgress)
        OpResult(
            summary = ctx.getString(R.string.dl_summary_viewport, RegionStorage.formatBytes(res.sizeBytes)),
            mapsChanged = true,
        )
    }

    suspend fun updateAllInstalledRegions(
        sourceUrlOverride: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val ctx = lctx()
        val currentLang = lang()
        val installed = RegionCoverageResolver.regionsToUpdate(regionStorage.listInstalledRegions())
        if (installed.isEmpty()) return@withContext OpResult(ctx.getString(R.string.dl_summary_no_regions), mapsChanged = false)

        val catalogIds = installed.mapNotNull { r -> UkraineRegionsCatalog.findById(r.regionId)?.id }
        val uniqueTiles = LinkedHashSet(UkraineRegionsCatalog.uniqueRequiredRd5Tiles(catalogIds))
        for (r in installed) {
            if (UkraineRegionsCatalog.findById(r.regionId) == null && r.bbox != null) {
                uniqueTiles.addAll(UkraineRegionsCatalog.requiredRd5Tiles(r.bbox))
            }
        }
        val tileList = uniqueTiles.sorted()
        downloadRoutingTiles(ctx, tileList, isUpdate = true, isCancelled, onProgress, ignoreNotFound = true)

        checkCancelled(isCancelled)
        onProgress(Progress(ctx.getString(R.string.dl_headline_updating_maps), ctx.getString(R.string.dl_resolving_protomaps), null))
        val sourceUrl = resolveProtomapsUrl(sourceUrlOverride)

        var updatedMaps = 0
        for ((idx, item) in installed.withIndex()) {
            checkCancelled(isCancelled)
            val spec = UkraineRegionsCatalog.findById(item.regionId)
            val bbox = spec?.bbox ?: item.bbox ?: continue
            val label = spec?.displayName(currentLang) ?: ctx.getString(R.string.regions_custom_viewport_label)
            val headline = ctx.getString(R.string.dl_headline_updating_maps_item, idx + 1, installed.size, label)
            extractRegionMap(sourceUrl, bbox, regionStorage.regionFile(item.regionId), headline, isCancelled, onProgress)
            updatedMaps++
        }

        OpResult(
            summary = ctx.getString(R.string.dl_summary_updated_all, updatedMaps, tileList.size),
            mapsChanged = updatedMaps > 0,
        )
    }

    suspend fun downloadSingleSegment(
        tileName: String,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = downloadSegments(listOf(tileName), isCancelled, onProgress)

    suspend fun downloadSegments(
        tileNames: List<String>,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): OpResult = withContext(Dispatchers.IO) {
        val ctx = lctx()
        val distinct = tileNames.distinct()
        require(distinct.isNotEmpty()) { "No valid routing tiles specified" }
        downloadRoutingTiles(ctx, distinct, isUpdate = false, isCancelled, onProgress)
        val installed = segmentManager.listInstalledSegments().associateBy { it.name }
        val totalBytes = distinct.sumOf { installed[it]?.sizeBytes ?: 0L }
        val sizeStr = RegionStorage.formatBytes(totalBytes)
        val summary = if (distinct.size == 1) {
            ctx.getString(R.string.download_complete, distinct[0], sizeStr)
        } else {
            ctx.getString(R.string.dl_summary_multi_segments, distinct.size, sizeStr)
        }
        OpResult(summary, mapsChanged = false)
    }

    private suspend fun downloadRoutingTiles(
        ctx: Context,
        tiles: List<String>,
        isUpdate: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
        ignoreNotFound: Boolean = false,
    ) {
        if (tiles.isEmpty()) return
        val headlineRes = if (isUpdate) R.string.dl_headline_routing_updating else R.string.dl_headline_routing_downloading
        val connecting = ctx.getString(R.string.download_starting)
        for ((idx, tile) in tiles.withIndex()) {
            checkCancelled(isCancelled)
            val headline = ctx.getString(headlineRes, idx + 1, tiles.size, tile)
            onProgress(Progress(headline, connecting, null))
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
                if (!isOcean404) throw IOException(ctx.getString(R.string.dl_routing_tile_failed_fmt, tile, err.message ?: ""), err)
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

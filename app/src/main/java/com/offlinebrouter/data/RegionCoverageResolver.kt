package com.offlinebrouter.data

import com.offlinebrouter.data.UkraineRegionsCatalog.RegionSpec
import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox

/**
 * Pure-JVM region coverage resolution: detects when an installed superset archive
 * (such as Full Ukraine) fully contains another region's bounding box, flags duplicates
 * for safe cleanup / Update All exclusion, and computes accurate disk-usage summaries.
 */
object RegionCoverageResolver {

    data class InstalledArchiveInfo(
        val regionId: String,
        val sizeBytes: Long,
        val bbox: BBox?,
        val maxZoom: Int = DEFAULT_MAX_ZOOM,
    )

    data class CoverageStatus(
        val directInstalled: InstalledArchiveInfo?,
        val coveredBy: InstalledArchiveInfo?,
    ) {
        val isMapAvailable: Boolean get() = directInstalled != null || coveredBy != null
        val isCoveredOnly: Boolean get() = directInstalled == null && coveredBy != null
        val isDuplicate: Boolean get() = directInstalled != null && coveredBy != null
    }

    data class InstalledSummary(
        val totalCount: Int,
        val primaryCount: Int,
        val duplicateCount: Int,
        val totalBytes: Long,
        val duplicateBytes: Long,
        val primaryRegions: List<InstalledArchiveInfo>,
        val duplicateRegions: List<InstalledArchiveInfo>,
    )

    data class CurrentAreaAction(
        val targetRegion: RegionSpec,
        val forceUpdate: Boolean,
        val coverage: CoverageStatus,
    )

    fun fromInstalledRegions(regions: List<RegionStorage.InstalledRegion>): List<InstalledArchiveInfo> =
        regions.map { InstalledArchiveInfo(it.regionId, it.sizeBytes, it.bbox, it.maxZoom) }

    /**
     * True when [outer] completely contains [inner] (inclusive bounds match
     * PmtilesBboxPlanner.bboxTileIds's inclusive tile range math).
     */
    fun bboxContains(outer: BBox, inner: BBox): Boolean =
        outer.west <= inner.west && outer.south <= inner.south &&
            outer.east >= inner.east && outer.north >= inner.north

    /**
     * Finds the best installed archive (excluding [targetRegionId]) whose actual [InstalledArchiveInfo.bbox]
     * fully contains [targetBbox] at zoom >= [minMaxZoom]. Prefers Full Ukraine, then other presets,
     * then the largest covering bbox.
     */
    fun findCoveringRegion(
        targetRegionId: String,
        targetBbox: BBox,
        installed: List<InstalledArchiveInfo>,
        minMaxZoom: Int = 0,
    ): InstalledArchiveInfo? = installed
        .asSequence()
        .filter { cand ->
            cand.regionId != targetRegionId &&
                cand.bbox != null &&
                cand.maxZoom >= minMaxZoom &&
                bboxContains(cand.bbox, targetBbox)
        }
        .sortedWith(
            compareByDescending<InstalledArchiveInfo> { it.regionId == FULL_UKRAINE_ID }
                .thenByDescending { UkraineRegionsCatalog.findById(it.regionId)?.isPreset == true }
                .thenByDescending { it.bbox?.let(::bboxArea) ?: 0.0 }
                .thenBy { it.regionId },
        )
        .firstOrNull()

    fun resolveRegion(
        regionId: String,
        regionBbox: BBox,
        installed: List<InstalledArchiveInfo>,
    ): CoverageStatus {
        val direct = installed.firstOrNull { it.regionId == regionId }
        val targetBbox = direct?.bbox ?: regionBbox
        val minZoom = direct?.maxZoom ?: 0
        val coveredBy = findCoveringRegion(regionId, targetBbox, installed, minZoom)
        return CoverageStatus(directInstalled = direct, coveredBy = coveredBy)
    }

    /**
     * Splits [installed] into primary (non-redundant) and duplicate (fully covered by another
     * installed archive of equal or higher zoom) regions while preserving exact disk totals.
     */
    fun summarize(installed: List<InstalledArchiveInfo>): InstalledSummary {
        val primary = ArrayList<InstalledArchiveInfo>()
        val duplicates = ArrayList<InstalledArchiveInfo>()
        for (item in installed) {
            val bbox = item.bbox ?: UkraineRegionsCatalog.findById(item.regionId)?.bbox
            val covering = bbox?.let { findCoveringRegion(item.regionId, it, installed, item.maxZoom) }
            if (covering != null) duplicates.add(item) else primary.add(item)
        }
        return InstalledSummary(
            totalCount = installed.size,
            primaryCount = primary.size,
            duplicateCount = duplicates.size,
            totalBytes = installed.sumOf { it.sizeBytes },
            duplicateBytes = duplicates.sumOf { it.sizeBytes },
            primaryRegions = primary,
            duplicateRegions = duplicates,
        )
    }

    /** Returns only primary (non-duplicate) regions for Update All so redundant archives are skipped. */
    fun regionsToUpdate(installed: List<RegionStorage.InstalledRegion>): List<RegionStorage.InstalledRegion> {
        val primaryIds = summarize(fromInstalledRegions(installed)).primaryRegions.map { it.regionId }.toSet()
        return installed.filter { it.regionId in primaryIds }
    }

    /**
     * Resolves the Current Map Center primary action: when a superset (e.g. Full Ukraine) covers [area],
     * targets updating that superset instead of re-downloading or updating a redundant oblast.
     */
    fun resolveCurrentAreaAction(
        area: RegionSpec,
        installed: List<InstalledArchiveInfo>,
    ): CurrentAreaAction {
        val coverage = resolveRegion(area.id, area.bbox, installed)
        val coveringSpec = coverage.coveredBy?.let { UkraineRegionsCatalog.findById(it.regionId) }
        return if (coveringSpec != null) {
            CurrentAreaAction(targetRegion = coveringSpec, forceUpdate = true, coverage = coverage)
        } else {
            CurrentAreaAction(targetRegion = area, forceUpdate = coverage.directInstalled != null, coverage = coverage)
        }
    }

    private fun bboxArea(b: BBox): Double = (b.east - b.west) * (b.north - b.south)

    const val FULL_UKRAINE_ID = "ua_all"
    private const val DEFAULT_MAX_ZOOM = 15
}

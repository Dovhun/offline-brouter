package com.offlinebrouter.data

import com.offlinebrouter.storage.PmtilesBboxPlanner.BBox
import com.offlinebrouter.storage.SegmentTileMath

/**
 * Pure-JVM catalog of all 24 Ukrainian Oblasts + AR Crimea plus curated regional presets,
 * with BRouter 5x5 .rd5 tile mapping, deduplication, point lookup, and orphan cleanup math.
 */
object UkraineRegionsCatalog {

    const val CUSTOM_VIEWPORT_ID = "custom_viewport"

    data class RegionSpec(
        val id: String,
        val nameUk: String,
        val nameEn: String,
        val bbox: BBox,
        val isPreset: Boolean = false,
        val anchorLat: Double = (bbox.south + bbox.north) / 2.0,
        val anchorLon: Double = (bbox.west + bbox.east) / 2.0,
    ) {
        fun displayName(language: String): String = if (language == "uk") nameUk else nameEn
    }

    val PRESETS: List<RegionSpec> = listOf(
        RegionSpec(
            id = "ua_carpathians",
            nameUk = "Карпати (Захід)",
            nameEn = "Carpathians (West)",
            bbox = BBox(22.09, 47.68, 27.60, 50.65),
            isPreset = true,
        ),
        RegionSpec(
            id = "ua_all",
            nameUk = "Вся Україна",
            nameEn = "Full Ukraine",
            bbox = BBox(22.09, 44.33, 40.28, 52.43),
            isPreset = true,
        ),
    )

    /** All 24 Ukrainian Oblasts + AR Crimea, padded by ~0.05 deg so border roads never clip. */
    val OBLASTS: List<RegionSpec> = listOf(
        RegionSpec("ua_vinnytsia", "Вінницька область", "Vinnytsia Oblast", BBox(27.32, 48.05, 30.05, 49.94), false, 49.23, 28.47),
        RegionSpec("ua_volyn", "Волинська область", "Volyn Oblast", BBox(23.56, 50.28, 26.07, 51.98), false, 50.75, 25.33),
        RegionSpec("ua_dnipro", "Дніпропетровська область", "Dnipropetrovsk Oblast", BBox(32.95, 47.41, 36.98, 49.23), false, 48.46, 35.05),
        RegionSpec("ua_donetsk", "Донецька область", "Donetsk Oblast", BBox(36.48, 46.80, 39.13, 49.26), false, 48.02, 37.80),
        RegionSpec("ua_zhytomyr", "Житомирська область", "Zhytomyr Oblast", BBox(27.15, 49.55, 29.75, 51.72), false, 50.25, 28.66),
        RegionSpec("ua_zakarpattia", "Закарпатська область", "Zakarpattia Oblast", BBox(22.09, 47.85, 24.68, 49.15), false, 48.45, 23.25),
        RegionSpec("ua_zaporizhzhia", "Запорізька область", "Zaporizhzhia Oblast", BBox(34.12, 46.15, 37.30, 48.18), false, 47.84, 35.14),
        RegionSpec("ua_ivano_frankivsk", "Івано-Франківська область", "Ivano-Frankivsk Oblast", BBox(23.50, 47.68, 25.67, 49.60), false, 48.92, 24.71),
        RegionSpec("ua_kyiv", "Київська область", "Kyiv Oblast", BBox(29.22, 49.13, 32.22, 51.58), false, 50.45, 30.52),
        RegionSpec("ua_kirovohrad", "Кіровоградська область", "Kirovohrad Oblast", BBox(29.70, 47.70, 33.98, 49.25), false, 48.51, 32.26),
        RegionSpec("ua_luhansk", "Луганська область", "Luhansk Oblast", BBox(37.78, 47.77, 40.28, 50.14), false, 48.57, 39.31),
        RegionSpec("ua_lviv", "Львівська область", "Lviv Oblast", BBox(22.59, 48.67, 25.48, 50.65), false, 49.84, 24.03),
        RegionSpec("ua_mykolaiv", "Миколаївська область", "Mykolaiv Oblast", BBox(30.15, 46.45, 33.25, 48.29), false, 46.97, 31.99),
        RegionSpec("ua_odesa", "Одеська область", "Odesa Oblast", BBox(28.15, 45.16, 31.38, 48.28), false, 46.48, 30.72),
        RegionSpec("ua_poltava", "Полтавська область", "Poltava Oblast", BBox(32.02, 48.70, 35.53, 50.61), false, 49.59, 34.55),
        RegionSpec("ua_rivne", "Рівненська область", "Rivne Oblast", BBox(25.05, 50.00, 27.76, 52.00), false, 50.62, 26.25),
        RegionSpec("ua_sumy", "Сумська область", "Sumy Oblast", BBox(32.90, 50.10, 35.72, 52.43), false, 50.91, 34.80),
        RegionSpec("ua_ternopil", "Тернопільська область", "Ternopil Oblast", BBox(24.67, 48.47, 26.46, 50.28), false, 49.55, 25.59),
        RegionSpec("ua_kharkiv", "Харківська область", "Kharkiv Oblast", BBox(34.80, 48.50, 38.12, 50.52), false, 49.99, 36.23),
        RegionSpec("ua_kherson", "Херсонська область", "Kherson Oblast", BBox(31.45, 45.72, 35.37, 47.62), false, 46.64, 32.62),
        RegionSpec("ua_khmelnytskyi", "Хмельницька область", "Khmelnytskyi Oblast", BBox(26.10, 48.40, 27.96, 50.64), false, 49.42, 26.99),
        RegionSpec("ua_cherkasy", "Черкаська область", "Cherkasy Oblast", BBox(29.55, 48.40, 32.92, 50.27), false, 49.44, 32.06),
        RegionSpec("ua_chernivtsi", "Чернівецька область", "Chernivtsi Oblast", BBox(24.85, 47.70, 27.55, 48.72), false, 48.29, 25.94),
        RegionSpec("ua_chernihiv", "Чернігівська область", "Chernihiv Oblast", BBox(30.40, 50.32, 33.63, 52.43), false, 51.50, 31.29),
        RegionSpec("ua_crimea", "АР Крим", "AR Crimea", BBox(32.44, 44.33, 36.70, 46.28), false, 44.95, 34.10),
    )

    val ALL_REGIONS: List<RegionSpec> = PRESETS + OBLASTS

    private val BY_ID: Map<String, RegionSpec> = ALL_REGIONS.associateBy { it.id }

    fun findById(id: String): RegionSpec? = BY_ID[id]

    fun requiredRd5Tiles(bbox: BBox): List<String> =
        SegmentTileMath.tilesForBounds(bbox.south, bbox.west, bbox.north, bbox.east).sorted()

    fun uniqueRequiredRd5Tiles(regionIds: Collection<String>): List<String> {
        val tiles = LinkedHashSet<String>()
        for (id in regionIds) {
            val spec = BY_ID[id] ?: continue
            tiles.addAll(requiredRd5Tiles(spec.bbox))
        }
        return tiles.sorted()
    }

    /**
     * Resolves the Ukrainian oblast under (lat, lon) via ray-casting point-in-polygon
     * (with tight seam-only snapping), returning null outside Ukraine.
     */
    fun findRegionForPoint(lat: Double, lon: Double): RegionSpec? {
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in 44.33..52.43 || lon !in 22.09..40.28) return null
        val matchedId = UkraineOblastPolygons.findContainingOblastId(lat, lon) ?: return null
        return BY_ID[matchedId]
    }

    /**
     * Identifies installed .rd5 tiles required by [deletedRegionId] (or [deletedBbox]) that are no
     * longer needed by any remaining installed region. Never touches unrelated manual .rd5 tiles.
     */
    fun orphanedRd5TilesAfterDeleting(
        deletedRegionId: String,
        remainingInstalledRegionIds: Collection<String>,
        allInstalledRd5Files: Collection<String>,
        deletedBbox: BBox? = null,
        remainingExtraBboxes: Collection<BBox> = emptyList(),
    ): List<String> {
        val targetBbox = BY_ID[deletedRegionId]?.bbox ?: deletedBbox ?: return emptyList()
        val deletedTiles = requiredRd5Tiles(targetBbox).toSet()
        val stillNeeded = HashSet(uniqueRequiredRd5Tiles(remainingInstalledRegionIds))
        for (extra in remainingExtraBboxes) stillNeeded.addAll(requiredRd5Tiles(extra))
        val installedSet = allInstalledRd5Files.toSet()
        return (deletedTiles - stillNeeded).intersect(installedSet).sorted()
    }

    fun search(query: String): List<RegionSpec> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ALL_REGIONS
        return ALL_REGIONS.filter {
            it.nameUk.lowercase().contains(q) || it.nameEn.lowercase().contains(q)
        }
    }
}

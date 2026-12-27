package com.offlinebrouter.data

import com.offlinebrouter.data.UkraineRegionsCatalog.RegionSpec
import com.offlinebrouter.storage.SegmentTileMath

/**
 * Pure-JVM parser for BRouter missing-datafile errors ("datafile E30_N45.rd5 not found"),
 * multi-tile route bbox detector (capped conservatively), and Ukrainian oblast resolver
 * using UkraineRegionsCatalog and SegmentTileMath as single sources of truth.
 */
object MissingTileResolver {

    const val MAX_AUTO_TILES = 4

    private val MISSING_DATAFILE_REGEX = Regex(
        """datafile\s+([EW]\d+_[NS]\d+)\.rd5\s+not\s+found""",
        RegexOption.IGNORE_CASE,
    )

    data class Resolution(
        val tileId: String,
        val tileFileName: String,
        val missingTileIds: List<String>,
        val missingTileFiles: List<String>,
        val cappedAdditionalCount: Int,
        val suggestedOblasts: List<RegionSpec>,
        val primaryOblast: RegionSpec?,
        val isUkraineTile: Boolean,
    )

    /**
     * Extracts and validates the canonical uppercase tile ID (e.g. "E30_N45") from a BRouter
     * missing-datafile error message, or returns null for non-matching / malformed messages.
     */
    fun parseMissingTile(errorMessage: String?): String? {
        if (errorMessage.isNullOrBlank()) return null
        val match = MISSING_DATAFILE_REGEX.find(errorMessage) ?: return null
        val canonicalFile = SegmentTileMath.normalizeUserInput(match.groupValues[1]) ?: return null
        return canonicalFile.removeSuffix(".rd5")
    }

    /**
     * Resolves [tileIdOrError] against [UkraineRegionsCatalog.OBLASTS] and detects all missing
     * .rd5 tiles touched by the [routePoints] bounding box (skipping [installedTileFiles] and
     * capping at [MAX_AUTO_TILES] so an accidental cross-continental click stays safe).
     */
    fun resolve(
        tileIdOrError: String?,
        routePoints: List<Pair<Double, Double>> = emptyList(),
        centerLat: Double? = null,
        centerLon: Double? = null,
        installedTileFiles: Set<String> = emptySet(),
    ): Resolution? {
        val tileId = parseMissingTile(tileIdOrError)
            ?: tileIdOrError?.let { SegmentTileMath.normalizeUserInput(it)?.removeSuffix(".rd5") }
            ?: return null
        val tileFileName = "$tileId.rd5"

        val validPoints = routePoints.filter { (lat, lon) ->
            lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
        }
        val (missingFiles, cappedExtra) = collectMissingRouteTiles(tileFileName, validPoints, installedTileFiles)
        val missingIds = missingFiles.map { it.removeSuffix(".rd5") }

        val missingSet = missingFiles.toSet()
        val tileOblasts = UkraineRegionsCatalog.OBLASTS.filter { spec ->
            UkraineRegionsCatalog.requiredRd5Tiles(spec.bbox).any { it in missingSet }
        }
        if (tileOblasts.isEmpty()) {
            return Resolution(tileId, tileFileName, missingIds, missingFiles, cappedExtra, emptyList(), null, false)
        }

        val allowedIds = tileOblasts.map { it.id }.toSet()
        val prioritized = matchByPoints(tileFileName, allowedIds, validPoints, centerLat, centerLon)
        val suggested = when {
            prioritized.isNotEmpty() -> prioritized
            centerLat != null && centerLon != null && centerLat.isFinite() && centerLon.isFinite() ->
                tileOblasts.sortedBy { distSq(it.anchorLat, it.anchorLon, centerLat, centerLon) }
            else -> tileOblasts
        }
        return Resolution(
            tileId = tileId,
            tileFileName = tileFileName,
            missingTileIds = missingIds,
            missingTileFiles = missingFiles,
            cappedAdditionalCount = cappedExtra,
            suggestedOblasts = suggested,
            primaryOblast = suggested.firstOrNull(),
            isUkraineTile = true,
        )
    }

    /**
     * Strictly parses and validates a comma-, pipe-, or JSON-array-formatted list of tile IDs
     * via [SegmentTileMath.normalizeUserInput], deduplicating and capping at [maxTiles].
     */
    fun parseAndValidateTileList(raw: String?, maxTiles: Int = MAX_AUTO_TILES): List<String> {
        if (raw.isNullOrBlank() || maxTiles <= 0) return emptyList()
        val stripped = raw.trim().removePrefix("[").removeSuffix("]")
        if (stripped.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (token in stripped.split(',', '|', ';', '\n')) {
            val cleaned = token.trim().trim('"', '\'')
            if (cleaned.isEmpty()) continue
            val canonical = SegmentTileMath.normalizeUserInput(cleaned) ?: continue
            if (!SegmentTileMath.isValidTileName(canonical)) continue
            out.add(canonical)
            if (out.size >= maxTiles) break
        }
        return out.toList()
    }

    /** Parses pipe-separated "lat,lon|lat,lon" coordinates safely, skipping invalid entries. */
    fun parsePointsParam(raw: String?): List<Pair<Double, Double>> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<Pair<Double, Double>>()
        for (chunk in raw.split('|')) {
            val parts = chunk.split(',')
            if (parts.size != 2) continue
            val lat = parts[0].trim().toDoubleOrNull() ?: continue
            val lon = parts[1].trim().toDoubleOrNull() ?: continue
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                out.add(lat to lon)
            }
            if (out.size >= MAX_ROUTE_POINTS) break
        }
        return out
    }

    fun formatShortOblastName(spec: RegionSpec, language: String = "uk"): String =
        if (language == "uk") spec.nameUk.replace(" область", " обл.") else spec.nameEn

    fun formatMissingSummary(res: Resolution, language: String): String {
        val tiles = res.missingTileFiles.joinToString(", ") +
            if (res.cappedAdditionalCount > 0) {
                if (language == "uk") " (+ ще ${res.cappedAdditionalCount})" else " (+${res.cappedAdditionalCount} more)"
            } else {
                ""
            }
        if (res.isUkraineTile && res.suggestedOblasts.isNotEmpty()) {
            val names = res.suggestedOblasts.take(3).joinToString(", ") { formatShortOblastName(it, language) } +
                if (res.suggestedOblasts.size > 3) {
                    if (language == "uk") " та ін." else " et al."
                } else {
                    ""
                }
            return if (language == "uk") {
                "Немає офлайн-даних маршрутизації ($tiles — $names)."
            } else {
                "Missing offline routing data ($tiles — $names)."
            }
        }
        return if (language == "uk") {
            "Сегмент маршрутизації $tiles не завантажено."
        } else {
            "Routing segment $tiles is not downloaded."
        }
    }

    fun toJson(res: Resolution): String {
        val regionsJson = res.suggestedOblasts.joinToString(",") { spec ->
            "{\"id\":\"${esc(spec.id)}\",\"nameUk\":\"${esc(spec.nameUk)}\"," +
                "\"shortUk\":\"${esc(formatShortOblastName(spec, "uk"))}\"," +
                "\"nameEn\":\"${esc(spec.nameEn)}\",\"shortEn\":\"${esc(formatShortOblastName(spec, "en"))}\"}"
        }
        val missingIdsJson = res.missingTileIds.joinToString(",") { "\"${esc(it)}\"" }
        val missingFilesJson = res.missingTileFiles.joinToString(",") { "\"${esc(it)}\"" }
        val primaryId = res.primaryOblast?.id?.let { "\"${esc(it)}\"" } ?: "null"
        val primaryName = res.primaryOblast?.nameUk?.let { "\"${esc(it)}\"" } ?: "null"
        val primaryNameEn = res.primaryOblast?.nameEn?.let { "\"${esc(it)}\"" } ?: "null"
        return "{\"tileId\":\"${esc(res.tileId)}\",\"tileFile\":\"${esc(res.tileFileName)}\"," +
            "\"missingTiles\":[$missingIdsJson],\"missingTileFiles\":[$missingFilesJson]," +
            "\"cappedExtra\":${res.cappedAdditionalCount},\"isUkraine\":${res.isUkraineTile}," +
            "\"primaryId\":$primaryId,\"primaryName\":$primaryName,\"primaryNameEn\":$primaryNameEn,\"regions\":[$regionsJson]}"
    }

    private fun collectMissingRouteTiles(
        reportedTileFile: String,
        validPoints: List<Pair<Double, Double>>,
        installedTileFiles: Set<String>,
    ): Pair<List<String>, Int> {
        val ordered = LinkedHashSet<String>()
        if (reportedTileFile !in installedTileFiles) ordered.add(reportedTileFile)
        if (validPoints.isNotEmpty()) {
            val minLat = validPoints.minOf { it.first }
            val maxLat = validPoints.maxOf { it.first }
            val minLon = validPoints.minOf { it.second }
            val maxLon = validPoints.maxOf { it.second }
            for (tile in SegmentTileMath.tilesForBounds(minLat, minLon, maxLat, maxLon)) {
                if (tile !in installedTileFiles) ordered.add(tile)
            }
        }
        if (ordered.isEmpty()) ordered.add(reportedTileFile)
        val all = ordered.toList()
        val capped = all.take(MAX_AUTO_TILES)
        val extra = (all.size - capped.size).coerceAtLeast(0)
        return capped to extra
    }

    private fun matchByPoints(
        tileFileName: String,
        allowedIds: Set<String>,
        validPoints: List<Pair<Double, Double>>,
        centerLat: Double?,
        centerLon: Double?,
    ): List<RegionSpec> {
        val insideTile = validPoints.filter { (lat, lon) -> SegmentTileMath.tileNameFor(lat, lon) == tileFileName }
        val outsideTile = validPoints.filterNot { (lat, lon) -> SegmentTileMath.tileNameFor(lat, lon) == tileFileName }
        val orderedCandidates = ArrayList<Pair<Double, Double>>(validPoints.size + 1).apply {
            addAll(insideTile)
            addAll(outsideTile)
            if (centerLat != null && centerLon != null &&
                centerLat.isFinite() && centerLon.isFinite() &&
                centerLat in -90.0..90.0 && centerLon in -180.0..180.0
            ) {
                add(centerLat to centerLon)
            }
        }
        val matched = LinkedHashMap<String, RegionSpec>()
        for ((lat, lon) in orderedCandidates) {
            val spec = UkraineRegionsCatalog.findRegionForPoint(lat, lon) ?: continue
            if (spec.id in allowedIds) matched.putIfAbsent(spec.id, spec)
        }
        return matched.values.toList()
    }

    private fun distSq(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = lat1 - lat2
        val dLon = lon1 - lon2
        return dLat * dLat + dLon * dLon
    }

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

    private const val MAX_ROUTE_POINTS = 100
}

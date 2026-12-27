package com.offlinebrouter.storage

import kotlin.math.floor

/**
 * Pure-JVM math for BRouter 5x5 degree .rd5 segment tile naming.
 * Matches btools.mapaccess.NodesCache.fileForSegment().
 */
object SegmentTileMath {

    private val TILE_REGEX = Regex("^([EW])(\\d+)_([NS])(\\d+)(?:\\.rd5)?$", RegexOption.IGNORE_CASE)
    private val COORD_REGEX = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*[,\\s]+\\s*(-?\\d+(?:\\.\\d+)?)\\s*$")

    fun tileNameFor(lat: Double, lon: Double): String {
        require(lat.isFinite() && lon.isFinite()) { "Coordinates must be finite" }
        require(lat in -90.0..90.0) { "Latitude out of range: $lat" }
        require(lon in -180.0..180.0) { "Longitude out of range: $lon" }

        val lonDeg = floor(lon + 180.0).toInt().coerceIn(0, 359)
        val latDeg = floor(lat + 90.0).toInt().coerceIn(0, 179)

        val lonBase = lonDeg - 180 - (lonDeg % 5)
        val latBase = latDeg - 90 - (latDeg % 5)

        val lonPart = if (lonBase < 0) "W${-lonBase}" else "E$lonBase"
        val latPart = if (latBase < 0) "S${-latBase}" else "N$latBase"
        return "${lonPart}_${latPart}.rd5"
    }

    fun tilesForBounds(
        minLat: Double,
        minLon: Double,
        maxLat: Double,
        maxLon: Double,
    ): List<String> {
        require(minLat <= maxLat && minLon <= maxLon) { "Invalid bounds" }
        require(minLat in -90.0..90.0 && maxLat in -90.0..90.0) { "Latitude bounds out of range" }
        require(minLon in -180.0..180.0 && maxLon in -180.0..180.0) { "Longitude bounds out of range" }

        val startLon = floor(minLon + 180.0).toInt().coerceIn(0, 359).let { it - (it % 5) }
        val endLon = floor(maxLon + 180.0).toInt().coerceIn(0, 359).let { it - (it % 5) }
        val startLat = floor(minLat + 90.0).toInt().coerceIn(0, 179).let { it - (it % 5) }
        val endLat = floor(maxLat + 90.0).toInt().coerceIn(0, 179).let { it - (it % 5) }

        val tiles = LinkedHashSet<String>()
        var lonDeg = startLon
        while (lonDeg <= endLon) {
            var latDeg = startLat
            while (latDeg <= endLat) {
                val lonBase = lonDeg - 180
                val latBase = latDeg - 90
                val lonPart = if (lonBase < 0) "W${-lonBase}" else "E$lonBase"
                val latPart = if (latBase < 0) "S${-latBase}" else "N$latBase"
                tiles.add("${lonPart}_${latPart}.rd5")
                latDeg += 5
            }
            lonDeg += 5
        }
        return tiles.toList()
    }

    /**
     * Accepts either a tile ID ("E5_N45", "w10_n50.rd5") or "lat, lon" coordinates
     * and returns the canonical uppercase filename (e.g. "E5_N45.rd5"), or null if invalid.
     */
    fun normalizeUserInput(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        COORD_REGEX.matchEntire(trimmed)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull() ?: return null
            val lon = m.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return tileNameFor(lat, lon)
        }

        val match = TILE_REGEX.matchEntire(trimmed) ?: return null
        val ew = match.groupValues[1].uppercase()
        val lonVal = match.groupValues[2].toIntOrNull() ?: return null
        val ns = match.groupValues[3].uppercase()
        val latVal = match.groupValues[4].toIntOrNull() ?: return null

        if (lonVal % 5 != 0 || latVal % 5 != 0) return null
        val validLon = if (ew == "E") lonVal in 0..175 else lonVal in 5..180
        val validLat = if (ns == "N") latVal in 0..85 else latVal in 5..90
        if (!validLon || !validLat) return null

        return "${ew}${lonVal}_${ns}${latVal}.rd5"
    }

    fun isValidTileName(name: String): Boolean {
        if (!name.endsWith(".rd5")) return false
        return normalizeUserInput(name) == name
    }
}

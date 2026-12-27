package com.offlinebrouter.fit

import com.garmin.fit.CoursePoint
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM parser for BRouter GeoJSON output (coordinates, elevation interpolation,
 * Haversine cumulative distance, ascent/descent, and turn instructions from voicehints).
 * Command codes match btools.router.Formatter.getJsonCommandIndex() in brouter-core v1.7.11.
 */
object GeoJsonRouteParser {

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MIN_DISTANCE_STEP_METERS = 0.01

    data class TrackPoint(
        val lat: Double,
        val lon: Double,
        val elevationMeters: Double,
        val cumulativeDistanceMeters: Double,
    )

    data class TurnCue(
        val trackIndex: Int,
        val lat: Double,
        val lon: Double,
        val distanceMeters: Double,
        val coursePoint: CoursePoint,
        val label: String,
        val priority: Int,
    )

    data class ParsedRoute(
        val name: String,
        val points: List<TrackPoint>,
        val turnCues: List<TurnCue>,
        val totalDistanceMeters: Double,
        val totalAscentMeters: Double,
        val totalDescentMeters: Double,
    )

    fun parse(geoJson: String, fallbackName: String = "Route"): ParsedRoute {
        val root = JsonParser.parseString(geoJson).asJsonObject
        val feature = extractLineStringFeature(root)
            ?: throw IllegalArgumentException("GeoJSON does not contain a LineString route feature")
        val props = feature.getAsJsonObject("properties") ?: JsonObject()
        val coords = feature.getAsJsonObject("geometry")?.getAsJsonArray("coordinates")
            ?: throw IllegalArgumentException("Route geometry missing coordinates")
        require(coords.size() >= 2) { "Route must contain at least 2 trackpoints" }

        val lats = DoubleArray(coords.size())
        val lons = DoubleArray(coords.size())
        val rawElevs = arrayOfNulls<Double>(coords.size())

        for (i in 0 until coords.size()) {
            val pt = coords[i].asJsonArray
            require(pt.size() >= 2) { "Coordinate at index $i missing lon/lat" }
            val lon = pt[0].asDouble
            val lat = pt[1].asDouble
            require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                "Invalid coordinate at index $i: ($lat, $lon)"
            }
            lons[i] = lon
            lats[i] = lat
            if (pt.size() >= 3 && !pt[2].isJsonNull) {
                val e = pt[2].asDouble
                if (e.isFinite()) rawElevs[i] = e
            }
        }

        val elevs = interpolateElevations(rawElevs)
        val points = ArrayList<TrackPoint>(coords.size())
        var cumDist = 0.0
        for (i in lats.indices) {
            if (i > 0) {
                val step = haversineMeters(lats[i - 1], lons[i - 1], lats[i], lons[i])
                cumDist += if (step >= MIN_DISTANCE_STEP_METERS) step else MIN_DISTANCE_STEP_METERS
            }
            points.add(TrackPoint(lats[i], lons[i], elevs[i], cumDist))
        }

        val (calcAscent, calcDescent) = computeAscentDescent(elevs)
        val propAscent = parseOptionalDouble(props.get("filtered ascend"))
        val totalAscent = if (propAscent != null && propAscent >= 0.0) propAscent else calcAscent

        val rawName = props.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim()
        val name = if (!rawName.isNullOrEmpty()) rawName else fallbackName
        val turnCues = parseVoiceHints(props.getAsJsonArray("voicehints"), points)

        return ParsedRoute(
            name = name,
            points = points,
            turnCues = turnCues,
            totalDistanceMeters = points.last().cumulativeDistanceMeters,
            totalAscentMeters = totalAscent,
            totalDescentMeters = calcDescent,
        )
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val a = sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLon * sinLon
        return 2.0 * EARTH_RADIUS_METERS * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    }

    /**
     * Maps BRouter FormatJson voicehint command code (Formatter.getJsonCommandIndex)
     * to Garmin CoursePoint, short ASCII label, and selection priority (1..5).
     */
    fun mapVoiceHintCommand(cmdCode: Int, exitNumber: Int = 0): Triple<CoursePoint, String, Int> =
        when (cmdCode) {
            1 -> Triple(CoursePoint.STRAIGHT, "Straight", 1)       // VoiceHint.C
            2 -> Triple(CoursePoint.LEFT, "Left", 3)               // VoiceHint.TL
            3 -> Triple(CoursePoint.SLIGHT_LEFT, "Slight Left", 2) // VoiceHint.TSLL
            4 -> Triple(CoursePoint.SHARP_LEFT, "Sharp Left", 4)   // VoiceHint.TSHL
            5 -> Triple(CoursePoint.RIGHT, "Right", 3)             // VoiceHint.TR
            6 -> Triple(CoursePoint.SLIGHT_RIGHT, "Slight Right", 2) // VoiceHint.TSLR
            7 -> Triple(CoursePoint.SHARP_RIGHT, "Sharp Right", 4) // VoiceHint.TSHR
            8 -> Triple(CoursePoint.SLIGHT_LEFT, "Keep Left", 2)   // VoiceHint.KL
            9 -> Triple(CoursePoint.SLIGHT_RIGHT, "Keep Right", 2) // VoiceHint.KR
            10, 11, 15 -> Triple(CoursePoint.U_TURN, "U-Turn", 5)  // TLU, TRU, TU
            12 -> Triple(CoursePoint.GENERIC, "Offroad", 2)        // VoiceHint.OFFR
            13, 14 -> {                                            // VoiceHint.RNDB / RNLB
                val exit = abs(exitNumber)
                val label = if (exit > 0) "Exit $exit" else "Roundabout"
                Triple(CoursePoint.GENERIC, label, 4)
            }
            16 -> Triple(CoursePoint.GENERIC, "Beeline", 1)        // VoiceHint.BL
            17 -> Triple(CoursePoint.SLIGHT_LEFT, "Exit Left", 2)  // VoiceHint.EL
            18 -> Triple(CoursePoint.SLIGHT_RIGHT, "Exit Right", 2) // VoiceHint.ER
            else -> Triple(CoursePoint.GENERIC, "Turn", 1)
        }

    private fun extractLineStringFeature(root: JsonObject): JsonObject? {
        if (root.get("type")?.asString == "Feature") {
            return if (root.getAsJsonObject("geometry")?.get("type")?.asString == "LineString") root else null
        }
        val features = root.getAsJsonArray("features") ?: return null
        for (el in features) {
            val obj = el.asJsonObject
            if (obj.getAsJsonObject("geometry")?.get("type")?.asString == "LineString") return obj
        }
        return null
    }

    private fun interpolateElevations(raw: Array<Double?>): DoubleArray {
        val result = DoubleArray(raw.size)
        val validIndices = ArrayList<Int>()
        for (i in raw.indices) if (raw[i] != null) validIndices.add(i)
        if (validIndices.isEmpty()) return result

        val firstValid = validIndices.first()
        for (i in 0 until firstValid) result[i] = raw[firstValid]!!

        for (k in 0 until validIndices.size - 1) {
            val i0 = validIndices[k]
            val i1 = validIndices[k + 1]
            val e0 = raw[i0]!!
            val e1 = raw[i1]!!
            val span = (i1 - i0).toDouble()
            for (i in i0..i1) {
                result[i] = e0 + (e1 - e0) * ((i - i0) / span)
            }
        }

        val lastValid = validIndices.last()
        for (i in lastValid until raw.size) result[i] = raw[lastValid]!!
        return result
    }

    private fun computeAscentDescent(elevs: DoubleArray): Pair<Double, Double> {
        var ascent = 0.0
        var descent = 0.0
        for (i in 1 until elevs.size) {
            val delta = elevs[i] - elevs[i - 1]
            if (delta > 0.0) ascent += delta else descent -= delta
        }
        return ascent to descent
    }

    private fun parseVoiceHints(hints: JsonArray?, points: List<TrackPoint>): List<TurnCue> {
        if (hints == null || hints.size() == 0) return emptyList()
        val cues = ArrayList<TurnCue>(hints.size())
        for (el in hints) {
            if (!el.isJsonArray) continue
            val arr = el.asJsonArray
            if (arr.size() < 2) continue
            val idx = arr[0].asInt
            if (idx !in points.indices) continue
            val cmdCode = arr[1].asInt
            val exitNum = if (arr.size() >= 3 && !arr[2].isJsonNull) arr[2].asInt else 0
            val (cpType, label, priority) = mapVoiceHintCommand(cmdCode, exitNum)
            val pt = points[idx]
            cues.add(TurnCue(idx, pt.lat, pt.lon, pt.cumulativeDistanceMeters, cpType, label, priority))
        }
        return cues.sortedBy { it.trackIndex }
    }

    private fun parseOptionalDouble(el: JsonElement?): Double? {
        if (el == null || el.isJsonNull) return null
        return runCatching { el.asString.trim().toDouble() }.getOrNull()?.takeIf { it.isFinite() }
    }
}

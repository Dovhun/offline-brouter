package com.offlinebrouter.server

import btools.router.OsmNodeNamed
import btools.router.RoutingContext
import btools.router.RoutingEngine
import btools.router.RoutingParamCollector

/**
 * Pure-JVM parser translating /brouter HTTP query parameters into brouter-core inputs.
 */
object BRouterRequestParser {

    const val CUSTOM_PREFIX = "custom_"
    const val SHARED_PREFIX = "shared_"
    const val DEFAULT_GEOJSON_TIMODE = 3 // OsmAnd-style voice hints for turn-by-turn cues

    private val SAFE_PROFILE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val SAFE_TRACK_NAME = Regex("[^A-Za-z0-9._ -]")

    enum class OutputFormat(val mimeType: String, val extension: String) {
        GPX("application/gpx+xml", "gpx"),
        GEOJSON("application/vnd.geo+json", "geojson"),
        KML("application/vnd.google-earth.kml+xml", "kml"),
        CSV("text/tab-separated-values", "tsv");

        companion object {
            fun fromParam(raw: String?): OutputFormat = when (raw?.lowercase()) {
                null, "", "gpx" -> GPX
                "geojson" -> GEOJSON
                "kml" -> KML
                "csv" -> CSV
                else -> GPX
            }
        }
    }

    data class ParsedRouteRequest(
        val waypoints: List<OsmNodeNamed>,
        val routingContext: RoutingContext,
        val format: OutputFormat,
        val trackName: String,
        val exportWaypoints: Boolean,
        val exportCorrectedWaypoints: Boolean,
        val engineMode: Int,
    )

    fun parse(params: Map<String, String>, memoryClassMb: Int = 128): ParsedRouteRequest {
        val lonlats = params["lonlats"]?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required parameter: lonlats")
        val rawProfile = params["profile"]?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required parameter: profile")

        val localFunction = resolveProfileFunction(rawProfile)
        val collector = RoutingParamCollector()
        val waypoints = collector.getWayPointList(lonlats)
        if (waypoints.isEmpty()) {
            throw IllegalArgumentException("At least one waypoint is required")
        }

        val rc = RoutingContext().apply {
            memoryclass = memoryClassMb
            this.localFunction = localFunction
        }

        val remaining = HashMap<String, String>(params.size)
        for ((k, v) in params) {
            if (k != "profile" && k != "lonlats" && k != "engineMode" && v.isNotEmpty()) {
                remaining[k] = v
            }
        }
        collector.setParams(rc, waypoints, remaining)

        val format = OutputFormat.fromParam(params["format"] ?: params["trackFormat"])
        val hasExplicitTurnMode = params.containsKey("timode") ||
            params.containsKey("turnInstructionMode") ||
            params.containsKey("turnInstructionFormat")
        if (format == OutputFormat.GEOJSON && !hasExplicitTurnMode) {
            rc.turnInstructionMode = DEFAULT_GEOJSON_TIMODE
        }

        val engineMode = parseEngineMode(params["engineMode"])
        val trackName = sanitizeTrackName(params["trackname"])
        val exportWaypoints = params["exportWaypoints"]?.toIntOrNull()?.let { it != 0 } ?: false
        val exportCorrectedWaypoints =
            params["exportCorrectedWaypoints"]?.toIntOrNull()?.let { it != 0 } ?: false

        return ParsedRouteRequest(
            waypoints = waypoints,
            routingContext = rc,
            format = format,
            trackName = trackName,
            exportWaypoints = exportWaypoints,
            exportCorrectedWaypoints = exportCorrectedWaypoints,
            engineMode = engineMode,
        )
    }

    fun resolveProfileFunction(rawProfile: String): String {
        val trimmed = rawProfile.trim().removeSuffix(".brf")
        if (trimmed.contains("..") || trimmed.contains('/') || trimmed.contains('\\')) {
            throw IllegalArgumentException("Invalid profile name")
        }
        return when {
            trimmed.startsWith(CUSTOM_PREFIX) -> {
                val id = trimmed.removePrefix(CUSTOM_PREFIX)
                require(SAFE_PROFILE_ID.matches(id)) { "Invalid custom profile id" }
                "custom/$id"
            }
            trimmed.startsWith(SHARED_PREFIX) -> {
                val id = trimmed.removePrefix(SHARED_PREFIX)
                require(SAFE_PROFILE_ID.matches(id)) { "Invalid shared profile id" }
                "shared/$id"
            }
            else -> {
                require(SAFE_PROFILE_ID.matches(trimmed)) { "Invalid profile name" }
                trimmed
            }
        }
    }

    private fun parseEngineMode(raw: String?): Int {
        if (raw.isNullOrBlank()) return RoutingEngine.BROUTER_ENGINEMODE_ROUTING
        val parsed = raw.toIntOrNull()
            ?: throw IllegalArgumentException("Invalid engineMode: $raw")
        val allowed = setOf(
            RoutingEngine.BROUTER_ENGINEMODE_ROUTING,
            RoutingEngine.BROUTER_ENGINEMODE_ROUNDTRIP,
            RoutingEngine.BROUTER_ENGINEMODE_GETELEV,
            RoutingEngine.BROUTER_ENGINEMODE_GETINFO,
        )
        require(parsed in allowed) { "Unsupported engineMode: $parsed" }
        return parsed
    }

    private fun sanitizeTrackName(raw: String?): String {
        if (raw.isNullOrBlank()) return "brouter"
        val cleaned = SAFE_TRACK_NAME.replace(raw.trim(), "_").take(64).trim()
        return cleaned.ifEmpty { "brouter" }
    }
}

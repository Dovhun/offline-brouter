package com.offlinebrouter.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BRouterRequestParserTest {

    @Test
    fun parsePopulatesWaypointsProfileOverridesAndDefaultGeoJsonTurnMode() {
        val parsed = BRouterRequestParser.parse(
            mapOf(
                "lonlats" to "8.5417,47.3769|8.5500,47.3800",
                "profile" to "trekking",
                "alternativeidx" to "1",
                "format" to "geojson",
                "nogos" to "8.545,47.378,50",
                "profile:avoid_unsafe" to "1",
                "trackname" to "Zurich Loop!",
            ),
        )

        assertEquals(2, parsed.waypoints.size)
        assertEquals("trekking", parsed.routingContext.localFunction)
        assertEquals(1, parsed.routingContext.getAlternativeIdx(0, 3))
        assertEquals(BRouterRequestParser.OutputFormat.GEOJSON, parsed.format)
        assertEquals(BRouterRequestParser.DEFAULT_GEOJSON_TIMODE, parsed.routingContext.turnInstructionMode)
        assertEquals("1", parsed.routingContext.keyValues["avoid_unsafe"])
        assertEquals("Zurich Loop_", parsed.trackName)
        assertTrue((parsed.routingContext.nogopoints?.size ?: 0) == 1)
    }

    @Test
    fun parseRespectsExplicitTurnInstructionMode() {
        val parsed = BRouterRequestParser.parse(
            mapOf(
                "lonlats" to "8.5417,47.3769|8.5500,47.3800",
                "profile" to "fastbike",
                "format" to "geojson",
                "timode" to "2",
            ),
        )
        assertEquals(2, parsed.routingContext.turnInstructionMode)
    }

    @Test
    fun resolveProfileFunctionMapsCustomAndRejectsTraversal() {
        assertEquals("custom/12345", BRouterRequestParser.resolveProfileFunction("custom_12345"))
        assertEquals("shared/abc", BRouterRequestParser.resolveProfileFunction("shared_abc"))
        assertEquals("hiking-mountain", BRouterRequestParser.resolveProfileFunction("hiking-mountain.brf"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveProfileFunctionRejectsParentTraversal() {
        BRouterRequestParser.resolveProfileFunction("../etc/passwd")
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveProfileFunctionRejectsCustomTraversal() {
        BRouterRequestParser.resolveProfileFunction("custom_../secret")
    }
}

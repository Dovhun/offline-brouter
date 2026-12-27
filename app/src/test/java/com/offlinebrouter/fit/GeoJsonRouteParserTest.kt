package com.offlinebrouter.fit

import com.garmin.fit.CoursePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoJsonRouteParserTest {

    @Test
    fun parsesElevationInterpolationDistancesAndVoiceHints() {
        val geoJson = """
            {
              "type": "FeatureCollection",
              "features": [{
                "type": "Feature",
                "properties": {
                  "name": "Carpathian Trail",
                  "track-length": "1800",
                  "filtered ascend": "150",
                  "voicehints": [
                    [1, 2, 0, 400, -85],
                    [2, 6, 0, 500, 28],
                    [3, 7, 0, 300, 130],
                    [4, 13, 2, 200, 45],
                    [5, 15, 0, 100, 180]
                  ]
                },
                "geometry": {
                  "type": "LineString",
                  "coordinates": [
                    [24.5000, 48.1600],
                    [24.5020, 48.1610, 1000.0],
                    [24.5040, 48.1620],
                    [24.5060, 48.1630, 1200.0],
                    [24.5060, 48.1630, 1180.0],
                    [24.5080, 48.1640]
                  ]
                }
              }]
            }
        """.trimIndent()

        val route = GeoJsonRouteParser.parse(geoJson)
        assertEquals("Carpathian Trail", route.name)
        assertEquals(6, route.points.size)

        // Leading null filled from first valid (1000), interior linearly interpolated (1100), trailing filled (1180)
        assertEquals(1000.0, route.points[0].elevationMeters, 0.01)
        assertEquals(1000.0, route.points[1].elevationMeters, 0.01)
        assertEquals(1100.0, route.points[2].elevationMeters, 0.01)
        assertEquals(1200.0, route.points[3].elevationMeters, 0.01)
        assertEquals(1180.0, route.points[4].elevationMeters, 0.01)
        assertEquals(1180.0, route.points[5].elevationMeters, 0.01)

        // Strictly monotonic distance even across duplicate coords at index 3->4
        assertEquals(0.0, route.points[0].cumulativeDistanceMeters, 1e-6)
        for (i in 1 until route.points.size) {
            assertTrue(
                "Distance must strictly increase at index $i",
                route.points[i].cumulativeDistanceMeters > route.points[i - 1].cumulativeDistanceMeters,
            )
        }
        assertEquals(150.0, route.totalAscentMeters, 0.01)
        assertEquals(20.0, route.totalDescentMeters, 0.01)

        // Voicehint mapping matches brouter-core Formatter.getJsonCommandIndex()
        assertEquals(5, route.turnCues.size)
        assertEquals(CoursePoint.LEFT, route.turnCues[0].coursePoint)
        assertEquals(CoursePoint.SLIGHT_RIGHT, route.turnCues[1].coursePoint)
        assertEquals(CoursePoint.SHARP_RIGHT, route.turnCues[2].coursePoint)
        assertEquals(CoursePoint.GENERIC, route.turnCues[3].coursePoint)
        assertEquals("Exit 2", route.turnCues[3].label)
        assertEquals(CoursePoint.U_TURN, route.turnCues[4].coursePoint)
    }

    @Test
    fun fallsBackToZeroElevationWhenAllPointsLackAltitude() {
        val geoJson = """
            {
              "type": "FeatureCollection",
              "features": [{
                "type": "Feature",
                "properties": {},
                "geometry": {
                  "type": "LineString",
                  "coordinates": [[24.0, 49.0], [24.01, 49.01]]
                }
              }]
            }
        """.trimIndent()

        val route = GeoJsonRouteParser.parse(geoJson, fallbackName = "Flat")
        assertEquals("Flat", route.name)
        assertEquals(0.0, route.points[0].elevationMeters, 1e-6)
        assertEquals(0.0, route.points[1].elevationMeters, 1e-6)
        assertTrue(route.totalDistanceMeters > 1000.0)
    }
}

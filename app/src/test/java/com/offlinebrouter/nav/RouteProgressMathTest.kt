package com.offlinebrouter.nav

import com.offlinebrouter.fit.GeoJsonRouteParser
import com.offlinebrouter.fit.GeoJsonRouteParser.ParsedRoute
import com.offlinebrouter.fit.GeoJsonRouteParser.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class RouteProgressMathTest {

    @Test
    fun `computes exact remaining distance and elevation gain at start, midpoint, and finish`() {
        // 4-segment north-bound route (~445 m total): elev 100 -> 150 -> 200 -> 180 -> 230 (+150 m ascent)
        val route = buildRoute(
            listOf(
                Triple(49.000, 25.000, 100.0),
                Triple(49.001, 25.000, 150.0),
                Triple(49.002, 25.000, 200.0),
                Triple(49.003, 25.000, 180.0),
                Triple(49.004, 25.000, 230.0),
            ),
        )

        val atStart = RouteProgressMath.compute(route, 49.000, 25.000)!!
        assertFalse(atStart.offTrack)
        assertEquals(0.0, atStart.distanceFromTrackMeters, 0.5)
        assertEquals(route.totalDistanceMeters, atStart.remainingDistanceMeters, 1.0)
        assertEquals(150.0, atStart.remainingAscentMeters, 0.5)
        assertEquals(0, atStart.matchedSegmentIndex)

        // Exact midpoint of segment 1 (49.0015, ele=175 m -> climbs +25 m to 200, drops to 180, climbs +50 m to 230 => +75 m)
        val atMid = RouteProgressMath.compute(route, 49.0015, 25.000, previousSegmentIndex = 0)!!
        assertFalse(atMid.offTrack)
        assertEquals(0.0, atMid.distanceFromTrackMeters, 0.5)
        val expectedMidRem = route.totalDistanceMeters * (2.5 / 4.0)
        assertEquals(expectedMidRem, atMid.remainingDistanceMeters, 2.0)
        assertEquals(75.0, atMid.remainingAscentMeters, 0.5)
        assertEquals(1, atMid.matchedSegmentIndex)

        val atEnd = RouteProgressMath.compute(route, 49.004, 25.000, previousSegmentIndex = 3)!!
        assertFalse(atEnd.offTrack)
        assertEquals(0.0, atEnd.distanceFromTrackMeters, 0.5)
        assertEquals(0.0, atEnd.remainingDistanceMeters, 0.5)
        assertEquals(0.0, atEnd.remainingAscentMeters, 0.5)
    }

    @Test
    fun `flags off-track strictly above 50 meters using Haversine lateral offsets`() {
        val lat = 49.002
        val lon = 25.000
        val route = buildRoute(
            listOf(
                Triple(49.000, lon, 300.0),
                Triple(49.004, lon, 300.0),
            ),
        )
        val metersPerDegLon = 111_320.0 * cos(Math.toRadians(lat))

        val offset30m = RouteProgressMath.compute(route, lat, lon + 30.0 / metersPerDegLon)!!
        assertFalse("30 m lateral offset must be on-track", offset30m.offTrack)
        assertEquals(30.0, offset30m.distanceFromTrackMeters, 1.0)

        val offset65m = RouteProgressMath.compute(route, lat, lon + 65.0 / metersPerDegLon)!!
        assertTrue("65 m lateral offset must be off-track (> 50 m)", offset65m.offTrack)
        assertEquals(65.0, offset65m.distanceFromTrackMeters, 1.5)
    }

    @Test
    fun `prefers forward continuity on out-and-back overlapping trail when previousSegmentIndex is supplied`() {
        // Outbound: 0..10 (north from 49.000 to 49.020), Inbound: 10..20 (south along exact same path)
        val coords = ArrayList<Triple<Double, Double, Double>>()
        for (i in 0..10) coords.add(Triple(49.000 + i * 0.002, 25.000, 500.0 + i * 20.0))
        for (i in 9 downTo 0) coords.add(Triple(49.000 + i * 0.002, 25.000, 500.0 + i * 20.0))
        val route = buildRoute(coords)

        // User is near outbound point 2 (49.004) with previousSegmentIndex = 1 (outbound leg)
        val outbound = RouteProgressMath.compute(route, 49.0041, 25.000, previousSegmentIndex = 1)!!
        assertTrue("Must stay on outbound segment (not jump to return leg near finish)", outbound.matchedSegmentIndex in 0..4)
        assertTrue(
            "Remaining distance on outbound leg should exceed half of total out-and-back",
            outbound.remainingDistanceMeters > route.totalDistanceMeters * 0.75,
        )

        // Same coordinates while returning (previousSegmentIndex = 17 on inbound leg)
        val inbound = RouteProgressMath.compute(route, 49.0041, 25.000, previousSegmentIndex = 17)!!
        assertTrue("Must stay on inbound return segment", inbound.matchedSegmentIndex in 15..19)
        assertTrue(
            "Remaining distance on inbound return leg should be < 25% of total",
            inbound.remainingDistanceMeters < route.totalDistanceMeters * 0.25,
        )
    }

    @Test
    fun `handles empty or single-point route and filters small elevation jitter on flat ground`() {
        val empty = ParsedRoute("Empty", emptyList(), emptyList(), 0.0, 0.0, 0.0)
        assertNull(RouteProgressMath.compute(empty, 49.0, 25.0))
        assertNull(RouteProgressMath.compute(null, 49.0, 25.0))

        val single = ParsedRoute("One", listOf(TrackPoint(49.0, 25.0, 100.0, 0.0)), emptyList(), 0.0, 0.0, 0.0)
        assertNull(RouteProgressMath.compute(single, 49.0, 25.0))

        // Flat route with +/- 1.2 m DEM noise (< 2.5 m hysteresis threshold)
        val flatNoisy = buildRoute(
            listOf(
                Triple(49.000, 25.000, 200.0),
                Triple(49.001, 25.000, 201.1),
                Triple(49.002, 25.000, 199.4),
                Triple(49.003, 25.000, 201.2),
                Triple(49.004, 25.000, 200.3),
            ),
        )
        val snap = RouteProgressMath.compute(flatNoisy, 49.000, 25.000)
        assertNotNull(snap)
        assertEquals(0.0, snap!!.remainingAscentMeters, 0.001)
    }

    @Test
    fun `skips global scan when on-track within local window and runs global scan when off-track`() {
        // 300-point route (~33 km north-bound)
        val coords = (0..300).map { i -> Triple(49.000 + i * 0.001, 25.000, 200.0 + i) }
        val route = buildRoute(coords)

        // On-track near segment 12 with previousSegmentIndex = 10 -> local window only, no global scan
        val onTrack = RouteProgressMath.computeWithStats(route, 49.0124, 25.000, previousSegmentIndex = 10)
        assertNotNull(onTrack.snapshot)
        assertFalse("On-track update must skip full global scan", onTrack.didGlobalScan)
        assertTrue("Scanned segments (${onTrack.scannedSegments}) must be far below full route (300)", onTrack.scannedSegments < 100)
        assertEquals(12, onTrack.snapshot!!.matchedSegmentIndex)

        // Jump far away to segment 250 -> local window is > 50 m away -> falls back to global scan
        val jumped = RouteProgressMath.computeWithStats(route, 49.2504, 25.000, previousSegmentIndex = 10)
        assertNotNull(jumped.snapshot)
        assertTrue("Off-local-window jump must trigger global scan", jumped.didGlobalScan)
        assertEquals(250, jumped.snapshot!!.matchedSegmentIndex)
    }

    @Test
    fun `ProgressCache reuses snapshot on repeated compass ticks and recomputes on GPS or route change`() {
        val route1 = buildRoute(
            listOf(
                Triple(49.000, 25.000, 100.0),
                Triple(49.002, 25.000, 140.0),
                Triple(49.004, 25.000, 180.0),
            ),
        )
        val route2 = buildRoute(
            listOf(
                Triple(49.000, 25.000, 100.0),
                Triple(49.002, 25.000, 120.0),
            ),
        )
        val cache = RouteProgressMath.ProgressCache()

        val first = cache.getOrCompute(route1, 49.001, 25.000)
        assertNotNull(first)
        assertEquals(1, cache.recomputeCount)

        // 20 compass ticks with identical GPS fix and route must not recompute
        repeat(20) {
            val cached = cache.getOrCompute(route1, 49.001, 25.000)
            assertEquals(first, cached)
        }
        assertEquals(1, cache.recomputeCount)

        // New GPS fix triggers recompute
        val moved = cache.getOrCompute(route1, 49.003, 25.000)
        assertNotNull(moved)
        assertEquals(2, cache.recomputeCount)
        assertTrue(moved!!.remainingDistanceMeters < first!!.remainingDistanceMeters)

        // New route instance triggers recompute even at identical coordinates
        cache.getOrCompute(route2, 49.003, 25.000)
        assertEquals(3, cache.recomputeCount)
    }

    private fun buildRoute(coords: List<Triple<Double, Double, Double>>): ParsedRoute {
        val pts = ArrayList<TrackPoint>(coords.size)
        var cumDist = 0.0
        for (i in coords.indices) {
            val (lat, lon, ele) = coords[i]
            if (i > 0) {
                cumDist += GeoJsonRouteParser.haversineMeters(coords[i - 1].first, coords[i - 1].second, lat, lon)
            }
            pts.add(TrackPoint(lat, lon, ele, cumDist))
        }
        return ParsedRoute("Test", pts, emptyList(), cumDist, 0.0, 0.0)
    }
}

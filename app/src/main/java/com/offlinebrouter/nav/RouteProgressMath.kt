package com.offlinebrouter.nav

import com.offlinebrouter.fit.GeoJsonRouteParser
import com.offlinebrouter.fit.GeoJsonRouteParser.ParsedRoute
import com.offlinebrouter.fit.GeoJsonRouteParser.TrackPoint
import kotlin.math.cos

/**
 * Pure-JVM route progress calculator: projects a GPS fix onto the nearest route segment,
 * computes distance-to-track, off-track (> 50 m), remaining distance, and hysteresis-filtered
 * remaining elevation gain, with forward-continuity preference on loops / out-and-back routes.
 */
object RouteProgressMath {

    const val OFF_TRACK_THRESHOLD_METERS = 50.0
    const val ASCENT_HYSTERESIS_METERS = 2.5
    private const val METERS_PER_DEG_LAT = 111_320.0
    private const val CONTINUITY_BACK_SEGMENTS = 5
    private const val CONTINUITY_FWD_MIN_SEGMENTS = 35
    private const val CONTINUITY_FWD_MIN_METERS = 500.0
    private const val CONTINUITY_SLACK_METERS = 20.0

    data class ProgressSnapshot(
        val distanceFromTrackMeters: Double,
        val offTrack: Boolean,
        val remainingDistanceMeters: Double,
        val remainingAscentMeters: Double,
        val matchedSegmentIndex: Int,
    )

    internal data class ComputeStats(
        val snapshot: ProgressSnapshot?,
        val scannedSegments: Int,
        val didGlobalScan: Boolean,
    )

    class ProgressCache {
        private var lastRoute: ParsedRoute? = null
        private var lastLat: Double = Double.NaN
        private var lastLon: Double = Double.NaN
        private var lastSnapshot: ProgressSnapshot? = null
        private var lastMatchedSegment: Int? = null
        var recomputeCount: Int = 0
            private set

        fun reset() {
            lastRoute = null
            lastLat = Double.NaN
            lastLon = Double.NaN
            lastSnapshot = null
            lastMatchedSegment = null
        }

        fun getOrCompute(route: ParsedRoute?, lat: Double, lon: Double): ProgressSnapshot? {
            if (route == null) {
                reset()
                return null
            }
            val routeChanged = route !== lastRoute
            if (!routeChanged && lat == lastLat && lon == lastLon) {
                return lastSnapshot
            }
            val prevSeg = if (routeChanged) null else lastMatchedSegment
            val snap = compute(route, lat, lon, prevSeg)
            lastRoute = route
            lastLat = lat
            lastLon = lon
            lastSnapshot = snap
            lastMatchedSegment = snap?.matchedSegmentIndex
            recomputeCount++
            return snap
        }
    }

    private data class SegmentMatch(
        val segmentIndex: Int,
        val t: Double,
        val distanceMeters: Double,
    )

    fun compute(
        route: ParsedRoute?,
        lat: Double,
        lon: Double,
        previousSegmentIndex: Int? = null,
        hysteresisMeters: Double = ASCENT_HYSTERESIS_METERS,
    ): ProgressSnapshot? = computeWithStats(route, lat, lon, previousSegmentIndex, hysteresisMeters).snapshot

    internal fun computeWithStats(
        route: ParsedRoute?,
        lat: Double,
        lon: Double,
        previousSegmentIndex: Int? = null,
        hysteresisMeters: Double = ASCENT_HYSTERESIS_METERS,
    ): ComputeStats {
        if (route == null || route.points.size < 2) return ComputeStats(null, 0, false)
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return ComputeStats(null, 0, false)
        }

        val pts = route.points
        val lastSeg = pts.size - 2
        val metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(lat)).coerceAtLeast(1e-6)

        var scanned = 0
        var didGlobal = false
        val chosen = if (previousSegmentIndex != null && previousSegmentIndex in 0..lastSeg) {
            val startSeg = (previousSegmentIndex - CONTINUITY_BACK_SEGMENTS).coerceAtLeast(0)
            val endSeg = findContinuityEndSegment(pts, previousSegmentIndex, lastSeg)
            scanned += (endSeg - startSeg + 1)
            val localBest = findNearestSegment(pts, lat, lon, metersPerDegLon, startSeg, endSeg)
            if (localBest.distanceMeters <= OFF_TRACK_THRESHOLD_METERS) {
                localBest
            } else {
                didGlobal = true
                scanned += (lastSeg + 1)
                val globalBest = findNearestSegment(pts, lat, lon, metersPerDegLon, 0, lastSeg)
                if (localBest.distanceMeters <= globalBest.distanceMeters + CONTINUITY_SLACK_METERS) {
                    localBest
                } else {
                    globalBest
                }
            }
        } else {
            didGlobal = true
            scanned += (lastSeg + 1)
            findNearestSegment(pts, lat, lon, metersPerDegLon, 0, lastSeg)
        }

        val a = pts[chosen.segmentIndex]
        val b = pts[chosen.segmentIndex + 1]
        val alongDist = a.cumulativeDistanceMeters + chosen.t * (b.cumulativeDistanceMeters - a.cumulativeDistanceMeters)
        val remainingDist = (route.totalDistanceMeters - alongDist).coerceAtLeast(0.0)
        val projEle = a.elevationMeters + chosen.t * (b.elevationMeters - a.elevationMeters)
        val remainingAscent = computeRemainingAscent(pts, chosen.segmentIndex + 1, projEle, hysteresisMeters)

        val snap = ProgressSnapshot(
            distanceFromTrackMeters = chosen.distanceMeters,
            offTrack = chosen.distanceMeters > OFF_TRACK_THRESHOLD_METERS,
            remainingDistanceMeters = remainingDist,
            remainingAscentMeters = remainingAscent,
            matchedSegmentIndex = chosen.segmentIndex,
        )
        return ComputeStats(snap, scanned, didGlobal)
    }

    private fun findContinuityEndSegment(pts: List<TrackPoint>, prevSeg: Int, lastSeg: Int): Int {
        val baseDist = pts[prevSeg].cumulativeDistanceMeters
        val targetDist = baseDist + CONTINUITY_FWD_MIN_METERS
        var end = (prevSeg + CONTINUITY_FWD_MIN_SEGMENTS).coerceAtMost(lastSeg)
        while (end < lastSeg && pts[end].cumulativeDistanceMeters < targetDist) {
            end++
        }
        return end
    }

    private fun findNearestSegment(
        pts: List<TrackPoint>,
        lat: Double,
        lon: Double,
        metersPerDegLon: Double,
        fromSeg: Int,
        toSeg: Int,
    ): SegmentMatch {
        var bestSeg = fromSeg
        var bestT = 0.0
        var bestDist = Double.POSITIVE_INFINITY

        for (i in fromSeg..toSeg) {
            val a = pts[i]
            val b = pts[i + 1]
            val ax = (a.lon - lon) * metersPerDegLon
            val ay = (a.lat - lat) * METERS_PER_DEG_LAT
            val bx = (b.lon - lon) * metersPerDegLon
            val by = (b.lat - lat) * METERS_PER_DEG_LAT
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq <= 1e-9) 0.0 else (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
            val projLat = a.lat + t * (b.lat - a.lat)
            val projLon = a.lon + t * (b.lon - a.lon)
            val d = GeoJsonRouteParser.haversineMeters(lat, lon, projLat, projLon)
            if (d < bestDist) {
                bestDist = d
                bestSeg = i
                bestT = t
            }
        }
        return SegmentMatch(bestSeg, bestT, bestDist)
    }

    private fun computeRemainingAscent(
        pts: List<TrackPoint>,
        nextPointIndex: Int,
        startElevation: Double,
        hysteresis: Double,
    ): Double {
        if (nextPointIndex >= pts.size) return 0.0
        val threshold = hysteresis.coerceAtLeast(0.0)
        var refEle = startElevation
        var gain = 0.0
        for (i in nextPointIndex until pts.size) {
            val ele = pts[i].elevationMeters
            val diff = ele - refEle
            if (diff >= threshold) {
                gain += diff
                refEle = ele
            } else if (-diff >= threshold) {
                refEle = ele
            }
        }
        return gain
    }
}

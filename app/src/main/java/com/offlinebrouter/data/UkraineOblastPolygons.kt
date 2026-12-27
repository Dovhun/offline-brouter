package com.offlinebrouter.data

import kotlin.math.cos

/**
 * Pure-JVM simplified boundary polygons (10–14 vertices each) for all 24 Ukrainian Oblasts + AR Crimea,
 * with Jordan ray-casting point-in-polygon and tight seam-only edge snapping.
 * Flat DoubleArray layout per region: [lat0, lon0, lat1, lon1, ...].
 */
object UkraineOblastPolygons {

    private const val SEAM_SNAP_MAX_DEG_SQ = 0.09 * 0.09 // ~8-10 km seam tolerance

    private val POLYGONS: List<Pair<String, DoubleArray>> = listOf(
        "ua_ternopil" to doubleArrayOf(
            50.23, 25.45, 50.21, 26.20, 49.90, 26.36, 49.55, 26.20, 49.20, 26.20,
            48.85, 26.24, 48.54, 26.40, 48.62, 25.90, 48.66, 25.55, 48.83, 25.25,
            49.00, 24.98, 49.22, 24.84, 49.45, 24.78, 49.68, 24.85, 49.92, 25.18, 50.15, 25.35,
        ),
        "ua_ivano_frankivsk" to doubleArrayOf(
            49.55, 24.48, 49.52, 24.76, 49.22, 24.82, 49.00, 24.96, 48.82, 25.24,
            48.66, 25.54, 48.46, 25.62, 48.18, 25.12, 47.73, 24.95, 48.05, 24.60,
            48.35, 24.25, 48.62, 23.85, 48.85, 23.58, 49.08, 23.78, 49.25, 24.15, 49.42, 24.30,
        ),
        "ua_lviv" to doubleArrayOf(
            50.56, 23.95, 50.45, 23.45, 50.00, 23.10, 49.55, 22.70, 49.10, 22.75,
            48.82, 22.90, 48.74, 23.45, 48.90, 23.62, 49.10, 23.80, 49.26, 24.16,
            49.43, 24.31, 49.56, 24.48, 49.58, 24.78, 49.70, 24.85, 49.93, 25.18,
            50.15, 25.38, 50.35, 25.15, 50.60, 24.35,
        ),
        "ua_zakarpattia" to doubleArrayOf(
            49.08, 22.55, 48.85, 22.88, 48.73, 23.45, 48.60, 23.85, 48.35, 24.24,
            48.03, 24.58, 47.90, 24.20, 47.97, 23.65, 48.10, 22.85, 48.42, 22.14, 48.88, 22.35,
        ),
        "ua_chernivtsi" to doubleArrayOf(
            48.64, 25.55, 48.60, 25.92, 48.53, 26.42, 48.62, 27.10, 48.47, 27.49,
            48.18, 26.75, 48.00, 26.05, 47.74, 24.98, 48.18, 25.13, 48.45, 25.60,
        ),
        "ua_volyn" to doubleArrayOf(
            51.92, 24.15, 51.88, 25.55, 51.55, 25.95, 50.85, 25.85, 50.34, 25.20,
            50.48, 24.75, 50.60, 24.35, 50.60, 24.05, 51.15, 23.75, 51.60, 23.62,
        ),
        "ua_rivne" to doubleArrayOf(
            51.94, 25.80, 51.92, 27.30, 51.45, 27.68, 50.85, 27.30, 50.45, 27.10,
            50.05, 26.45, 50.20, 26.15, 50.22, 25.42, 50.36, 25.18, 50.85, 25.85, 51.55, 25.95,
        ),
        "ua_khmelnytskyi" to doubleArrayOf(
            50.56, 26.45, 50.52, 27.20, 50.05, 27.85, 49.45, 27.82, 48.85, 27.60,
            48.48, 27.45, 48.60, 27.05, 48.54, 26.42, 48.85, 26.25, 49.20, 26.21,
            49.55, 26.21, 49.90, 26.37, 50.22, 26.22,
        ),
        "ua_zhytomyr" to doubleArrayOf(
            51.65, 27.70, 51.62, 29.25, 51.20, 29.45, 50.65, 29.60, 50.05, 29.55,
            49.65, 29.15, 49.68, 28.15, 50.05, 27.85, 50.52, 27.25, 50.85, 27.32, 51.45, 27.68,
        ),
        "ua_vinnytsia" to doubleArrayOf(
            49.85, 28.00, 49.66, 29.15, 49.45, 29.85, 48.95, 29.95, 48.45, 29.75,
            48.12, 28.85, 48.20, 28.25, 48.48, 27.55, 48.85, 27.62, 49.45, 27.84,
        ),
        "ua_kyiv" to doubleArrayOf(
            51.52, 29.40, 51.48, 30.60, 51.05, 30.95, 50.70, 31.85, 50.25, 32.15,
            49.85, 31.65, 49.55, 31.05, 49.20, 30.15, 49.45, 29.85, 49.66, 29.25,
            50.05, 29.55, 50.65, 29.60, 51.20, 29.45,
        ),
        "ua_chernihiv" to doubleArrayOf(
            52.36, 31.80, 52.32, 33.25, 51.85, 33.45, 51.15, 33.20, 50.55, 32.80,
            50.38, 32.20, 50.70, 31.85, 51.05, 30.95, 51.48, 30.60, 52.08, 30.90,
        ),
        "ua_cherkasy" to doubleArrayOf(
            50.22, 32.12, 49.85, 32.75, 49.30, 32.75, 48.95, 32.25, 48.52, 31.05,
            48.55, 30.05, 48.95, 29.75, 49.20, 30.15, 49.55, 31.05, 49.85, 31.65,
        ),
        "ua_kirovohrad" to doubleArrayOf(
            49.15, 32.30, 49.10, 33.30, 48.75, 33.85, 48.20, 33.50, 47.80, 32.45,
            47.85, 31.05, 48.15, 29.95, 48.52, 29.80, 48.52, 31.05, 48.95, 32.20,
        ),
        "ua_odesa" to doubleArrayOf(
            48.20, 29.85, 48.10, 30.55, 47.70, 31.05, 47.15, 31.15, 46.62, 31.15,
            46.42, 30.80, 46.05, 30.48, 45.42, 29.75, 45.22, 28.85, 45.45, 28.22,
            46.25, 28.95, 46.75, 29.95, 47.45, 29.35, 48.05, 29.05,
        ),
        "ua_mykolaiv" to doubleArrayOf(
            48.18, 30.55, 48.10, 31.95, 47.80, 32.65, 47.35, 33.10, 46.95, 32.95,
            46.60, 32.15, 46.50, 31.45, 46.62, 31.15, 47.15, 31.15, 47.70, 31.05,
        ),
        "ua_kherson" to doubleArrayOf(
            47.55, 33.45, 47.50, 34.45, 47.10, 34.95, 46.55, 35.15, 46.05, 34.85,
            46.12, 33.75, 46.05, 32.85, 46.45, 31.65, 46.62, 32.15, 46.95, 32.95, 47.35, 33.10,
        ),
        "ua_crimea" to doubleArrayOf(
            46.20, 33.70, 46.02, 34.80, 45.35, 36.60, 45.05, 36.45, 44.95, 35.40,
            44.40, 34.10, 44.42, 33.48, 45.20, 33.20, 45.42, 32.50, 45.95, 33.25,
        ),
        "ua_poltava" to doubleArrayOf(
            50.52, 33.30, 50.45, 34.85, 50.10, 35.35, 49.45, 35.40, 48.95, 34.55,
            48.80, 33.65, 49.15, 33.10, 49.30, 32.75, 49.85, 32.75, 50.25, 32.25, 50.42, 32.75,
        ),
        "ua_sumy" to doubleArrayOf(
            52.36, 33.50, 52.20, 34.45, 51.50, 34.55, 51.10, 35.45, 50.40, 35.55,
            50.18, 35.10, 50.45, 34.85, 50.52, 33.30, 51.15, 33.20, 51.85, 33.45,
        ),
        "ua_kharkiv" to doubleArrayOf(
            50.42, 35.60, 50.42, 37.45, 50.10, 38.05, 49.55, 37.95, 49.05, 37.65,
            48.62, 36.95, 48.65, 35.85, 49.10, 35.10, 49.55, 35.35, 50.10, 35.35,
        ),
        "ua_dnipro" to doubleArrayOf(
            49.10, 34.55, 49.05, 35.50, 48.65, 36.60, 48.10, 36.80, 47.95, 36.25,
            48.08, 35.40, 47.96, 35.02, 47.62, 34.60, 47.55, 33.45, 48.00, 33.15,
            48.45, 33.65, 48.80, 33.75,
        ),
        "ua_zaporizhzhia" to doubleArrayOf(
            48.08, 35.40, 47.95, 36.25, 47.85, 36.70, 47.35, 37.15, 46.75, 36.85,
            46.35, 35.45, 46.25, 34.95, 46.60, 35.10, 47.10, 34.95, 47.62, 34.60,
            47.96, 35.02,
        ),
        "ua_donetsk" to doubleArrayOf(
            49.15, 37.65, 48.95, 38.30, 48.45, 38.65, 47.85, 38.85, 47.10, 38.20,
            46.90, 37.30, 47.35, 37.15, 47.95, 36.68, 48.55, 36.75, 48.95, 37.25,
        ),
        "ua_luhansk" to doubleArrayOf(
            50.06, 38.10, 50.00, 39.45, 49.55, 40.15, 48.65, 40.05, 47.90, 39.85,
            47.85, 38.85, 48.45, 38.65, 48.95, 38.30, 49.35, 37.90, 49.85, 37.90,
        ),
    )

    fun findContainingOblastId(lat: Double, lon: Double): String? {
        for ((id, ring) in POLYGONS) {
            if (pointInPolygon(lat, lon, ring)) return id
        }
        return findNearestOnSeam(lat, lon)
    }

    internal fun pointInPolygon(lat: Double, lon: Double, ring: DoubleArray): Boolean {
        val count = ring.size / 2
        if (count < 3) return false
        var inside = false
        var j = count - 1
        for (i in 0 until count) {
            val yi = ring[i * 2]
            val xi = ring[i * 2 + 1]
            val yj = ring[j * 2]
            val xj = ring[j * 2 + 1]
            val intersects = ((yi > lat) != (yj > lat)) &&
                (lon < (xj - xi) * (lat - yi) / (yj - yi) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    private fun findNearestOnSeam(lat: Double, lon: Double): String? {
        val cosLat = cos(Math.toRadians(lat))
        var bestId: String? = null
        var bestDistSq = SEAM_SNAP_MAX_DEG_SQ
        for ((id, ring) in POLYGONS) {
            val dSq = minEdgeDistSq(lat, lon, cosLat, ring)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestId = id
            }
        }
        return bestId
    }

    private fun minEdgeDistSq(lat: Double, lon: Double, cosLat: Double, ring: DoubleArray): Double {
        val count = ring.size / 2
        var best = Double.POSITIVE_INFINITY
        var j = count - 1
        for (i in 0 until count) {
            val ay = ring[j * 2]; val ax = ring[j * 2 + 1] * cosLat
            val by = ring[i * 2]; val bx = ring[i * 2 + 1] * cosLat
            val py = lat; val px = lon * cosLat
            val dx = bx - ax; val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 0.0) (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val cx = ax + t * dx - px
            val cy = ay + t * dy - py
            val dSq = cx * cx + cy * cy
            if (dSq < best) best = dSq
            j = i
        }
        return best
    }
}

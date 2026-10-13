package app.scarpirates.nearby

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The little geodesy this layer needs, kept dependency-free so it runs in plain
 * JVM unit tests (no Android, no `Location`).
 */
object Geo {
    /** Mean earth radius; the same value Android's `Location.distanceBetween` uses. */
    private const val EARTH_RADIUS_M = 6_371_000.0

    private const val DEG_TO_RAD = 0.017453292519943295

    /** Great-circle distance in metres. */
    @JvmStatic
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val lat1Rad = lat1 * DEG_TO_RAD
        val lat2Rad = lat2 * DEG_TO_RAD
        val dLat = (lat2 - lat1) * DEG_TO_RAD
        val dLon = (lon2 - lon1) * DEG_TO_RAD
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1Rad) * cos(lat2Rad) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(a)))
    }

    /**
     * A lat/lon box that contains every point within [radiusMeters] of the origin,
     * as `[minLat, minLon, maxLat, maxLon]`.
     *
     * Used as the coarse store query; the exact circle test stays in
     * [NearbySearch] so the SQL stays a simple column range.
     */
    @JvmStatic
    fun boundingBox(lat: Double, lon: Double, radiusMeters: Double): DoubleArray {
        val latDelta = radiusMeters / EARTH_RADIUS_M / DEG_TO_RAD
        // Longitude degrees shrink with latitude; guard the near-pole case.
        val cosLat = cos(lat * DEG_TO_RAD)
        val lonDelta = if (cosLat < 1.0e-6) 180.0 else latDelta / cosLat
        return doubleArrayOf(
            max(-90.0, lat - latDelta),
            max(-180.0, lon - lonDelta),
            min(90.0, lat + latDelta),
            min(180.0, lon + lonDelta),
        )
    }
}
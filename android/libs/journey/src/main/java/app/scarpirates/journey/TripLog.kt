package app.scarpirates.journey

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.cos
import kotlin.math.hypot

/** A finished drive. No place of it is kept, only when it was and its numbers. */
data class Trip(
    val startUtcMs: Long,
    val distanceM: Double,
    val movingS: Double,
    val stoppedS: Double,
    val maxMps: Double,
) {
    /** While moving: the time at the lights is told apart. */
    val averageMps: Double get() = if (movingS > 0) distanceM / movingS else 0.0
}

/** Adds up the fixes of one drive. Times are milliseconds of a clock that never goes back. */
class TripMeter(private val startUtcMs: Long) {
    private var lastMs = 0L
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var distanceM = 0.0
    private var movingS = 0.0
    private var stoppedS = 0.0
    private var maxMps = 0.0

    /** Goes on with a drive of which only the numbers are left. */
    constructor(begun: Trip) : this(begun.startUtcMs) {
        distanceM = begun.distanceM
        movingS = begun.movingS
        stoppedS = begun.stoppedS
        maxMps = begun.maxMps
    }

    /** The fixes come once a second; the speed is the GPS's own, or null. */
    fun onFix(atMs: Long, lat: Double, lon: Double, speedMps: Double?, accuracyM: Double) {
        if (accuracyM > MAX_ACCURACY_M) return
        if (lastLat.isNaN()) {
            keep(atMs, lat, lon)
            return
        }
        val seconds = (atMs - lastMs) / 1000.0
        if (seconds <= 0) return
        val north = (lat - lastLat) * METERS_PER_DEGREE
        val east = (lon - lastLon) * METERS_PER_DEGREE * cos(Math.toRadians(lat))
        val moved = hypot(north, east)
        val speed = speedMps ?: (moved / seconds)
        if (speed < STANDING_MPS) {
            // The place stays: what a standing car seems to move is noise, and a slow crawl still adds up from here.
            stoppedS += seconds
            lastMs = atMs
            if (moved > CRAWL_M) {
                distanceM += moved
                keep(atMs, lat, lon)
            }
            return
        }
        // A jump: the place counts from here, the way to it does not.
        if (moved / seconds <= MAX_MPS) {
            distanceM += moved
            movingS += seconds
            if (speed <= MAX_MPS) maxMps = maxOf(maxMps, speed)
        }
        keep(atMs, lat, lon)
    }

    private fun keep(atMs: Long, lat: Double, lon: Double) {
        lastMs = atMs
        lastLat = lat
        lastLon = lon
    }

    /** Null when it was no drive worth keeping. */
    fun finish(): Trip? =
        if (distanceM < SHORTEST_M) null else Trip(startUtcMs, distanceM, movingS, stoppedS, maxMps)

    companion object {
        const val SHORTEST_M = 500.0
        private const val MAX_ACCURACY_M = 50.0
        private const val STANDING_MPS = 1.0
        private const val CRAWL_M = 25.0
        private const val MAX_MPS = 85.0
        private const val METERS_PER_DEGREE = 111_320.0
    }
}

/** Keeps the last [MAX_TRIPS] trips in a small text file, the newest first. Not for the main thread. */
class TripFile(private val file: File) {
    private val unfinished = File(file.path + ".tmp")

    /** The numbers of the drive going on, in case the app is closed before its end. */
    private val current = File(file.path + CURRENT)

    /** A damaged line is left out, the others stay. */
    fun read(): List<Trip> = try {
        file.readLines().mapNotNull(::parse)
    } catch (_: IOException) {
        emptyList()
    }

    /** Also ends the current one, which is the same: written twice after a crash it still counts once. */
    fun add(trip: Trip): List<Trip> {
        val trips = (listOf(trip) + read().filter { it.startUtcMs != trip.startUtcMs }).take(MAX_TRIPS)
        if (write(file, trips)) deleteCurrent()
        return trips
    }

    fun saveCurrent(trip: Trip) {
        write(current, listOf(trip))
    }

    /** The drive that was going on, and when it was last heard of, or null. */
    fun readCurrent(): Pair<Trip, Long>? = try {
        current.readLines().firstNotNullOfOrNull(::parse)?.let { it to current.lastModified() }
    } catch (_: IOException) {
        null
    }

    fun deleteCurrent() {
        current.delete()
    }

    private fun write(to: File, trips: List<Trip>): Boolean = try {
        FileOutputStream(unfinished).use {
            it.write(trips.joinToString("\n", transform = ::format).toByteArray())
            it.fd.sync()
        }
        unfinished.renameTo(to)
    } catch (_: IOException) {
        unfinished.delete()
        false
    }

    fun delete() {
        deleteCurrent()
        unfinished.delete()
        file.delete()
    }

    private fun format(trip: Trip) =
        with(trip) { listOf(VERSION, startUtcMs, distanceM, movingS, stoppedS, maxMps).joinToString(" ") }

    private fun parse(line: String): Trip? {
        val parts = line.split(' ')
        if (parts.size != 6 || parts[0] != VERSION) return null
        val start = parts[1].toLongOrNull() ?: return null
        val n = parts.drop(2).map { v -> v.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null }
        return Trip(start, n[0], n[1], n[2], n[3])
    }

    companion object {
        const val MAX_TRIPS = 200
        internal const val CURRENT = ".now"
        private const val VERSION = "1"
    }
}

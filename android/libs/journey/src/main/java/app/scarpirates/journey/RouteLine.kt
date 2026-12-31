package app.scarpirates.journey

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The route as a measured line, `[lat, lon, ...]`. Distances are in meters from its start. */
class RouteLine(private val points: DoubleArray) {
    /** A place beside the route: how far along it is, how far off, and on which side. */
    data class Place(val alongM: Double, val offsetM: Double, val isLeft: Boolean)

    private val count = points.size / 2
    private val along = DoubleArray(count)

    /** Bounds of each [BLOCK] segments, so that a far place needs no look at every segment. */
    private val blocks: Array<Box>

    init {
        for (i in 1 until count) {
            val scale = scaleAt(lat(i))
            along[i] = along[i - 1] + hypot((lon(i) - lon(i - 1)) * scale, (lat(i) - lat(i - 1)) * METERS_PER_DEGREE)
        }
        blocks = Array(if (count < 2) 0 else (count - 2) / BLOCK + 1) { b ->
            val box = Box()
            for (i in b * BLOCK..min(b * BLOCK + BLOCK, count - 1)) box.add(lat(i), lon(i))
            box
        }
    }

    val lengthM: Double get() = if (count == 0) 0.0 else along[count - 1]

    private fun lat(i: Int) = points[2 * i]
    private fun lon(i: Int) = points[2 * i + 1]

    /**
     * Where the car is. A route can use a road twice, there and back: [remainingM] to the end, as the navigation knows
     * it, tells which time it is. It may be rounded, or null.
     */
    fun projectCar(lat: Double, lon: Double, maxOffsetM: Double, remainingM: Double?): Place? {
        val near = remainingM?.let { remaining ->
            // Far distances come in whole kilometers or miles.
            val error = if (remaining < EXACT_M) EXACT_ERROR_M else ROUNDED_ERROR_M
            project(lat, lon, maxOffsetM, lengthM - remaining - error, lengthM - remaining + error)
        }
        return near ?: project(lat, lon, maxOffsetM)
    }

    /** Each time the route passes a place, not only the first. */
    fun projectAll(lat: Double, lon: Double, maxOffsetM: Double): List<Place> {
        val first = project(lat, lon, maxOffsetM) ?: return emptyList()
        // The next bend of a mountain road is close too, but it is another road.
        val reachM = minOf(maxOffsetM, first.offsetM + SAME_ROAD_M)
        return listOfNotNull(
            project(lat, lon, reachM, toM = first.alongM - APART_M),
            first,
            project(lat, lon, reachM, fromM = first.alongM + APART_M),
        )
    }

    /** The closest place on the route between [fromM] and [toM], or null if none is within [maxOffsetM]. */
    fun project(
        lat: Double,
        lon: Double,
        maxOffsetM: Double,
        fromM: Double = 0.0,
        toM: Double = Double.MAX_VALUE,
    ): Place? {
        val scale = scaleAt(lat)
        var best: Place? = null
        for (b in blocks.indices) {
            val first = b * BLOCK
            val last = min(first + BLOCK, count - 1)
            if (along[last] < fromM) continue
            if (along[first] > toM) break
            if (blocks[b].distanceM(lat, lon, scale) > (best?.offsetM ?: maxOffsetM)) continue
            for (i in first until last) {
                val dx = (lon(i + 1) - lon(i)) * scale
                val dy = (lat(i + 1) - lat(i)) * METERS_PER_DEGREE
                val px = (lon - lon(i)) * scale
                val py = (lat - lat(i)) * METERS_PER_DEGREE
                val square = dx * dx + dy * dy
                val t = if (square == 0.0) 0.0 else ((px * dx + py * dy) / square).coerceIn(0.0, 1.0)
                val at = along[i] + t * (along[i + 1] - along[i])
                if (at < fromM || at > toM) continue
                val offset = hypot(px - t * dx, py - t * dy)
                if (offset > maxOffsetM || best != null && offset >= best.offsetM) continue
                best = Place(at, offset, isLeft = dx * py - dy * px > 0)
            }
        }
        return best
    }

    /** Boxes that cover the route between the two distances with [marginM] around it, each for [stepM] of road. */
    fun boxes(fromM: Double, toM: Double, stepM: Double, marginM: Double): List<Box> {
        val out = ArrayList<Box>()
        var box: Box? = null
        var startM = 0.0
        for (i in 0 until count - 1) {
            if (along[i + 1] < fromM) continue
            if (along[i] > toM) break
            if (box == null || along[i] - startM >= stepM) {
                box = Box().also(out::add)
                startM = along[i]
            }
            box.add(lat(i), lon(i))
            box.add(lat(i + 1), lon(i + 1))
        }
        out.forEach { it.grow(marginM) }
        return out
    }

    class Box {
        var minLat = Double.MAX_VALUE
            private set
        var minLon = Double.MAX_VALUE
            private set
        var maxLat = -Double.MAX_VALUE
            private set
        var maxLon = -Double.MAX_VALUE
            private set

        internal fun add(lat: Double, lon: Double) {
            minLat = min(minLat, lat)
            maxLat = max(maxLat, lat)
            minLon = min(minLon, lon)
            maxLon = max(maxLon, lon)
        }

        internal fun grow(meters: Double) {
            val dLon = meters / scaleAt((minLat + maxLat) / 2)
            minLat -= meters / METERS_PER_DEGREE
            maxLat += meters / METERS_PER_DEGREE
            minLon -= dLon
            maxLon += dLon
        }

        internal fun distanceM(lat: Double, lon: Double, scale: Double): Double {
            val dx = max(0.0, max(minLon - lon, lon - maxLon)) * scale
            val dy = max(0.0, max(minLat - lat, lat - maxLat)) * METERS_PER_DEGREE
            return hypot(dx, dy)
        }
    }

    private companion object {
        const val BLOCK = 64
        const val EXACT_M = 9_500.0
        const val EXACT_ERROR_M = 300.0
        const val ROUNDED_ERROR_M = 1_000.0
        const val SAME_ROAD_M = 25.0
        const val APART_M = 1_000.0
        const val METERS_PER_DEGREE = 111_320.0

        fun scaleAt(lat: Double) = METERS_PER_DEGREE * max(0.01, abs(cos(Math.toRadians(lat))))
    }
}

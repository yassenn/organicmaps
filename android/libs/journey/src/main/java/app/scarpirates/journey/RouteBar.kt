package app.scarpirates.journey

/** Something on the route ahead that the bar shows; [priority] decides who stays when two are at one place. */
data class BarMark<T>(val alongM: Double, val priority: Int, val what: T)

/** The marks of the bar at their heights: 0 is the car at the bottom, 1 the end of the shown stretch at the top. */
data class BarView<T>(val marks: List<Pair<Float, BarMark<T>>>, val shownM: Double, val hasEnd: Boolean)

object RouteBar {
    /** The stretch shown at first; a tap shows the whole route. */
    const val NEAR_M = 20_000.0
    private const val SHORTEST_M = 1_000.0

    /**
     * @param minGap the smallest distance between two marks, as a part of the height, so that no icon covers another.
     */
    fun <T> layOut(marks: List<BarMark<T>>, currentM: Double, lengthM: Double, isWhole: Boolean, minGap: Float): BarView<T> {
        val leftM = (lengthM - currentM).coerceAtLeast(0.0)
        val shownM = (if (isWhole) leftM else minOf(leftM, NEAR_M)).coerceAtLeast(SHORTEST_M)
        val placed = ArrayList<Pair<Float, BarMark<T>>>()
        // The most important ones first, of equal ones the closest: the others give way.
        for (mark in marks.sortedWith(compareByDescending<BarMark<T>> { it.priority }.thenBy { it.alongM })) {
            val at = ((mark.alongM - currentM) / shownM).toFloat()
            if (at <= 0f || at > 1f) continue
            if (placed.none { kotlin.math.abs(it.first - at) < minGap }) placed += at to mark
        }
        return BarView(placed.sortedBy { it.first }, shownM, hasEnd = shownM >= leftM)
    }
}

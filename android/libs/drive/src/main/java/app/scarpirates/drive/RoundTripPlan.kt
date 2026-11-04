package app.scarpirates.drive

/** Minimal WGS84 coordinate pair, kept free of the native SDK so the plan parsing is JVM-testable. */
data class LatLon(val lat: Double, val lon: Double)

/**
 * A proposed round-trip loop as produced by the routing engine's round-trip planner: an ordered list
 * of via-points plus the planner's estimate of the loop length. The caller routes
 * start -> via... -> start through the normal router, so routing preferences (tolls/highways/eco/
 * vehicle) and offline behaviour are all preserved.
 */
data class RoundTripPlan(
    val waypoints: List<LatLon>,
    val approxLoopLengthM: Double,
) {
  /** True when the planner produced at least one via-point to route through. */
  val isUsable: Boolean get() = waypoints.isNotEmpty()

  companion object {
    /**
     * Parses the flattened native layout `[approxLoopLengthM, lat0, lon0, lat1, lon1, ...]`.
     *
     * @return the parsed plan, or null when [raw] is null or too short to hold the length plus at
     *     least one complete lat/lon via-point.
     */
    fun fromNative(raw: DoubleArray?): RoundTripPlan? {
      if (raw == null || raw.size < 3 || (raw.size - 1) % 2 != 0)
        return null

      val waypoints = ArrayList<LatLon>((raw.size - 1) / 2)
      var i = 1
      while (i + 1 < raw.size) {
        waypoints.add(LatLon(raw[i], raw[i + 1]))
        i += 2
      }
      return RoundTripPlan(waypoints, raw[0])
    }
  }
}

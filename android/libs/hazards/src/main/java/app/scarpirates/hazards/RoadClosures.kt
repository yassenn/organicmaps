package app.scarpirates.hazards

/**
 * Road closures handed to the car router, which then routes around them
 * (`Framework.nativeSetRoadClosures`). Works offline: the closures come from the on-device store
 * (DGT live incidents and the driver's own reports).
 */
object RoadClosures {
  /**
   * Per closure: 4 coordinates in [latLons] (fromLat, fromLon, toLat, toLon; both the same for a closed place), the
   * number of the closed road in [roads], or "" when it is unknown, and whether it is closed [bothWays]. The map
   * engine follows that road from one end to the other in the direction of travel.
   */
  class Result(@JvmField val latLons: DoubleArray, @JvmField val roads: Array<String>, @JvmField val bothWays: BooleanArray)

  /**
   * The position of a closed stretch is not used: it is the middle between the ends, off the road where it
   * bends, and the router would close whatever other road runs there. Empty when the driver switched closures off.
   */
  @JvmStatic
  fun of(hazards: List<Hazard>, enabled: Boolean): Result {
    val latLons = ArrayList<Double>()
    val roads = ArrayList<String>()
    val bothWays = ArrayList<Boolean>()
    fun add(from: List<Double>, to: List<Double>, road: String, isBothWays: Boolean) {
      latLons += listOf(from[0], from[1], to[0], to[1])
      roads += road
      bothWays += isBothWays
    }
    for (hazard in hazards) {
      if (!enabled || hazard.type != HazardType.CLOSURE) continue
      val isBothWays = hazard.isBothWays == true
      val points = hazard.line?.filter { it.size >= 2 }.orEmpty()
      if (points.size < 2) {
        val place = points.firstOrNull() ?: listOf(hazard.lat, hazard.lon)
        add(place, place, "", isBothWays)
      }
      for ((from, to) in points.zipWithNext()) {
        add(from, to, if (isBothWays || agrees(hazard.heading, from, to)) hazard.road.orEmpty() else "", isBothWays)
      }
    }
    return Result(latLons.toDoubleArray(), roads.toTypedArray(), bothWays.toBooleanArray())
  }

  /** False when the ends are given against the direction of travel: which carriageway is closed is then in doubt. */
  private fun agrees(heading: Int?, from: List<Double>, to: List<Double>): Boolean = heading == null ||
    HazardRouteFilter.headingDeltaDeg(heading.toDouble(), HazardRouteFilter.initialBearingDeg(from[0], from[1], to[0], to[1])) <=
    HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG
}

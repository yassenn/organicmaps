package app.scarpirates.hazards

/**
 * Road closures handed to the car router, which then routes around them
 * (`Framework.nativeSetRoadClosures`). Works offline: the closures come from the on-device store
 * (DGT live incidents and the driver's own reports).
 */
object RoadClosures {
  const val UNKNOWN = 0
  const val ONE_WAY = 1
  const val BOTH_WAYS = 2

  /**
   * Per closure: 4 coordinates in [latLons] (fromLat, fromLon, toLat, toLon; both the same for a closed place), the
   * number of the closed road in [roads], "" when it is unknown, and in [directions] which way is closed: [ONE_WAY]
   * is from the first end to the second. The map engine follows that road from one end to the other.
   */
  class Result(@JvmField val latLons: DoubleArray, @JvmField val roads: Array<String>, @JvmField val directions: IntArray)

  /**
   * The position of a closed stretch is not used: it is the middle between the ends, off the road where it
   * bends, and the router would close whatever other road runs there. The closures nearest to [near] (lat, lon), the
   * driver, come first. Empty when the driver switched closures off.
   */
  @JvmStatic
  @JvmOverloads
  fun of(hazards: List<Hazard>, enabled: Boolean, near: DoubleArray? = null): Result {
    val latLons = ArrayList<Double>()
    val roads = ArrayList<String>()
    val directions = ArrayList<Int>()
    fun add(from: List<Double>, to: List<Double>, hazard: Hazard, direction: Int) {
      latLons += listOf(from[0], from[1], to[0], to[1])
      roads += hazard.road.orEmpty()
      directions += direction
    }
    var closures = if (enabled) hazards.filter { it.type == HazardType.CLOSURE } else emptyList()
    if (near != null) closures = closures.sortedBy { WatchedZone.meters(near[0], near[1], it.lat, it.lon) }
    for (hazard in closures) {
      val points = hazard.line?.filter { it.size >= 2 }.orEmpty()
      if (points.size < 2) {
        val place = points.firstOrNull() ?: listOf(hazard.lat, hazard.lon)
        add(place, place, hazard, if (hazard.isBothWays == true) BOTH_WAYS else UNKNOWN)
      }
      for ((from, to) in points.zipWithNext()) add(from, to, hazard, direction(hazard, from, to))
    }
    return Result(latLons.toDoubleArray(), roads.toTypedArray(), directions.toIntArray())
  }

  private fun direction(hazard: Hazard, from: List<Double>, to: List<Double>): Int = when {
    hazard.isBothWays == true -> BOTH_WAYS
    hazard.isBothWays == null -> UNKNOWN
    // The ends are given against the direction of travel: which carriageway is closed is in doubt.
    hazard.heading != null && HazardRouteFilter.headingDeltaDeg(hazard.heading.toDouble(),
      HazardRouteFilter.initialBearingDeg(from[0], from[1], to[0], to[1])) > 90.0 -> UNKNOWN
    else -> ONE_WAY
  }
}

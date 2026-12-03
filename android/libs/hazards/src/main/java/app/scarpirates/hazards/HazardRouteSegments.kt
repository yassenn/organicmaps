package app.scarpirates.hazards

/**
 * Direction arrows for cameras with a known heading (parked, see HazardLayerController).
 * The red "enforced segment" band that used to live here is replaced by recolouring the route
 * line itself (HazardRouteHighlights -> Framework.nativeSetRouteHighlights).
 */
internal object HazardRouteSegments {
  private const val M_PER_DEG_LAT = 111_320.0

  /** Enforcement coverage, metres upstream of the camera, per type (0 = not a camera). */
  @JvmStatic
  fun coverageFor(type: HazardType): Double = when (type) {
    HazardType.FIXED_CAMERA -> 150.0
    HazardType.MOBILE_CAMERA -> 200.0
    HazardType.RED_LIGHT_CAMERA -> 60.0
    else -> 0.0
  }

  /** Flattened polylines + per-line point counts, ready for Framework.nativeSetHazardSegments. */
  class Result(@JvmField val latlons: DoubleArray, @JvmField val linePointCounts: IntArray)

  /** Nothing to draw. */
  @JvmStatic
  fun empty(): Result = Result(DoubleArray(0), IntArray(0))

  /** Direction-arrow size, metres: shaft from the camera along its heading, and barb length. */
  private const val ARROW_SHAFT_M = 45.0
  private const val ARROW_BARB_M = 16.0
  private const val ARROW_BARB_DEG = 150.0

  /**
   * Small arrow at every camera with a known heading, pointing the way it monitors: a shaft from
   * the camera along the heading plus a two-barb head (two polylines per camera).
   */
  @JvmStatic
  fun buildArrows(hazards: List<Hazard>): Result {
    val coords = ArrayList<Double>()
    val counts = ArrayList<Int>()
    for (h in hazards) {
      if (coverageFor(h.type) <= 0.0) continue
      val heading = (h.heading ?: continue).toDouble()
      val tip = offset(h.lat, h.lon, heading, ARROW_SHAFT_M)
      val left = offset(tip[0], tip[1], heading + ARROW_BARB_DEG, ARROW_BARB_M)
      val right = offset(tip[0], tip[1], heading - ARROW_BARB_DEG, ARROW_BARB_M)
      // Shaft: camera -> tip.
      coords.add(h.lat); coords.add(h.lon); coords.add(tip[0]); coords.add(tip[1])
      counts.add(2)
      // Head: left barb -> tip -> right barb.
      coords.add(left[0]); coords.add(left[1]); coords.add(tip[0]); coords.add(tip[1])
      coords.add(right[0]); coords.add(right[1])
      counts.add(3)
    }
    return Result(coords.toDoubleArray(), counts.toIntArray())
  }

  /** Point [metres] from (lat, lon) along compass [bearingDeg]; returns [lat, lon]. */
  @JvmStatic
  fun offset(lat: Double, lon: Double, bearingDeg: Double, metres: Double): DoubleArray {
    val b = Math.toRadians(bearingDeg)
    val dLat = metres * Math.cos(b) / M_PER_DEG_LAT
    val dLon = metres * Math.sin(b) / (M_PER_DEG_LAT * Math.cos(Math.toRadians(lat)))
    return doubleArrayOf(lat + dLat, lon + dLon)
  }
}

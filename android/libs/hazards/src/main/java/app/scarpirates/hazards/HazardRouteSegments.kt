package app.scarpirates.hazards

/**
 * Builds the red "enforced segment" overlay for the active route (WS4b Stage 1).
 *
 * For every camera-type hazard lying near the route, it takes the stretch of route of
 * [coverageFor] metres immediately *before* the camera — the approach direction — and emits
 * it as a red polyline. Stage 1 approximates the road by the route polyline itself; Stage 2
 * will snap to the road graph and use real per-model ranges / Tramo section lengths.
 */
internal object HazardRouteSegments {
  /** Max perpendicular distance from the route for a hazard to count as on-route, metres. */
  private const val CORRIDOR_M = 75.0
  /** Ignore bands shorter than this (degenerate: camera at the route start), metres. */
  private const val MIN_BAND_M = 3.0
  private const val M_PER_DEG_LAT = 111_320.0

  /** Default enforcement coverage, metres upstream of the camera, per type (0 = no band). */
  @JvmStatic
  fun coverageFor(type: HazardType): Double = when (type) {
    HazardType.FIXED_CAMERA -> 80.0
    HazardType.MOBILE_CAMERA -> 120.0
    HazardType.RED_LIGHT_CAMERA -> 40.0
    else -> 0.0
  }

  /** Flattened polylines + per-line point counts, ready for Framework.nativeSetHazardSegments. */
  class Result(@JvmField val latlons: DoubleArray, @JvmField val linePointCounts: IntArray)

  @JvmStatic
  fun build(hazards: List<Hazard>, routeLatLon: DoubleArray): Result {
    val n = routeLatLon.size / 2
    if (n < 2) return Result(DoubleArray(0), IntArray(0))

    // Local equirectangular projection — accurate over a single route. Points are [lat, lon].
    val mPerDegLon = M_PER_DEG_LAT * Math.cos(Math.toRadians(routeLatLon[0]))
    fun x(i: Int) = routeLatLon[2 * i + 1] * mPerDegLon // longitude
    fun y(i: Int) = routeLatLon[2 * i] * M_PER_DEG_LAT // latitude

    val cum = DoubleArray(n)
    for (i in 1 until n) cum[i] = cum[i - 1] + Math.hypot(x(i) - x(i - 1), y(i) - y(i - 1))

    val coords = ArrayList<Double>()
    val counts = ArrayList<Int>()
    for (h in hazards) {
      val coverage = coverageFor(h.type)
      if (coverage <= 0.0) continue

      val hx = h.lon * mPerDegLon
      val hy = h.lat * M_PER_DEG_LAT
      var bestDist = Double.MAX_VALUE
      var bestAlong = 0.0
      for (i in 0 until n - 1) {
        val ax = x(i); val ay = y(i)
        val dx = x(i + 1) - ax; val dy = y(i + 1) - ay
        val len2 = dx * dx + dy * dy
        val t = (if (len2 <= 1e-9) 0.0 else ((hx - ax) * dx + (hy - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val d = Math.hypot(hx - (ax + dx * t), hy - (ay + dy * t))
        if (d < bestDist) {
          bestDist = d
          bestAlong = cum[i] + Math.sqrt(len2) * t
        }
      }
      if (bestDist > CORRIDOR_M) continue

      val from = (bestAlong - coverage).coerceAtLeast(0.0)
      if (bestAlong - from < MIN_BAND_M) continue

      val line = subPolyline(routeLatLon, n, cum, from, bestAlong)
      if (line.size >= 2) {
        for (p in line) { coords.add(p[0]); coords.add(p[1]) }
        counts.add(line.size)
      }
    }
    return Result(coords.toDoubleArray(), counts.toIntArray())
  }

  /** Route points ([lat, lon] pairs) whose along-distance is in [from, to], ends interpolated. */
  private fun subPolyline(route: DoubleArray, n: Int, cum: DoubleArray, from: Double, to: Double):
    List<DoubleArray> {
    val out = ArrayList<DoubleArray>()
    out.add(interpolate(route, n, cum, from) ?: doubleArrayOf(route[0], route[1]))
    for (i in 0 until n) if (cum[i] > from && cum[i] < to) out.add(doubleArrayOf(route[2 * i], route[2 * i + 1]))
    val last = 2 * (n - 1)
    out.add(interpolate(route, n, cum, to) ?: doubleArrayOf(route[last], route[last + 1]))
    return out
  }

  /** Point at along-distance [target] ([lat, lon]), or null at/edge of the polyline. */
  private fun interpolate(route: DoubleArray, n: Int, cum: DoubleArray, target: Double): DoubleArray? {
    if (target <= cum[0] || target >= cum[n - 1]) return null
    for (i in 1 until n) {
      if (cum[i] >= target) {
        val span = cum[i] - cum[i - 1]
        val f = if (span <= 1e-9) 0.0 else (target - cum[i - 1]) / span
        return doubleArrayOf(
          route[2 * (i - 1)] + (route[2 * i] - route[2 * (i - 1)]) * f,
          route[2 * (i - 1) + 1] + (route[2 * i + 1] - route[2 * (i - 1) + 1]) * f,
        )
      }
    }
    return null
  }
}
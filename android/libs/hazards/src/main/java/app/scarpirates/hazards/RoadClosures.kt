package app.scarpirates.hazards

/**
 * Road closures handed to the car router, which then routes around the closed road segments
 * (`Framework.nativeSetRoadClosures`). Works offline: the closures come from the on-device store
 * (DGT live incidents and the driver's own reports).
 */
object RoadClosures {
  /** The number of the road at a place, for one driven at that bearing (degrees); empty when it is not sure. */
  fun interface RoadNumbers {
    fun at(lat: Double, lon: Double, bearingDeg: Double): String?
  }

  /** Between the ends of a closed stretch: a point every so many metres, so many at most. */
  private const val STEP_M = 500.0
  private const val MAX_INNER_POINTS = 20

  /**
   * Flat `[lat0, lon0, lat1, lon1, …]` of every point to block: each closure's position or, for a
   * closed stretch, its ends, and the points between them where [roadNumbers] says that the closed road
   * runs there: a side road can lead into the middle of it. The stretch is known by its ends only, so
   * where it bends those points lie beside it, and the router would close whatever other road is there.
   * Empty when the driver switched closures off.
   */
  @JvmStatic
  @JvmOverloads
  fun latLons(hazards: List<Hazard>, enabled: Boolean, roadNumbers: RoadNumbers? = null): DoubleArray {
    if (!enabled) return DoubleArray(0)
    val points = ArrayList<Double>()
    for (hazard in hazards) {
      if (hazard.type != HazardType.CLOSURE) continue
      val line = hazard.line?.filter { it.size >= 2 }.orEmpty()
      for (point in line.ifEmpty { listOf(listOf(hazard.lat, hazard.lon)) }) {
        points += point[0]
        points += point[1]
      }
      if (roadNumbers != null) addInner(points, hazard, line, roadNumbers)
    }
    return points.toDoubleArray()
  }

  private fun addInner(points: MutableList<Double>, hazard: Hazard, line: List<List<Double>>, roadNumbers: RoadNumbers) {
    val refs = WatchedZone.refsFor(hazard, hazard.road)
    if (refs.isEmpty()) return
    for ((a, b) in line.zipWithNext()) {
      val pieces = Math.ceil(WatchedZone.meters(a[0], a[1], b[0], b[1]) / STEP_M).toInt().coerceAtMost(MAX_INNER_POINTS + 1)
      val bearing = (HazardRouteFilter.initialBearingDeg(a[0], a[1], b[0], b[1]) + 360.0) % 360.0
      for (i in 1 until pieces) {
        val lat = a[0] + (b[0] - a[0]) * i / pieces
        val lon = a[1] + (b[1] - a[1]) * i / pieces
        if (WatchedZone.refsFor(hazard, roadNumbers.at(lat, lon, bearing)).none { it in refs }) continue
        points += lat
        points += lon
      }
    }
  }
}

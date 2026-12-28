package app.scarpirates.hazards

/**
 * Road closures handed to the car router, which then routes around the closed road segments
 * (`Framework.nativeSetRoadClosures`). Works offline: the closures come from the on-device store
 * (DGT live incidents and the driver's own reports).
 */
object RoadClosures {
  /**
   * Flat `[lat0, lon0, lat1, lon1, …]` of every point to block: each closure's position or, for a
   * closed stretch, its ends. The position of a stretch is the middle between them: off the road where
   * it bends, and the router would close whatever other road runs there. Empty when the driver switched closures off.
   */
  @JvmStatic
  fun latLons(hazards: List<Hazard>, enabled: Boolean): DoubleArray {
    if (!enabled) return DoubleArray(0)
    val points = ArrayList<Double>()
    for (hazard in hazards) {
      if (hazard.type != HazardType.CLOSURE) continue
      val ends = hazard.line?.filter { it.size >= 2 }.orEmpty()
      for (point in ends.ifEmpty { listOf(listOf(hazard.lat, hazard.lon)) }) {
        points += point[0]
        points += point[1]
      }
    }
    return points.toDoubleArray()
  }
}

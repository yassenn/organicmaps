package app.scarpirates.hazards

/**
 * Road closures handed to the car router, which then routes around the closed road segments
 * (`Framework.nativeSetRoadClosures`). Works offline: the closures come from the on-device store
 * (DGT live incidents and the driver's own reports).
 */
object RoadClosures {
  /**
   * Flat `[lat0, lon0, lat1, lon1, …]` of every point to block: each closure's position and, for a
   * closed stretch, both of its ends. Empty when the driver switched closures off.
   */
  @JvmStatic
  fun latLons(hazards: List<Hazard>, enabled: Boolean): DoubleArray {
    if (!enabled) return DoubleArray(0)
    val points = ArrayList<Double>()
    for (hazard in hazards) {
      if (hazard.type != HazardType.CLOSURE) continue
      points += hazard.lat
      points += hazard.lon
      hazard.line?.forEach { point ->
        if (point.size >= 2) {
          points += point[0]
          points += point[1]
        }
      }
    }
    return points.toDoubleArray()
  }
}

package app.scarpirates.hazards

/**
 * An average-speed section: a fixed camera whose `line` runs from the entry to the exit. The row's own
 * point is somewhere else, for DGT sections the middle between the two ends, off the road where it bends.
 * What the driver must hear of is the entry.
 */
internal object CameraSection {
  /** A row whose own point is this close to the entry warns well enough as it is. */
  private const val AT_ENTRY_M = 150.0

  /** [h] placed at its entry and heading for its exit; null when it is no section or stands at the entry already. */
  fun atEntry(h: Hazard): Hazard? {
    if (h.type != HazardType.FIXED_CAMERA) return null
    val line = h.line ?: return null
    if (line.size < 2 || !LineBounds.isUsable(line)) return null
    val from = line.first()
    val to = line.last()
    if (from[0] == to[0] && from[1] == to[1]) return null
    if (WatchedZone.meters(from[0], from[1], h.lat, h.lon) <= AT_ENTRY_M) return null
    val bearing = HazardRouteFilter.initialBearingDeg(from[0], from[1], to[0], to[1])
    return h.copy(lat = from[0], lon = from[1], heading = Math.floorMod(Math.round(bearing).toInt(), 360), isSectionEntry = true)
  }
}

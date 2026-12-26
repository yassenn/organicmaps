package app.scarpirates.hazards

/**
 * Follows the hazards the driver was warned about until they no longer matter. [HazardAlertEngine]
 * says once that a hazard is ahead; this keeps its distance current and forgets it when it is passed,
 * left behind or no longer applies. It never decides what to warn about.
 *
 * Pure logic, safe to call from any thread.
 */
internal class HazardWarningTracker {
  private class Tracked(var alert: HazardAlert) {
    /** Metres from the hazard's point, or from the area of a zone (0 inside). */
    var startOffM = Double.NaN
    var closestOffM = Double.MAX_VALUE
    var entered = false
  }

  private val tracked = LinkedHashMap<String, Tracked>()
  private var bearing: Double? = null
  private var bearingFrom: HazardFix? = null

  /** The warning to show, with its distance at the last fix: the nearest exact place, else the nearest zone. */
  @get:Synchronized
  val current: HazardAlert?
    get() = tracked.values.map { it.alert }.minWithOrNull(compareBy({ it.zoneLengthM != null }, { it.distanceM }))

  /**
   * One location fix, with the warning the engine raised for it, if any. Hazards for which [applies]
   * is false (switched off, other side, gone from the database) are dropped.
   */
  @Synchronized
  fun onFix(fix: HazardFix, alert: HazardAlert?, applies: (Hazard) -> Boolean) {
    updateBearing(fix)
    if (alert != null) tracked[alert.hazard.id] = Tracked(alert)
    tracked.values.removeAll { !applies(it.alert.hazard) || isOver(it, fix) }
  }

  @Synchronized
  fun remove(hazardId: String) {
    tracked.remove(hazardId)
  }

  @Synchronized
  fun clear() {
    tracked.clear()
    bearing = null
    bearingFrom = null
  }

  /** The GPS bearing, else the one between fixes; kept while the car stands still. */
  private fun updateBearing(fix: HazardFix) {
    val from = bearingFrom
    if (fix.headingDeg != null) bearing = fix.headingDeg
    else if (from != null) {
      if (WatchedZone.meters(from.lat, from.lon, fix.lat, fix.lon) < MIN_BEARING_DISTANCE_M) return
      bearing = HazardRouteFilter.initialBearingDeg(from.lat, from.lon, fix.lat, fix.lon)
    }
    bearingFrom = fix
  }

  /** Updates [t] to the fix; true when its hazard is behind the driver for good. */
  private fun isOver(t: Tracked, fix: HazardFix): Boolean {
    val hazard = t.alert.hazard
    val ends = if (t.alert.zoneLengthM != null) WatchedZone.ends(hazard) else null
    if (ends != null) return isZoneOver(t, fix, hazard.line!!, ends)

    val distance = WatchedZone.meters(fix.lat, fix.lon, hazard.lat, hazard.lon)
    t.alert = t.alert.copy(distanceM = distance)
    if (distance <= AT_POINT_M && isBehind(fix, hazard.lat, hazard.lon)) return true
    return isLeftBehind(t, fix, distance, hazard.lat, hazard.lon)
  }

  private fun isZoneOver(
    t: Tracked,
    fix: HazardFix,
    line: List<List<Double>>,
    ends: Pair<List<Double>, List<Double>>,
  ): Boolean {
    val (entry, exit) = if (t.alert.zoneForward) ends else ends.second to ends.first
    val length = WatchedZone.lengthM(t.alert.hazard)
    val here = WatchedZone.project(line, fix.lat, fix.lon)
    // Only two ends known: the road bends somewhere inside the circle around them (as in the engine).
    val off = if (line.size == 2)
      maxOf(0.0, WatchedZone.meters(fix.lat, fix.lon, (entry[0] + exit[0]) / 2, (entry[1] + exit[1]) / 2) - length / 2)
    else here.distanceM
    if (off <= (if (line.size == 2) 0.0 else ZONE_CORRIDOR_M)) t.entered = true

    val left = if (t.alert.zoneForward) length - here.alongM else here.alongM
    t.alert = t.alert.copy(
      distanceM = if (t.entered) 0.0 else WatchedZone.meters(fix.lat, fix.lon, entry[0], entry[1]),
      zoneLengthM = left,
    )
    if (!t.entered) return isLeftBehind(t, fix, off, entry[0], entry[1])
    val atExit = left <= AT_POINT_M &&
      (WatchedZone.meters(fix.lat, fix.lon, exit[0], exit[1]) <= ZONE_CORRIDOR_M || isBehind(fix, exit[0], exit[1]))
    return atExit || off > LEFT_M
  }

  /** The driver turned off before reaching the hazard, or passed it at some distance. */
  private fun isLeftBehind(t: Tracked, fix: HazardFix, offM: Double, lat: Double, lon: Double): Boolean {
    if (t.startOffM.isNaN()) t.startOffM = offM
    t.closestOffM = minOf(t.closestOffM, offM)
    // A bend can point the car away from a hazard that is still ahead: some way has to follow.
    return offM > t.startOffM + LEFT_M || (offM > t.closestOffM + AWAY_M && isBehind(fix, lat, lon))
  }

  private fun isBehind(fix: HazardFix, lat: Double, lon: Double): Boolean {
    val travel = bearing ?: return false
    return HazardRouteFilter.headingDeltaDeg(travel, HazardRouteFilter.initialBearingDeg(fix.lat, fix.lon, lat, lon)) > 90.0
  }

  private companion object {
    const val MIN_BEARING_DISTANCE_M = 5.0
    /** This close and behind the driver: passed. */
    const val AT_POINT_M = 50.0
    const val AWAY_M = 100.0
    const val LEFT_M = 200.0
    const val ZONE_CORRIDOR_M = 150.0
  }
}

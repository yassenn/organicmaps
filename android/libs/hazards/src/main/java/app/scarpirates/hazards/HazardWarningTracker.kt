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
    var fixesOffZone = 0
  }

  private val tracked = LinkedHashMap<String, Tracked>()
  private var bearing: Double? = null
  private var bearingFrom: HazardFix? = null
  private var lastFix: HazardFix? = null

  /** The warning to show, with its distance at the last fix: the nearest exact place, else the nearest zone. */
  @get:Synchronized
  val current: HazardAlert?
    get() = tracked.values.map { it.alert }.minWithOrNull(compareBy({ it.zoneLengthM != null }, { it.distanceM }))

  /**
   * One location fix, with the warning the engine raised for it, if any. Hazards for which [applies]
   * is false (switched off, other side, gone from the database) are dropped.
   */
  fun onFix(fix: HazardFix, alert: HazardAlert?, applies: (Hazard) -> Boolean) {
    // Asks the database: not under the lock, which the main thread takes too.
    val gone = hazards().filterNot(applies)
    val raised = alert?.takeIf { applies(it.hazard) }
    synchronized(this) {
      if (tracked.isEmpty()) forgetWay() // fixes are not fed while there is nothing to follow
      updateBearing(fix)
      gone.forEach { tracked.remove(it.id) }
      if (raised != null) tracked[raised.hazard.id] = Tracked(raised)
      tracked.values.removeAll { isOver(it, fix) }
      lastFix = fix
    }
  }

  @Synchronized
  private fun hazards(): List<Hazard> = tracked.values.map { it.alert.hazard }

  private fun forgetWay() {
    bearing = null
    bearingFrom = null
    lastFix = null
  }

  @Synchronized
  fun remove(hazardId: String) {
    tracked.remove(hazardId)
  }

  @Synchronized
  fun clear() {
    tracked.clear()
    forgetWay()
  }

  /** The GPS bearing, else the one between fixes; kept while the car stands still. */
  private fun updateBearing(fix: HazardFix) {
    val from = bearingFrom
    // Standing still, the position drifts: that is not a direction of travel.
    if (fix.headingDeg == null && fix.speedMps != null && fix.speedMps < MIN_BEARING_SPEED_MPS) {
      bearingFrom = null
      return
    }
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
    // Fixes can be 100 m apart: what counts is how close the way between them came.
    lastFix?.let { from ->
      val way = WatchedZone.project(from.lat, from.lon, fix.lat, fix.lon, hazard.lat, hazard.lon)
      t.closestOffM = minOf(t.closestOffM, way.distanceM)
    }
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
    t.fixesOffZone = if (off > LEFT_M) t.fixesOffZone + 1 else 0
    return atExit || t.fixesOffZone > 1 // one bad position does not end a zone
  }

  /** The driver turned off before reaching the hazard, or passed it at some distance. */
  private fun isLeftBehind(t: Tracked, fix: HazardFix, offM: Double, lat: Double, lon: Double): Boolean {
    if (t.startOffM.isNaN()) t.startOffM = offM
    t.closestOffM = minOf(t.closestOffM, offM)
    // A bend or a roundabout can point the car away from a hazard that is still ahead: some way has
    // to follow, less of it the closer the car has been.
    val away = when {
      t.closestOffM <= AT_POINT_M -> 15.0
      t.closestOffM <= NEAR_POINT_M -> 40.0
      else -> 100.0
    }
    return offM > t.startOffM + LEFT_M || (offM > t.closestOffM + away && isBehind(fix, lat, lon))
  }

  private fun isBehind(fix: HazardFix, lat: Double, lon: Double): Boolean {
    val travel = bearing ?: return false
    return HazardRouteFilter.headingDeltaDeg(travel, HazardRouteFilter.initialBearingDeg(fix.lat, fix.lon, lat, lon)) > 90.0
  }

  private companion object {
    const val MIN_BEARING_DISTANCE_M = 5.0
    const val MIN_BEARING_SPEED_MPS = 2.0
    const val AT_POINT_M = 50.0
    const val NEAR_POINT_M = 150.0
    const val LEFT_M = 200.0
    const val ZONE_CORRIDOR_M = 150.0
  }
}

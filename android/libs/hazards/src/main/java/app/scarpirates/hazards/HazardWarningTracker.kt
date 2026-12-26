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
    /** Metres driven since the alert, and how they went along the line of a zone. */
    var drivenM = 0.0
    val way = ArrayList<Along>()
  }

  private class Along(val drivenM: Double, val alongM: Double)

  private val tracked = LinkedHashMap<String, Tracked>()
  private var bearing: Double? = null
  private var bearingFrom: HazardFix? = null
  private var lastFix: HazardFix? = null
  private var lastFixAtMs = 0L

  /** The warning to show, with its distance at the last fix: the nearest exact place, else the nearest zone. */
  @get:Synchronized
  val current: HazardAlert?
    get() = tracked.values.map { it.alert }.minWithOrNull(compareBy({ it.zoneLengthM != null }, { it.distanceM }))

  /**
   * One location fix, with the warning the engine raised for it, if any. Hazards for which [applies]
   * is false (switched off, other side, gone from the database) are dropped, and all of them after
   * a long time without a fix.
   */
  fun onFix(fix: HazardFix, alert: HazardAlert?, atMillis: Long, applies: (Hazard) -> Boolean) {
    // Asks the database: not under the lock, which the main thread takes too.
    val gone = hazards().filterNot(applies)
    val raised = alert?.takeIf { applies(it.hazard) }
    synchronized(this) {
      if (atMillis - lastFixAtMs > NEW_TRIP_MS) tracked.clear()
      lastFixAtMs = atMillis
      if (tracked.isEmpty()) forgetWay() // fixes are not fed while there is nothing to follow
      updateBearing(fix)
      val from = lastFix
      if (from != null && !isStanding(fix)) {
        val driven = WatchedZone.meters(from.lat, from.lon, fix.lat, fix.lon)
        tracked.values.forEach { it.drivenM += driven }
      }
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
    if (fix.headingDeg == null && isStanding(fix)) {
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

  /** Standing still, the position drifts: that is not a way driven. */
  private fun isStanding(fix: HazardFix) = fix.speedMps != null && fix.speedMps < MIN_BEARING_SPEED_MPS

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
    val length = WatchedZone.lengthM(t.alert.hazard)
    val here = WatchedZone.project(line, fix.lat, fix.lon)
    val toFirst = WatchedZone.meters(fix.lat, fix.lon, ends.first[0], ends.first[1])
    val toLast = WatchedZone.meters(fix.lat, fix.lon, ends.second[0], ends.second[1])
    // Only two ends known: the road bends somewhere between them.
    val isChord = line.size == 2

    var forward = t.alert.zoneForward
    var left = if (forward) length - here.alongM else here.alongM
    if (!t.entered) t.entered = if (isChord) left < length - AT_POINT_M else here.distanceM <= ZONE_CORRIDOR_M
    if (!t.entered) {
      val (entry, toEntry) = if (forward) ends.first to toFirst else ends.second to toLast
      t.alert = t.alert.copy(distanceM = toEntry, zoneLengthM = left)
      // The road may start off across the line between the two ends.
      return isLeftBehind(t, fix, here.distanceM, entry[0], entry[1], minAwayM = if (isChord) 300.0 else 100.0)
    }

    var isAstray = false
    t.way.add(Along(t.drivenM, here.alongM))
    if (isGoing(t.way, forward = !forward)) {
      forward = !forward // turned round
      left = length - left
      t.way.clear()
    } else if (isChord) {
      while (t.way.size > 1 && t.drivenM - t.way[1].drivenM >= PROGRESS_M) t.way.removeAt(0)
      val from = t.way.first()
      val driven = t.drivenM - from.drivenM
      isAstray = driven >= PROGRESS_M && Math.abs(here.alongM - from.alongM) < MIN_ADVANCE * driven
    } else {
      while (t.way.size > 1 && t.drivenM - t.way[1].drivenM >= TURNED_M) t.way.removeAt(0)
    }
    t.alert = t.alert.copy(distanceM = 0.0, zoneLengthM = left, zoneForward = forward)

    val (exit, toExit) = if (forward) ends.second to toLast else ends.first to toFirst
    if (left <= AT_POINT_M && (toExit <= ZONE_CORRIDOR_M || isBehind(fix, exit[0], exit[1]))) return true
    val isOff = if (isChord) toFirst + toLast > CHORD_SLACK * length + 2 * LEFT_M else here.distanceM > LEFT_M
    t.fixesOffZone = if (isOff) t.fixesOffZone + 1 else 0
    return isAstray || t.fixesOffZone > 1 // one bad position does not end a zone
  }

  /** The last [TURNED_M] driven went along the zone's line in the given direction. */
  private fun isGoing(way: List<Along>, forward: Boolean): Boolean {
    val now = way.last()
    val from = way.lastOrNull { now.drivenM - it.drivenM >= TURNED_M } ?: return false
    val advance = if (forward) now.alongM - from.alongM else from.alongM - now.alongM
    return advance >= MIN_ADVANCE * (now.drivenM - from.drivenM)
  }

  /** The driver turned off before reaching the hazard, or passed it at some distance. */
  private fun isLeftBehind(
    t: Tracked,
    fix: HazardFix,
    offM: Double,
    lat: Double,
    lon: Double,
    minAwayM: Double = 0.0,
  ): Boolean {
    if (t.startOffM.isNaN()) t.startOffM = offM
    t.closestOffM = minOf(t.closestOffM, offM)
    // A bend or a roundabout can point the car away from a hazard that is still ahead: some way has
    // to follow, less of it the closer the car has been.
    val away = when {
      t.closestOffM <= AT_POINT_M -> 15.0
      t.closestOffM <= NEAR_POINT_M -> 60.0
      else -> 100.0
    }
    return offM > t.startOffM + LEFT_M || (offM > t.closestOffM + maxOf(away, minAwayM) && isBehind(fix, lat, lon))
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
    /** Room for the bends of a road known by its two ends, and share of the way that must be progress: as in [RoutePath]. */
    const val CHORD_SLACK = 1.15
    const val MIN_ADVANCE = 0.6
    const val PROGRESS_M = 2_000.0
    const val TURNED_M = 400.0
    const val NEW_TRIP_MS = 10 * 60_000L
  }
}

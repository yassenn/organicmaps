package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.cos

/**
 * Per-type alert distances (metres), from the hazard design doc (SCA-2 §4).
 * `speedBased` types switch between the fixed distance and 20 s at the current
 * speed, whichever is closer (only when the speed is known).
 */
data class HazardAlertThresholds(
  val fixedCameraM: Double = 500.0,
  val mobileCameraM: Double = 800.0,
  val policeM: Double = 800.0,
  val accidentM: Double = 300.0,
  val hazardM: Double = 300.0,
  val trafficJamM: Double = 1000.0,
  /** Live DATEX II incidents (import_dgt_live). */
  val roadworksM: Double = 400.0,
  val closureM: Double = 600.0,
  val weatherM: Double = 500.0,
  val obstacleM: Double = 400.0,
  /** France's danger zones span up to 4 km; warn on approach like a fixed camera. */
  val dangerZoneM: Double = 500.0,
  val surveillanceM: Double = 300.0,
  /** Before the start of an official radar zone. */
  val possibleRadarM: Double = 800.0,
  /** Seconds-ahead span for speed-based types. */
  val speedLookaheadS: Double = 20.0,
  /** Distance multiplier from settings: Near 0.6, Normal 1.0, Far 1.5. */
  val distanceFactor: Double = 1.0,
) {
  fun forType(type: HazardType, speedMps: Double?): Double {
    val base = when (type) {
      HazardType.FIXED_CAMERA -> fixedCameraM
      HazardType.MOBILE_CAMERA -> mobileCameraM
      HazardType.POLICE -> policeM
      HazardType.ACCIDENT -> accidentM
      HazardType.HAZARD -> hazardM
      HazardType.TRAFFIC_JAM -> trafficJamM
      HazardType.RED_LIGHT_CAMERA -> fixedCameraM
      HazardType.ROADWORKS -> roadworksM
      HazardType.CLOSURE -> closureM
      HazardType.WEATHER -> weatherM
      HazardType.OBSTACLE -> obstacleM
      HazardType.DANGER_ZONE -> dangerZoneM
      HazardType.SURVEILLANCE_CAMERA -> surveillanceM
      HazardType.POSSIBLE_RADAR -> possibleRadarM
    }
    val speedBased = type == HazardType.MOBILE_CAMERA || type == HazardType.POLICE ||
      type == HazardType.POSSIBLE_RADAR
    val effective = if (speedBased && speedMps != null && speedMps > 0)
      minOf(base, speedMps * speedLookaheadS)
    else
      base
    return effective * distanceFactor
  }
}

/**
 * A fix the engine consumes: position, travel bearing (degrees true, null when
 * unknown) and speed.
 */
data class HazardFix(
  val lat: Double,
  val lon: Double,
  val headingDeg: Double?,
  val speedMps: Double?,
  /** Name or reference of the road being driven (route following info), null when unknown. */
  val road: String? = null,
  /**
   * Without a route: the ids of the zones around that are on another road than the one under the car, beyond
   * doubt ([OtherRoads]). They stay quiet for now.
   */
  val elsewhere: Set<String> = emptySet(),
  /** Without a route: the ids of the zones around whose number the map gives for the road under the car. */
  val onItsRoad: Set<String> = emptySet(),
)

/** One spoken/visual warning to raise. */
data class HazardAlert(
  val hazard: Hazard,
  /** Straight-line distance to the hazard (to the entry of a watched zone), metres. */
  val distanceM: Double,
  /**
   * Watched zone ([WatchedZone]): length of the zone being entered, metres, or what is left of it
   * when the driver joined it midway ([distanceM] is then 0); null otherwise.
   */
  val zoneLengthM: Double? = null,
  /** Zones: the driver goes the way the zone's line runs (first to last point). */
  val zoneForward: Boolean = true,
  /**
   * Other stretches of the same road that begin where this one does and are announced with it:
   * [zoneLengthM] then reaches to the farthest end of them all.
   */
  val joined: List<HazardAlert> = emptyList(),
) {
  /** Kilometres of zone to announce, at least 1; null when this is not a zone. */
  val zoneKm: Int? get() = zoneLengthM?.let { maxOf(1, Math.round(it / 1000.0).toInt()) }
}

/**
 * Pure proximity-alert logic (SCA-2 §4b, free-driving path): heading-gated,
 * distance-thresholded, deduped per hazard id — one alert per hazard until the
 * driver leaves its radius by more than [exitSlackM] or [rearmS] elapses.
 *
 * No Android types: fully unit-testable. Callers own display and TTS.
 */
class HazardAlertEngine(
  private var thresholds: HazardAlertThresholds = HazardAlertThresholds(),
) {
  /** Distance beyond a hazard the driver must travel before it can re-alert. */
  var exitSlackM: Double = 200.0

  /** Time after which an alerted hazard may warn again even if never exited. */
  var rearmS: Double = 600.0

  /** The driver's warning distance (Near, Normal, Far). What was warned about already stays so. */
  fun setDistanceFactor(factor: Double) {
    if (thresholds.distanceFactor != factor) thresholds = thresholds.copy(distanceFactor = factor)
  }

  private var lastFix: HazardFix? = null
  private var lastBearing: Double? = null

  /**
   * Where the car was when it last clearly moved, and when: it is parked while it stays around there.
   * On a new trip: the place it sets off from.
   */
  private var movedFrom: HazardFix? = null
  private var movedAtMs = 0L

  /** This parking has made a new trip already: it does so once. */
  private var isParkingOver = false

  /** On a new trip: fixes in a row that were far enough from where he stood, and no nearer than the one before. */
  private var awayFixes = 0
  private var awayM = 0.0
  private var lastFixAtMs = 0L
  private val lastAlertedAtMs = HashMap<String, Long>()

  /**
   * Zones already warned about on this pass, with the geometry they were warned with. Kept here and
   * checked on every fix, so leaving a zone re-arms it even when the search no longer returns it.
   */
  private val warnedZones = HashMap<String, Warned>()

  /**
   * A zone as it was warned about, whether the driver goes the way its line runs, and on which of
   * the route's passes over it (null: no route, or an earlier one).
   * [isAhead]: told together with a stretch before it, and he has not come near it yet.
   */
  private class Warned(val zone: Hazard, val forward: Boolean, val pass: Int?, var isAhead: Boolean = false)

  /** Average-speed sections already warned about, by id, until the driver is clear of them. */
  private val warnedSections = HashMap<String, WarnedSection>()

  /** [backFrom]: where he began to drive against the section, null while he goes along it. */
  private class WarnedSection(val entry: Hazard, val atMs: Long, var backFrom: HazardFix? = null)

  /**
   * The last pass over each zone that is done with, on the active route: warned about, or joined
   * with nothing left of it. Each pass warns once per route, whatever the GPS says next.
   */
  private val passesDone = HashMap<String, Int>()

  /**
   * Zones kept quiet about near a way in or beside their line, because the driver was on another road
   * ([HazardFix.elsewhere]), by id. Kept while he may still come to their road, however far it swings from the
   * line between their ends, for [HELD_MS] at most.
   */
  private val heldBack = HashMap<String, Held>()

  /** [sinceMs]: when he was last at it. [exit]: the end he was about to leave it by, never a way in until he is away from it. */
  private class Held(val zone: Hazard, var sinceMs: Long, var exit: Int? = null)

  /** Nearest the driver has been to each end of the zones around: tells a way out from a way in. */
  private val nearestToEnds = HashMap<String, DoubleArray>()

  /**
   * Feed one location fix; returns the hazard to warn about now, or null.
   * At most one alert per fix: the nearest qualifying hazard wins.
   */
  fun onLocation(
    fix: HazardFix,
    nowMs: Long,
    hazards: List<Hazard>,
    /** What the driver said about cameras' sides, by hazard id (approach card). */
    answers: Map<String, UserDirection> = emptyMap(),
    /** With a route: which of its passes over each zone (out and back are two) the driver has before him, by id. */
    passes: Map<String, Int> = emptyMap(),
    /**
     * Average-speed sections at their entry ([CameraSection]), by id. One is also in [hazards] when the driver
     * can come by the row's own point: there he is told if he joined the section after its entry.
     */
    entries: Map<String, Hazard> = emptyMap(),
  ): HazardAlert? {
    val absent = nowMs - lastFixAtMs > NEW_TRIP_MS
    // No position for hours, or parked for hours with the app open. A queue that creeps on is no parking.
    if (absent || (!isParkingOver && movedFrom != null && nowMs - movedAtMs > NEW_TRIP_MS && !hasMoved(fix) && !drives(fix))) {
      warnedZones.clear()
      warnedSections.clear()
      passesDone.clear()
      lastBearing = null
      if (absent) lastFix = null
      movedFrom = fix
      movedAtMs = nowMs
      isParkingOver = !absent
      awayFixes = 0
    }
    lastFixAtMs = nowMs
    val bearing = deriveBearing(fix)
    // Without a way it may still be GPS drift, and the place he sets off from has to stay.
    if (movedFrom == null || drives(fix) || (bearing != null && hasMoved(fix))) {
      movedFrom = fix
      movedAtMs = nowMs
      isParkingOver = false
    }
    lastFix = fix
    warnedZones.values.removeAll { isClearOf(fix, it) }
    // Driving back against a section, he may turn round and come to its entry again.
    warnedSections.values.removeAll { isClearOf(fix, it) || drivesBack(fix, bearing, it) }
    if (nearestToEnds.isNotEmpty()) {
      val around = hazards.mapTo(HashSet(hazards.size)) { it.id }
      nearestToEnds.keys.retainAll { it in around || it in heldBack }
    }
    heldBack.values.removeAll { nowMs - it.sinceMs !in 0..HELD_MS || !mayReach(fix, it.zone) }
    val nowUtc = HazardTimes.nowUtc(nowMs)

    var best: HazardAlert? = null
    var bestZone: HazardAlert? = null
    for (entry in entries.values) {
      if (entry.isExpired(nowUtc)) continue
      val distance = distanceMeters(fix.lat, fix.lon, entry.lat, entry.lon)
      if (distance > thresholds.forType(entry.type, fix.speedMps) || isBehind(fix, entry, bearing, emptyMap())) continue
      if (isSectionTold(entry.id, nowMs)) continue
      // A camera standing at the entry warns of both, unless it has had its say already.
      if (hazards.any {
          it.id !in entries && isAtEntry(it, entry, answers) && isDue(it.id, nowMs) && !it.isExpired(nowUtc) && !isBehind(fix, it, bearing, answers)
        }) continue
      if (best == null || distance < best!!.distanceM) best = HazardAlert(entry, distance)
    }
    for (hazard in hazards) {
      if (hazard.isExpired(nowUtc)) continue
      // Told at its entry, or about to be.
      val entry = entries[hazard.id]
      if (entry != null && (isSectionTold(hazard.id, nowMs) || !isBehind(fix, entry, bearing, emptyMap()))) continue
      if (WatchedZone.isZone(hazard)) {
        // One row that cannot be measured must never cost the driver the other warnings.
        val alert = (try {
          zoneAlert(fix, hazard, bearing, passes[hazard.id])
        } catch (_: RuntimeException) {
          null
        }) ?: continue
        // One warning at one spot: the zone speaks once he is past the camera, with what is left of it.
        if (hazard.isApproximate && hazards.any { speaksFirst(it, hazard, fix, bearing, answers, nowUtc) }) continue
        if (bestZone == null || alert.distanceM < bestZone!!.distanceM) bestZone = alert
        continue
      }
      val distance = distanceMeters(fix.lat, fix.lon, hazard.lat, hazard.lon)
      val threshold = thresholds.forType(hazard.type, fix.speedMps)
      if (distance > threshold) {
        // Outside the alert radius: leaving it re-arms the hazard. The radius of a fast car, or braking
        // in front of a hazard would count as leaving it.
        if (distance > thresholds.forType(hazard.type, null) + exitSlackM) {
          lastAlertedAtMs.remove(hazard.id)
        }
        continue
      }
      if (isBehind(fix, hazard, bearing, answers)) continue
      val alertedAt = lastAlertedAtMs[hazard.id]
      // One warning per hazard until the driver leaves its radius by > exitSlackM
      // or rearmS elapses (issue spec: never repeat for the same hazard).
      val rearmed = (alertedAt == null) || (nowMs - alertedAt >= rearmS * 1000)
      if (!rearmed) continue
      if (best == null || distance < best!!.distanceM) {
        best = HazardAlert(hazard, distance)
      }
    }
    if (best != null) {
      lastAlertedAtMs[best.hazard.id] = nowMs
      for (entry in entries.values) {
        // Told at the row's own point, perhaps on the way against the section, is not told at the entry.
        if (entry === best.hazard || (isAtEntry(best.hazard, entry, answers) && !isBehind(fix, entry, bearing, emptyMap()))) {
          warnedSections[entry.id] = WarnedSection(entry, nowMs)
        }
      }
      // The same section stored twice, once with its own point at the entry.
      if (best.hazard.isSectionEntry) for (other in hazards) {
        if (other.line != null && other.id !in entries && isAtEntry(other, best.hazard, answers)) lastAlertedAtMs[other.id] = nowMs
      }
      // The same camera stored twice (two DGT cabins at one point, a junction mapped twice in
      // OpenStreetMap) is one warning: its other rows count as warned with it.
      for (other in hazards) {
        // Not when the driver said one of the two watches the other side and not the other: then
        // they are two cameras, and the one for this side must still warn.
        val sameSide = (answers[best.hazard.id] == UserDirection.OPPOSITE) == (answers[other.id] == UserDirection.OPPOSITE)
        if (other.id != best.hazard.id && sameSide && isSameCamera(best.hazard, other) && !isBehind(fix, other, bearing, answers)) {
          lastAlertedAtMs[other.id] = nowMs
        }
      }
      return best // an exact place first; the zone follows on the next fix
    }
    val zone = bestZone?.let { joinedWith(it, fix, hazards, bearing, answers, passes, nowUtc) } ?: return null
    for (part in listOf(zone) + zone.joined) warned(part.hazard, part.zoneForward, passes[part.hazard.id], isAhead = zone.joined.isNotEmpty())
    return zone
  }

  /**
   * [first] with the stretches that belong in the same warning, or as it is. The DGT lists some stretches
   * twice, one inside another, or a few metres of one just before the next: each speaking for itself, the
   * second would cut the first one off. One warning then goes from the first way in to the farthest end.
   *
   * Only for stretches that begin at most [JOIN_M] after the first, so no gap between them is longer
   * either; a later one speaks for itself. Every one keeps its own mark as warned about, by the usual rules.
   */
  private fun joinedWith(
    first: HazardAlert, fix: HazardFix, hazards: List<Hazard>, bearing: Double?,
    answers: Map<String, UserDirection>, passes: Map<String, Int>, nowUtc: String,
  ): HazardAlert {
    val zone = first.hazard
    if (!canJoin(zone) || !leadsOn(first, fix, bearing, passes)) return first
    val others = hazards.mapNotNull { other ->
      if (other.id == zone.id || other.isExpired(nowUtc) || !isSameWatch(zone, other) || answers[other.id] != answers[zone.id]) return@mapNotNull null
      val alert = try {
        zoneAlert(fix, other, bearing, passes[other.id], reachM = first.distanceM + JOIN_M)
      } catch (_: RuntimeException) {
        null
      }
      alert?.takeIf { it.distanceM - first.distanceM <= JOIN_M && entriesApartM(first, it) <= JOIN_M && leadsOn(it, fix, bearing, passes) && !forks(first, it, fix, passes) }
    }
    if (others.isEmpty()) return first
    val farthestM = (others + first).maxOf { it.distanceM + (it.zoneLengthM ?: 0.0) }
    return first.copy(zoneLengthM = farthestM - first.distanceM, joined = others)
  }

  /** A stretch watched by mobile radar, its place known. Never the Moroccan zones, nor France's danger zones. */
  private fun canJoin(zone: Hazard) = zone.type == HazardType.MOBILE_CAMERA && WatchedZone.isZone(zone) && !zone.isApproximate

  /**
   * [other] watches the same road by the same means; a road without a number is never the same. Rows carry no
   * speed limit: should they ever, two that differ, or one known and one not, are two warnings.
   */
  private fun isSameWatch(zone: Hazard, other: Hazard) = canJoin(other) &&
    WatchedZone.refsFor(zone, zone.road).any { it in WatchedZone.refsFor(other, other.road) }

  /** The zone goes on ahead of the driver, not back past him. On a route its line runs the way he drives. */
  private fun leadsOn(alert: HazardAlert, fix: HazardFix, bearing: Double?, passes: Map<String, Int>): Boolean {
    if (alert.hazard.id in passes) return true
    val (a, b) = WatchedZone.ends(alert.hazard) ?: return false
    val exit = if (alert.zoneForward) b else a
    return bearing != null && !isBehindPoint(fix, exit[0], exit[1], bearing)
  }

  /**
   * Two arms of a road that parts: they begin together and lead apart, and the driver takes one. A few hundred
   * metres of road tell no direction, and on a route both lie on it.
   */
  private fun forks(x: HazardAlert, y: HazardAlert, fix: HazardFix, passes: Map<String, Int>): Boolean {
    if (x.hazard.id in passes && y.hazard.id in passes) return false
    if (minOf(x.zoneLengthM ?: 0.0, y.zoneLengthM ?: 0.0) < MIN_FORK_M) return false
    val (p, q) = listOf(x, y).map { alert ->
      val (a, b) = WatchedZone.ends(alert.hazard)!!
      val (entry, exit) = if (alert.zoneForward) a to b else b to a
      if (alert.distanceM <= 0.0) initialBearingDeg(fix.lat, fix.lon, exit[0], exit[1]) else initialBearingDeg(entry[0], entry[1], exit[0], exit[1])
    }
    return HazardRouteFilter.headingDeltaDeg(normalize(p), normalize(q)) > FORK_DEG
  }

  /** Metres between the ways in of two zones; 0 when the driver is inside one of them already. */
  private fun entriesApartM(x: HazardAlert, y: HazardAlert): Double {
    if (x.distanceM <= 0.0 || y.distanceM <= 0.0) return 0.0
    val (p, q) = listOf(x, y).map { alert -> WatchedZone.ends(alert.hazard)!!.let { if (alert.zoneForward) it.first else it.second } }
    return distanceMeters(p[0], p[1], q[0], q[1])
  }

  /**
   * Two rows of one camera for this driver: published camera rows and the driver's own marks (never a report) of the
   * same type, both points (a section with a line is its own thing), at most 50 m apart, with
   * headings that do not tell them apart (one unknown, or at most [SAME_WARNING_DEG] between them). Two
   * cabins for the two directions, or a speed camera beside a red-light camera, stay two warnings.
   * Like [CameraTwins], which merges such rows at storage when one of them is official, but with a
   * wider angle: in a bend two sources give one camera directions 40 or 50 degrees apart. Merging
   * them would lose one for good, one warning for both loses nothing.
   */
  private fun isSameCamera(a: Hazard, b: Hazard): Boolean =
    isPublishedRow(a) && isPublishedRow(b) && CameraTwins.areTwins(a, b, SAME_WARNING_DEG)

  /** Told of the section at its entry a short while ago. Not for ever: he may have parked beside it since. */
  private fun isSectionTold(id: String, nowMs: Long): Boolean =
    warnedSections[id]?.let { nowMs - it.atMs in 0 until (rearmS * 1000).toLong() } ?: false

  private fun isDue(id: String, nowMs: Long): Boolean =
    lastAlertedAtMs[id]?.let { nowMs - it >= rearmS * 1000 } ?: true

  /**
   * He has driven from the exit towards the entry of [warned] for a while. A loop of a junction, a roundabout, a
   * bend of the section or one bad bearing is no way back.
   */
  private fun drivesBack(fix: HazardFix, bearing: Double?, warned: WarnedSection): Boolean {
    if (bearing == null) return false
    val off = HazardRouteFilter.headingDeltaDeg(warned.entry.heading!!.toDouble(), bearing)
    if (off <= HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG) {
      warned.backFrom = null
      return false
    }
    val from = warned.backFrom ?: fix.also { warned.backFrom = it }
    return distanceMeters(from.lat, from.lon, fix.lat, fix.lon) > WAY_BACK_M
  }

  /**
   * [camera] speaks where the section of [entry] begins, for the same direction: a camera of its own standing
   * there, or another row of a section that begins there.
   */
  private fun isAtEntry(camera: Hazard, entry: Hazard, answers: Map<String, UserDirection>): Boolean {
    if (camera.type != HazardType.FIXED_CAMERA || HazardRouteFilter.isOtherSide(camera, answers)) return false
    if (distanceMeters(camera.lat, camera.lon, entry.lat, entry.lon) > ENTRY_CAMERA_M) return false
    val line = camera.line
    var heading = camera.heading?.toDouble()
    if (line != null) {
      if (line.size < 2 || !LineBounds.isUsable(line)) return false
      val from = line.first()
      val to = line.last()
      if (distanceMeters(from[0], from[1], entry.lat, entry.lon) > ENTRY_CAMERA_M) return false
      heading = initialBearingDeg(from[0], from[1], to[0], to[1])
    }
    return heading == null || HazardRouteFilter.headingDeltaDeg(heading, entry.heading!!.toDouble()) <= 90.0
  }

  /** Outside the circle around the two ends, where the road between them can bend, and too far to warn. */
  private fun isClearOf(fix: HazardFix, warned: WarnedSection): Boolean {
    val exit = warned.entry.line!!.last()
    val entry = warned.entry
    val radius = distanceMeters(entry.lat, entry.lon, exit[0], exit[1]) / 2
    val toMiddle = distanceMeters(fix.lat, fix.lon, (entry.lat + exit[0]) / 2, (entry.lon + exit[1]) / 2)
    return toMiddle - radius > thresholds.forType(entry.type, null) + exitSlackM
  }

  /** Zones kept quiet about on this drive: they stay in question also where the search around him no longer finds them. */
  fun heldIds(): Set<String> = heldBack.keys.toSet()

  /** Whether the road of [zone], a zone kept quiet about, may come by here. */
  private fun mayReach(fix: HazardFix, zone: Hazard): Boolean {
    val (a, b) = WatchedZone.ends(zone) ?: return false
    return distanceMeters(fix.lat, fix.lon, a[0], a[1]) + distanceMeters(fix.lat, fix.lon, b[0], b[1]) <= 2 * WatchedZone.lengthM(zone) + HELD_SLACK_M
  }

  /**
   * A watched zone warns once: on approach to whichever end lies ahead (the entry), or on the first
   * fix inside it when the driver joined midway, with what is left of it. Never at its midpoint and
   * never again at its exit: it re-arms only once the driver is clear of the whole zone
   * ([isClearOf]). With a route, each of its passes over the zone warns once instead, and only a
   * driver going the way the route drives it: near a turn the GPS cannot tell the ways apart. No timed re-arm: crossing a 20 km zone takes longer than [rearmS]. Skipped when
   * the driver is known to be on another road ([WatchedZone.onOtherRoad]). [reachM]: look at least this far for a way in.
   */
  private fun zoneAlert(fix: HazardFix, zone: Hazard, bearing: Double?, pass: Int?, reachM: Double = 0.0): HazardAlert? {
    val (a, b) = WatchedZone.ends(zone) ?: return null
    val line = zone.line ?: return null
    // Parked, and which way he will set off is not known: nothing to say until the car moves.
    if (bearing == null && !drives(fix)) return null
    val toEnds = doubleArrayOf(distanceMeters(fix.lat, fix.lon, a[0], a[1]), distanceMeters(fix.lat, fix.lon, b[0], b[1]))
    val nearestSoFar = nearestToEnds.getOrPut(zone.id) { toEnds.copyOf() }
    for (k in 0..1) nearestSoFar[k] = minOf(nearestSoFar[k], toEnds[k])
    if (pass != null && pass <= (passesDone[zone.id] ?: -1)) return null
    val before = warnedZones[zone.id]
    if (before != null) {
      if (pass == null) return null
      // Warned before this route was made. The pass that goes on the same way along the zone is the
      // one he is on already; one the other way is the way back, and he has not heard of it.
      if (before.pass == null && runsLike(zone, before)) {
        warned(zone, forward = true, pass)
        return null
      }
    }
    // The line runs the way it is driven: a one-way zone's, and a zone's cut to the route.
    val oneWay = pass != null || WatchedZone.isOneWay(zone)
    if (WatchedZone.onOtherRoad(zone, fix.road)) return null
    if (pass == null && zone.id in fix.elsewhere) {
      // Not used up: on its road it speaks at once.
      if (toEnds.min() <= thresholds.forType(zone.type, null) || WatchedZone.project(line, fix.lat, fix.lon).distanceM <= INSIDE_CORRIDOR_M) heldBack.getOrPut(zone.id) { Held(zone, lastFixAtMs) }.sinceMs = lastFixAtMs
      return null
    }
    val length = WatchedZone.lengthM(zone)
    val held = if (pass == null) heldBack[zone.id] else null
    held?.exit?.let { if (toEnds[it] > MIN_LEFT_M) held.exit = null }

    val here = WatchedZone.project(line, fix.lat, fix.lon)
    var wayAlong: Int? = null // the end he comes from, on a town's street without a route
    if (pass == null && WatchedZone.isTownStreet(zone)) {
      val off = HazardRouteFilter.headingDeltaDeg(bearing ?: return null, here.bearingDeg)
      wayAlong = if (off <= ALONG_DEG) 0 else if (off >= 180 - ALONG_DEG) 1 else return null
      if (here.distanceM > ON_STREET_M) return null
    }
    // Known by its two ends only: its road may run anywhere between them. A drawn line tells his way itself, below.
    if (held != null && line.size == 2 && zone.id in fix.onItsRoad && bearing != null && here.alongM > INSIDE_MARGIN_M && here.alongM < length - INSIDE_MARGIN_M) {
      return joinedMidway(fix, zone, held, bearing, here, toEnds, length)
    }
    if (here.distanceM <= INSIDE_CORRIDOR_M && here.alongM > INSIDE_MARGIN_M && here.alongM < length - INSIDE_MARGIN_M) {
      if (bearing == null) return null // which way the driver goes decides what is left: wait for it
      val off = HazardRouteFilter.headingDeltaDeg(bearing, here.bearingDeg)
      if (off <= ALONG_DEG || off >= 180 - ALONG_DEG) {
        // A one-way zone driven against its line is the other carriageway's row's business.
        if (oneWay && off > ALONG_DEG) return null
        val left = if (off <= ALONG_DEG) length - here.alongM else here.alongM
        if (left >= MIN_LEFT_M) return HazardAlert(zone, 0.0, zoneLengthM = left, zoneForward = off <= ALONG_DEG)
        // Kept quiet about until now, he may be in the bend that leads onto its road: wait for the way he takes.
        if (held != null) {
          held.exit = if (off <= ALONG_DEG) 1 else 0
          return null
        }
        // Joined with almost nothing left: say nothing, and say nothing at the way out either
        // (it would otherwise be taken for a way in a few fixes later).
        warned(zone, off <= ALONG_DEG, pass)
        return null
      }
    }

    // One row per carriageway, and both begin where the other ends: without a direction of travel the
    // row of the other carriageway would speak to a driver just past the section. Wait for one.
    if (oneWay && bearing == null) return null

    val threshold = maxOf(thresholds.forType(zone.type, fix.speedMps), reachM)
    val endToEnd = distanceMeters(a[0], a[1], b[0], b[1])
    var nearest = Double.MAX_VALUE
    var entry = 0
    for (k in 0..(if (oneWay) 0 else 1)) {
      val end = if (k == 0) a else b
      val other = if (k == 0) b else a
      if (toEnds[k] > threshold || toEnds[k] >= nearest || held?.exit == k) continue
      if (wayAlong != null && wayAlong != k) continue
      // One-way: only for a driver going the way the line runs (leaving by its far end is no entry).
      // On a route its first bend may turn right round: only close to the zone does the way tell.
      if (oneWay && (pass == null || toEnds[k] <= WAY_TELLS_M) && HazardRouteFilter.headingDeltaDeg(bearing!!, here.bearingDeg) > 90.0) continue
      if (isBehindPoint(fix, end[0], end[1], bearing)) continue
      // Coming from inside (the driver has been well nearer the other end) and heading away from it:
      // this is the exit of a zone whose road runs far off its straight line, not an entry.
      val cameFromInside = pass == null && nearestSoFar[1 - k] < endToEnd - CAME_FROM_INSIDE_M
      if (cameFromInside && isBehindPoint(fix, other[0], other[1], bearing)) continue
      nearest = toEnds[k]
      entry = k
    }
    if (nearest == Double.MAX_VALUE) return if (held != null) lateEntry(fix, zone, bearing, here, toEnds, nearestSoFar) else null
    return HazardAlert(zone, nearest, zoneLengthM = length, zoneForward = entry == 0)
  }

  /**
   * [zone] was kept quiet about until the driver was past its way in, and now he is on its road after all: his
   * road's number changed there, or he turned onto it. What he has not been told he is told now.
   */
  private fun lateEntry(
    fix: HazardFix, zone: Hazard, bearing: Double?, here: WatchedZone.Projection, toEnds: DoubleArray, nearestSoFar: DoubleArray,
  ): HazardAlert? {
    val ends = WatchedZone.ends(zone)?.toList() ?: return null
    if (bearing == null) return null
    val k = (0..if (WatchedZone.isOneWay(zone)) 0 else 1).firstOrNull { k ->
      val (way, out) = ends[k] to ends[1 - k]
      toEnds[k] <= LATE_ENTRY_M && nearestSoFar[k] <= INSIDE_CORRIDOR_M &&
        isBehindPoint(fix, way[0], way[1], bearing) && !isBehindPoint(fix, out[0], out[1], bearing)
    } ?: return null
    // A drawn line runs as its road does: driven the other way, that end is his way out.
    if (zone.line!!.size > 2 && HazardRouteFilter.headingDeltaDeg(bearing, here.bearingDeg) > 90 != (k == 1)) return null
    return HazardAlert(zone, 0.0, zoneLengthM = maxOf(MIN_LEFT_M, WatchedZone.lengthM(zone) - toEnds[k]), zoneForward = k == 0)
  }

  /**
   * [zone], known by its two ends, was kept quiet about and now the map gives its number for his road: he joined it
   * midway. Its road may run any way there, so the end that lies ahead tells which way he drives it, and nothing
   * is said while none does. Both ahead: the farther one, as he may still be on his way in at the near one.
   */
  private fun joinedMidway(
    fix: HazardFix, zone: Hazard, held: Held, bearing: Double, here: WatchedZone.Projection, toEnds: DoubleArray, length: Double,
  ): HazardAlert? {
    val ends = WatchedZone.ends(zone)?.toList() ?: return null
    val out = (0..1).filter { !isBehindPoint(fix, ends[it][0], ends[it][1], bearing) }.maxByOrNull { toEnds[it] } ?: return null
    if (WatchedZone.isOneWay(zone) && out == 0) return null
    // At least what the straight line tells of it, and at least the way to that end.
    val left = maxOf(if (out == 1) length - here.alongM else here.alongM, toEnds[out])
    if (left < MIN_LEFT_M) {
      held.exit = out
      return null
    }
    return HazardAlert(zone, 0.0, zoneLengthM = left, zoneForward = out == 1)
  }

  /**
   * Whether [camera] is just ahead on the road of [zone], an approximate one, and warns for itself. A
   * proven zone is silent then ([HazardAlertService]); this one only waits, as the camera need not be its radar.
   */
  private fun speaksFirst(
    camera: Hazard, zone: Hazard, fix: HazardFix, bearing: Double?, answers: Map<String, UserDirection>, nowUtc: String,
  ): Boolean {
    val line = zone.line ?: return false
    if (camera.type != HazardType.FIXED_CAMERA || camera.line != null || camera.isExpired(nowUtc)) return false
    val ahead = distanceMeters(fix.lat, fix.lon, camera.lat, camera.lon)
    if (ahead > SAME_SPOT_M || answers[camera.id] == UserDirection.OPPOSITE || WatchedZone.onOtherRoad(zone, camera.road)) return false
    if (bearing == null || isBehind(fix, camera, bearing, answers)) return false
    val offLine = WatchedZone.project(line, camera.lat, camera.lon).distanceM
    if (offLine <= HazardRouteFilter.CAMERA_CORRIDOR_METERS) return true
    // Just before the way in, on the road he is on.
    val toCamera = initialBearingDeg(fix.lat, fix.lon, camera.lat, camera.lon)
    return offLine <= BEFORE_ZONE_M && HazardRouteFilter.headingDeltaDeg(normalize(toCamera), bearing) <= STRAIGHT_AHEAD_DEG
  }

  /** [id] counts as warned about at [nowMs]: it warns again once the driver has been away from it. */
  fun countAsWarned(id: String, nowMs: Long) {
    lastAlertedAtMs[id] = nowMs
  }

  /** The zone [id] was taken as warned about but never spoken: it may speak on this pass. */
  fun forget(id: String) {
    warnedZones.remove(id)
    passesDone.remove(id)
  }

  /** True when [pass], a zone cut to the route, leads the way the driver was going when he was warned [before]. */
  private fun runsLike(pass: Hazard, before: Warned): Boolean {
    val (from, to) = WatchedZone.ends(pass) ?: return true
    val line = before.zone.line ?: return true
    val gain = WatchedZone.project(line, to[0], to[1]).alongM - WatchedZone.project(line, from[0], from[1]).alongM
    return if (before.forward) gain >= 0 else gain <= 0
  }

  private fun warned(zone: Hazard, forward: Boolean, pass: Int?, isAhead: Boolean = false) {
    heldBack.remove(zone.id)
    warnedZones[zone.id] = Warned(zone, forward, pass, isAhead)
    if (pass != null) passesDone[zone.id] = pass
  }

  /** Another route, or none any more: its passes are other passes. The one being driven stays warned about. */
  fun onNewRoute() {
    passesDone.clear()
    for ((id, w) in warnedZones.toList()) warnedZones[id] = Warned(w.zone, w.forward, null, w.isAhead)
  }

  /** True once the driver is clear of a zone: the next pass warns again. */
  private fun isClearOf(fix: HazardFix, warned: Warned): Boolean {
    val zone = warned.zone
    val (a, b) = WatchedZone.ends(zone) ?: return true
    val line = zone.line ?: return true
    // The widest distance the zone can warn at, whatever the speed is now: a zone warned about at
    // speed must not come free again because a queue slows the car before the way in.
    val margin = thresholds.forType(zone.type, null) + exitSlackM
    // Only two ends known: the road bends somewhere inside the circle around them.
    val awayM = if (line.size == 2) {
      distanceMeters(fix.lat, fix.lon, (a[0] + b[0]) / 2, (a[1] + b[1]) / 2) - WatchedZone.lengthM(zone) / 2
    } else {
      WatchedZone.project(line, fix.lat, fix.lon).distanceM
    }
    if (awayM <= margin) warned.isAhead = false
    // A stretch told with the one before it was told from up to [JOIN_M] farther away, until he comes near.
    return awayM > margin + if (warned.isAhead) JOIN_M else 0.0
  }

  private fun isBehindPoint(fix: HazardFix, lat: Double, lon: Double, bearing: Double?): Boolean {
    if (bearing == null) return false
    val delta = abs(normalize(initialBearingDeg(fix.lat, fix.lon, lat, lon)) - bearing)
    return minOf(delta, 360.0 - delta) > 90.0
  }

  /** Drops all dedup state (settings change, route restart). */
  fun reset() {
    lastAlertedAtMs.clear()
    warnedZones.clear()
    warnedSections.clear()
    passesDone.clear()
    nearestToEnds.clear()
    heldBack.clear()
    lastFix = null
    lastBearing = null
    movedFrom = null
    isParkingOver = false
    awayFixes = 0
  }

  /**
   * Travel bearing in degrees 0..359 (true), or null when it cannot be derived
   * yet: prefers the device heading, else consecutive fixes. A car that stands still faces the way
   * it last drove: there the step between two fixes is GPS error and points anywhere. Not for ever:
   * on a new trip ([NEW_TRIP_MS]) he may set off either way, and unless the fix says that he drives,
   * only the way from where he stood tells ([setOffBearing]), in a queue too.
   */
  private fun deriveBearing(fix: HazardFix): Double? {
    val bearing = when {
      fix.headingDeg != null || drives(fix) -> bearingOf(fix)
      lastBearing == null -> setOffBearing(fix)
      stands(fix) -> null
      else -> bearingOf(fix)
    } ?: return if (drives(fix)) null else lastBearing
    lastBearing = bearing
    return bearing
  }

  /**
   * The way from where he stood, once several fixes in a row lie clear of it: GPS drift comes back. One
   * that says the car stands has to be farther out still.
   */
  private fun setOffBearing(fix: HazardFix): Double? {
    val from = movedFrom ?: return null
    val away = distanceMeters(from.lat, from.lon, fix.lat, fix.lon)
    val enough = if (fix.speedMps != null && fix.speedMps < STILL_MPS) PARKED_M else SET_OFF_M
    awayFixes = if (away <= enough) 0 else if (away >= awayM) awayFixes + 1 else 1
    awayM = away
    return if (awayFixes >= SET_OFF_FIXES) normalize(initialBearingDeg(from.lat, from.lon, fix.lat, fix.lon)) else null
  }

  /** The fix itself says that the car drives; one with neither speed nor heading says nothing. */
  private fun drives(fix: HazardFix) =
    fix.headingDeg != null || (fix.speedMps != null && fix.speedMps >= RouteProgress.MIN_BEARING_MPS)

  private fun hasMoved(fix: HazardFix) =
    movedFrom?.let { distanceMeters(it.lat, it.lon, fix.lat, fix.lon) > PARKED_M } ?: true

  private fun stands(fix: HazardFix) =
    fix.headingDeg == null && fix.speedMps != null && fix.speedMps < RouteProgress.MIN_BEARING_MPS

  private fun bearingOf(fix: HazardFix): Double? {
    fix.headingDeg?.let { return normalize(it) }
    val prev = lastFix ?: return null
    val d = distanceMeters(prev.lat, prev.lon, fix.lat, fix.lon)
    if (d < MIN_BEARING_DISTANCE_M) return null
    return normalize(initialBearingDeg(prev.lat, prev.lon, fix.lat, fix.lon))
  }

  /**
   * True when the hazard is behind the driver: its direction from the current
   * position disagrees with the travel bearing by more than 90°. Directionless
   * rows (most DGT/OSM cameras) only check the ahead/behind half-plane, and so do cameras the
   * driver said watch his side: as in [HazardRouteFilter], his answer wins over the row's heading.
   */
  private fun isBehind(fix: HazardFix, hazard: Hazard, bearing: Double?, answers: Map<String, UserDirection>): Boolean {
    if (bearing == null) return false // No bearing yet: never suppress, avoid missed warnings.
    val hazardBearing = normalize(initialBearingDeg(fix.lat, fix.lon, hazard.lat, hazard.lon))
    val delta = abs(hazardBearing - bearing)
    val halfPlane = minOf(delta, 360.0 - delta) // 0..180
    if (halfPlane > 90.0) return true
    val h = hazard.heading ?: return false
    if (HazardRouteFilter.isCamera(hazard.type) && answers[hazard.id] == UserDirection.OURS) return false
    // Directional hazard: suppress only when the driver travels clearly AGAINST the direction
    // the camera enforces (> [HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG] off). The old ±90° window dropped real warnings on
    // curves, roundabouts and rows whose heading is only approximate.
    val hDelta = abs(normalize(h.toDouble()) - bearing)
    val hHalfPlane = minOf(hDelta, 360.0 - hDelta)
    return hHalfPlane > HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG
  }

  private fun normalize(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

  private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    // Standard haversine.
    val lat1r = Math.toRadians(lat1)
    val lat2r = Math.toRadians(lat2)
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(lat1r) * Math.cos(lat2r) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return 2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(a))
  }

  private fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val lat1r = Math.toRadians(lat1)
    val lat2r = Math.toRadians(lat2)
    val dLon = Math.toRadians(lon2 - lon1)
    val y = Math.sin(dLon) * Math.cos(lat2r)
    val x = Math.cos(lat1r) * Math.sin(lat2r) - Math.sin(lat1r) * Math.cos(lat2r) * Math.cos(dLon)
    return Math.toDegrees(Math.atan2(y, x))
  }

  internal companion object {
    /** A camera this close to the entry of a section stands at it. */
    const val ENTRY_CAMERA_M = 300.0

    /** Farther than any loop of a junction is wide. */
    const val WAY_BACK_M = 200.0
    /** Stretches of one road that begin this near to each other are one warning. */
    const val JOIN_M = 300.0
    /** Two rows this near in direction, at one place, are one warning. Well below a right angle: a crossing road's camera is another. */
    const val SAME_WARNING_DEG = 60
    /** How far past the way in a zone that was kept quiet about still speaks. */
    const val LATE_ENTRY_M = 600.0
    /** How long a zone he was near, and kept quiet about, stays in question away from it. */
    const val HELD_MS = 30 * 60_000L
    const val HELD_SLACK_M = 1_000.0
    /** From this length on, stretches that lead this far apart are two arms of a fork. */
    const val MIN_FORK_M = 500.0
    const val FORK_DEG = 30.0
    const val EARTH_RADIUS_M = 6371000.0
    const val MIN_BEARING_DISTANCE_M = 5.0
    /** This close to a zone's line, and not at one of its ends, the driver is inside it. */
    const val INSIDE_CORRIDOR_M = 150.0
    const val INSIDE_MARGIN_M = 50.0
    /** The line may be the other carriageway's (the lines are drawn over up to 45 m): further off is the next street. */
    const val ON_STREET_M = 45.0
    /** Driving along the zone, not across it. */
    const val ALONG_DEG = 50.0
    /** Joined with less than this left: nothing useful to say any more. */
    const val MIN_LEFT_M = 300.0
    /** This close to the start of a pass, a driver heading the other way is on another pass. */
    const val WAY_TELLS_M = 300.0
    const val CAME_FROM_INSIDE_M = 1_000.0
    /** A car that stays this close to one place is parked: more than a GPS error. */
    const val PARKED_M = 100.0
    /** On a new trip this far from where he stood is a way, not a GPS error. */
    const val SET_OFF_M = 40.0
    const val SET_OFF_FIXES = 3
    /** A slower fix says that the car stands; a queue creeps faster. */
    const val STILL_MPS = 0.5
    /** A camera this near ahead and a zone's way in are one spot: the two warnings would come together. */
    const val SAME_SPOT_M = 1_000.0
    const val BEFORE_ZONE_M = 500.0
    const val STRAIGHT_AHEAD_DEG = 30.0
    /** No position, or no move, for this long: a new trip, zones warn again. */
    const val NEW_TRIP_MS = 2 * 3_600_000L
    /** Rows that come from a publisher's data (pack, bundles, the app's own fetch), and the driver's marks, by id. */
    val PUBLISHED_PREFIXES = listOf("osm-", "dgt-", "sct-", "madrid-", "lufop-", "mapillary-", RadarHere.MARK_PREFIX)

    internal fun isPublishedRow(h: Hazard): Boolean = PUBLISHED_PREFIXES.any { h.id.startsWith(it) }
  }
}

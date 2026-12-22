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
    }
    val speedBased = type == HazardType.MOBILE_CAMERA || type == HazardType.POLICE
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
)

/** One spoken/visual warning to raise. */
data class HazardAlert(
  val hazard: Hazard,
  /** Straight-line distance to the hazard, metres. */
  val distanceM: Double,
)

/**
 * Pure proximity-alert logic (SCA-2 §4b, free-driving path): heading-gated,
 * distance-thresholded, deduped per hazard id — one alert per hazard until the
 * driver leaves its radius by more than [exitSlackM] or [rearmS] elapses.
 *
 * No Android types: fully unit-testable. Callers own display and TTS.
 */
class HazardAlertEngine(
  private val thresholds: HazardAlertThresholds = HazardAlertThresholds(),
) {
  /** Distance beyond a hazard the driver must travel before it can re-alert. */
  var exitSlackM: Double = 200.0

  /** Time after which an alerted hazard may warn again even if never exited. */
  var rearmS: Double = 600.0

  private var lastFix: HazardFix? = null
  private val lastAlertedAtMs = HashMap<String, Long>()

  /**
   * Feed one location fix; returns the hazard to warn about now, or null.
   * At most one alert per fix: the nearest qualifying hazard wins.
   */
  fun onLocation(fix: HazardFix, nowMs: Long, hazards: List<Hazard>): HazardAlert? {
    val bearing = deriveBearing(fix, nowMs)
    lastFix = fix
    val nowUtc = HazardTimes.nowUtc(nowMs)

    var best: HazardAlert? = null
    for (hazard in hazards) {
      if (hazard.isExpired(nowUtc)) continue
      val distance = distanceMeters(fix.lat, fix.lon, hazard.lat, hazard.lon)
      val threshold = thresholds.forType(hazard.type, fix.speedMps)
      if (distance > threshold) {
        // Outside the alert radius: leaving it re-arms the hazard.
        if (distance > threshold + exitSlackM) {
          lastAlertedAtMs.remove(hazard.id)
        }
        continue
      }
      if (isBehind(fix, hazard, bearing)) continue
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
    }
    return best
  }

  /** Drops all dedup state (settings change, route restart). */
  fun reset() {
    lastAlertedAtMs.clear()
    lastFix = null
  }

  /**
   * Travel bearing in degrees 0..359 (true), or null when it cannot be derived
   * yet: prefers the device heading, else consecutive fixes.
   */
  private fun deriveBearing(fix: HazardFix, nowMs: Long): Double? {
    fix.headingDeg?.let { return normalize(it) }
    val prev = lastFix ?: return null
    val d = distanceMeters(prev.lat, prev.lon, fix.lat, fix.lon)
    if (d < MIN_BEARING_DISTANCE_M) return null
    return normalize(initialBearingDeg(prev.lat, prev.lon, fix.lat, fix.lon))
  }

  /**
   * True when the hazard is behind the driver: its direction from the current
   * position disagrees with the travel bearing by more than 90°. Directionless
   * rows (most DGT/OSM cameras) only check the ahead/behind half-plane.
   */
  private fun isBehind(fix: HazardFix, hazard: Hazard, bearing: Double?): Boolean {
    if (bearing == null) return false // No bearing yet: never suppress, avoid missed warnings.
    val hazardBearing = normalize(initialBearingDeg(fix.lat, fix.lon, hazard.lat, hazard.lon))
    val delta = abs(hazardBearing - bearing)
    val halfPlane = minOf(delta, 360.0 - delta) // 0..180
    if (halfPlane > 90.0) return true
    val h = hazard.heading ?: return false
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

  private companion object {
    const val EARTH_RADIUS_M = 6371000.0
    const val MIN_BEARING_DISTANCE_M = 5.0
  }
}

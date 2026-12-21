package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Route-corridor filter for the map layer.
 *
 * Behaviour required by the traffic-surveillance wave:
 *  - no route -> keep EVERYTHING (the whole viewport is shown);
 *  - route active -> keep only the hazards that (a) lie within [DEFAULT_CORRIDOR_METERS] of the
 *    route polyline AND (b) do not monitor the opposite carriageway, i.e. whose known heading
 *    points the same way the route travels there (within [DEFAULT_MAX_HEADING_OFFSET_DEG]).
 *    Cameras with NO heading are never dropped (a missed radar costs a fine): they show and
 *    trigger the approach card, where the driver says "my side" / "other side". An "other side"
 *    answer keeps the camera on the map, drawn green ([isOtherSide]), so a wrong answer can be
 *    undone on the next approach. Cameras use the tighter [CAMERA_CORRIDOR_METERS] corridor so
 *    radars on parallel roads never show.
 *    A driver override from the approach card ([UserDirection]) always wins over the heading.
 *
 * A "route" is the flat `[lat, lon, lat, lon, ...]` array from
 * `Framework.nativeGetRoutePolyline()`; an empty (or single-point) array means "no route",
 * so the input list is returned unchanged. Pure JVM (no Android), so it is unit-testable.
 */
object HazardRouteFilter {
  /** Half-width of the corridor around the route, in metres, for the on-route view. */
  const val DEFAULT_CORRIDOR_METERS = 200.0

  /**
   * Max angle between a camera's monitored heading and the travel bearing for the camera to
   * count as "our side". An opposite-carriageway camera sits at ~180 deg and is dropped. Shared
   * with [HazardAlertEngine], so the map never hides a camera the driver is warned about:
   * headings are approximate and curves/roundabouts swing the bearing well past 90 deg.
   */
  const val DEFAULT_MAX_HEADING_OFFSET_DEG = 135.0

  /** Corridor for camera-type hazards: radars on parallel roads / slip roads stay hidden. */
  const val CAMERA_CORRIDOR_METERS = 60.0

  /**
   * A point's relation to the nearest route segment: perpendicular distance (m), the route's
   * travel bearing there (deg) and the signed lateral offset (m, + = LEFT of travel).
   */
  class Segment(
    @JvmField val distanceM: Double,
    @JvmField val bearingDeg: Double,
    @JvmField val lateralM: Double = 0.0,
  )

  internal fun isCamera(type: HazardType) =
    type == HazardType.FIXED_CAMERA || type == HazardType.MOBILE_CAMERA || type == HazardType.RED_LIGHT_CAMERA

  /**
   * Returns the hazards to render. With no route (empty/degenerate polyline) the whole
   * input is returned; otherwise only the hazards within [corridorMeters] of the route that
   * are not monitoring the opposite carriageway. [overrides] carries the driver's answers
   * from the approach card (id -> [UserDirection]); an override wins over the row's heading.
   */
  @JvmOverloads
  fun filter(
    hazards: List<Hazard>,
    routeLatLon: DoubleArray,
    corridorMeters: Double = DEFAULT_CORRIDOR_METERS,
    maxHeadingOffsetDeg: Double = DEFAULT_MAX_HEADING_OFFSET_DEG,
    overrides: Map<String, UserDirection> = emptyMap(),
  ): List<Hazard> {
    // Fewer than two points is not a usable polyline -> no route -> show everything.
    if (routeLatLon.size < 4) return hazards
    val corridor = if (corridorMeters > 0) corridorMeters else DEFAULT_CORRIDOR_METERS
    // Long routes x many hazards: measure all of them in one native call (same answers).
    val native = nearestSegmentsBatch(hazards, routeLatLon)
    val kept = ArrayList<Hazard>(hazards.size)
    for (index in hazards.indices) {
      val h = hazards[index]
      val distanceM: Double
      val bearingDeg: Double
      if (native != null) {
        distanceM = native[3 * index]
        bearingDeg = native[3 * index + 1]
      } else {
        val seg = nearestSegment(h.lat, h.lon, routeLatLon)
        distanceM = seg?.distanceM ?: Double.NaN
        bearingDeg = seg?.bearingDeg ?: 0.0
      }
      // NaN: the hazard could not be measured against the route -> never hide it.
      if (distanceM.isNaN() || keep(h, distanceM, bearingDeg, corridor, maxHeadingOffsetDeg, overrides)) kept.add(h)
    }
    return kept
  }

  private fun keep(
    h: Hazard,
    distanceM: Double,
    bearingDeg: Double,
    corridor: Double,
    maxHeadingOffsetDeg: Double,
    overrides: Map<String, UserDirection>,
  ): Boolean {
    val camera = isCamera(h.type)
    if (distanceM > (if (camera) minOf(corridor, CAMERA_CORRIDOR_METERS) else corridor)) return false
    return when (overrides[h.id]) {
      // Driver's answers always keep the camera: "other side" is drawn green, not hidden.
      UserDirection.OPPOSITE, UserDirection.OURS -> true
      // UNSURE (or no answer): a known heading decides; no heading -> kept (unknown side).
      else -> {
        val heading = h.heading
        heading == null || headingDeltaDeg(heading.toDouble(), bearingDeg) <= maxHeadingOffsetDeg
      }
    }
  }

  /**
   * [nearestSegment] for every hazard in one native call, as `[distanceM, bearingDeg, lateralM]`
   * per hazard (NaN distance = no segment), or null when the Kotlin loop should be used (no
   * native library, or too little work for the JNI call to pay off).
   */
  private fun nearestSegmentsBatch(hazards: List<Hazard>, routeLatLon: DoubleArray): DoubleArray? {
    if (!HazardRouteNative.available) return null
    if (hazards.size.toLong() * (routeLatLon.size / 2) < HazardRouteNative.MIN_WORK) return null
    val latLon = DoubleArray(2 * hazards.size)
    hazards.forEachIndexed { k, h ->
      latLon[2 * k] = h.lat
      latLon[2 * k + 1] = h.lon
    }
    return HazardRouteNative.nearestSegments(latLon, routeLatLon)
  }

  /**
   * Distance in metres from a point to the polyline, using an equirectangular projection
   * local to [lat] (accurate to well under a metre at these scales).
   */
  fun distanceMetersToPolyline(lat: Double, lon: Double, routeLatLon: DoubleArray): Double =
    nearestSegment(lat, lon, routeLatLon)?.distanceM ?: 0.0

  /**
   * Nearest route segment to (lat, lon): its perpendicular distance (m) and its travel
   * bearing (deg, 0..359), or null when the polyline is not usable.
   */
  fun nearestSegment(lat: Double, lon: Double, routeLatLon: DoubleArray): Segment? {
    if (routeLatLon.size < 4) return null
    val metersPerDegLat = 111_132.0
    val metersPerDegLon = 111_320.0 * cos(Math.toRadians(lat))

    var bestDist = Double.MAX_VALUE
    var bestBearing = 0.0
    var bestLateral = 0.0
    var i = 0
    while (i + 3 < routeLatLon.size) {
      // Project the segment into a local east/north frame centred on the hazard (0,0).
      val ax = (routeLatLon[i + 1] - lon) * metersPerDegLon
      val ay = (routeLatLon[i] - lat) * metersPerDegLat
      val bx = (routeLatLon[i + 3] - lon) * metersPerDegLon
      val by = (routeLatLon[i + 2] - lat) * metersPerDegLat
      val d = pointSegmentDistance(ax, ay, bx, by)
      if (d < bestDist) {
        bestDist = d
        // Hazard is the origin: cross(AB, AP) with AP = -A; + means the hazard is LEFT of A->B.
        val dx = bx - ax
        val dy = by - ay
        val len = hypot(dx, dy)
        bestLateral = if (len <= 1e-9) 0.0 else (dy * ax - dx * ay) / len
        bestBearing = initialBearingDeg(routeLatLon[i], routeLatLon[i + 1], routeLatLon[i + 2], routeLatLon[i + 3])
      }
      i += 2
    }
    return if (bestDist == Double.MAX_VALUE) null else Segment(bestDist, bestBearing, bestLateral)
  }

  /** True when the driver marked this camera as watching the other side (draw it green). */
  @JvmStatic
  fun isOtherSide(h: Hazard, overrides: Map<String, UserDirection>): Boolean =
    isCamera(h.type) && overrides[h.id] == UserDirection.OPPOSITE

  /**
   * True when the app cannot tell which side this camera enforces and should ask the driver on
   * approach: a camera with no heading whose answer is missing, "not sure", or "other side"
   * (asked again so a wrong "other side" can be taken back). "My side" is never asked again.
   */
  @JvmStatic
  fun needsDirectionAnswer(h: Hazard, overrides: Map<String, UserDirection>): Boolean =
    isCamera(h.type) && h.heading == null && overrides[h.id] != UserDirection.OURS

  /** Smallest angle (0..180) between two compass bearings, in degrees. */
  fun headingDeltaDeg(a: Double, b: Double): Double {
    val d = abs((a - b) % 360.0)
    return min(d, 360.0 - d)
  }

  /** Distance from the origin to the segment A-B (local planar metres). */
  private fun pointSegmentDistance(ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax
    val dy = by - ay
    val len2 = dx * dx + dy * dy
    if (len2 <= 1e-9) return hypot(ax, ay)
    var t = (-ax * dx - ay * dy) / len2
    t = t.coerceIn(0.0, 1.0)
    return hypot(ax + t * dx, ay + t * dy)
  }

  /** Initial great-circle bearing from point 1 to point 2, degrees true 0..359. */
  private fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dl = Math.toRadians(lon2 - lon1)
    val y = sin(dl) * cos(p2)
    val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
  }
}

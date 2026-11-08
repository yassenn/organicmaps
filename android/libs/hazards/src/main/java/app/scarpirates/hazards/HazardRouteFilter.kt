package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min

/**
 * Route-corridor filter for the map layer.
 *
 * Behaviour required by the traffic-surveillance wave:
 *  - a route is active  -> keep ONLY the hazards within [DEFAULT_CORRIDOR_METERS] of the
 *    calculated route polyline (main-corridor radars/cameras);
 *  - no route           -> keep EVERYTHING (the whole viewport is shown).
 *
 * A "route" is the flat `[lat, lon, lat, lon, ...]` array from
 * `Framework.nativeGetRoutePolyline()`; an empty (or single-point) array means "no route",
 * so the input list is returned unchanged. Pure JVM (no Android), so it is unit-testable.
 */
object HazardRouteFilter {
  /** Half-width of the corridor around the route, in metres, for the on-route view. */
  const val DEFAULT_CORRIDOR_METERS = 200.0

  /**
   * Returns the hazards to render. With no route (empty/degenerate polyline) the whole
   * input is returned; otherwise only the hazards within [corridorMeters] of the route.
   */
  @JvmOverloads
  fun filter(
    hazards: List<Hazard>,
    routeLatLon: DoubleArray,
    corridorMeters: Double = DEFAULT_CORRIDOR_METERS,
  ): List<Hazard> {
    // Fewer than two points is not a usable polyline -> no route -> show everything.
    if (routeLatLon.size < 4) return hazards
    val corridor = if (corridorMeters > 0) corridorMeters else DEFAULT_CORRIDOR_METERS
    return hazards.filter { distanceMetersToPolyline(it.lat, it.lon, routeLatLon) <= corridor }
  }

  /**
   * Minimum distance in metres from a point to the polyline, using an equirectangular
   * projection local to [lat] (accurate to well under a metre at these scales).
   */
  fun distanceMetersToPolyline(lat: Double, lon: Double, routeLatLon: DoubleArray): Double {
    if (routeLatLon.size < 4) return 0.0
    val metersPerDegLat = 111_132.0
    val metersPerDegLon = 111_320.0 * cos(Math.toRadians(lat))

    var best = Double.MAX_VALUE
    var i = 0
    while (i + 3 < routeLatLon.size) {
      // Project the segment into a local east/north frame centred on the hazard (0,0).
      val ax = (routeLatLon[i + 1] - lon) * metersPerDegLon
      val ay = (routeLatLon[i] - lat) * metersPerDegLat
      val bx = (routeLatLon[i + 3] - lon) * metersPerDegLon
      val by = (routeLatLon[i + 2] - lat) * metersPerDegLat
      best = min(best, pointSegmentDistance(ax, ay, bx, by))
      i += 2
    }
    return if (best == Double.MAX_VALUE) 0.0 else best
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
}

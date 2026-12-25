package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.ceil

/**
 * The route as a measured path: which part of it runs along a watched zone. A DGT zone row only
 * knows its two ends, so the stretch the route really drives gives the alert the true way in, the
 * true way out and the true length.
 */
internal class RoutePath(private val route: DoubleArray) {
  private val index = HazardRouteFilter.RouteIndex(route)

  /** Metres from the start of the route to each of its points. */
  private val cumulative = DoubleArray(route.size / 2).also { c ->
    for (i in 1 until c.size) c[i] = c[i - 1] + WatchedZone.meters(route[2 * i - 2], route[2 * i - 1], route[2 * i], route[2 * i + 1])
  }

  /** The part of the route on a zone, as metres along the route. */
  class Stretch(val startM: Double, val endM: Double)

  /**
   * The stretch of the route that runs along [zone], or null when the route does not follow it.
   * Both ends on the route: everything between them, whatever the road does there. Otherwise the
   * route starts, ends, joins or leaves inside the zone: the longest part that stays by the zone
   * and advances along it (a road that only crosses the zone does not advance).
   */
  fun stretchOn(zone: Hazard): Stretch? {
    val (a, b) = WatchedZone.ends(zone) ?: return null
    val line = zone.line ?: return null
    val atA = project(a[0], a[1])
    val atB = project(b[0], b[1])
    val zoneM = WatchedZone.lengthM(zone)
    if (atA != null && atB != null) {
      val s = Stretch(minOf(atA, atB), maxOf(atA, atB))
      // A route that comes back to the other end by a long way round does not follow the zone there.
      if (s.endM - s.startM <= MAX_DETOUR * zoneM + 2_000) return s
    }
    val chord = line.size == 2
    val oneEnd = atA != null || atB != null
    if (chord && !oneEnd) {
      // Only two ends to go by, neither on the route: the trip must lie inside the zone as a whole.
      val n = route.size
      if (!inEllipse(route[0], route[1], a, b, zoneM) || !inEllipse(route[n - 2], route[n - 1], a, b, zoneM)) return null
    }
    val near = { lat: Double, lon: Double ->
      if (!chord) WatchedZone.project(line, lat, lon).distanceM <= LINE_CORRIDOR_M
      else inEllipse(lat, lon, a, b, zoneM) && (oneEnd || WatchedZone.project(line, lat, lon).distanceM <= CHORD_CORRIDOR_M)
    }
    val run = longestRun(zone, line, near) ?: return null
    val end = atA ?: atB ?: return run
    if (end <= run.startM || end >= run.endM) return run
    // The route passes this end of the zone: keep the side that leads towards the other end.
    val other = if (atA != null) b else a
    val atStart = pointAt(run.startM)
    val atEnd = pointAt(run.endM)
    val startIsInside = WatchedZone.meters(atStart[0], atStart[1], other[0], other[1]) <
      WatchedZone.meters(atEnd[0], atEnd[1], other[0], other[1])
    val cut = if (startIsInside) Stretch(run.startM, end) else Stretch(end, run.endM)
    return cut.takeIf { it.endM - it.startM >= MIN_STRETCH_M }
  }

  /** [zone] with the stretch of road the route drives as its line (unchanged when it is not on the route). */
  fun fitted(zone: Hazard): Hazard {
    val s = stretchOn(zone) ?: return zone
    val pts = points(s)
    return if (pts.size < 2) zone else zone.copy(line = pts)
  }

  /** The route's own points on [s], with its exact start and end. */
  fun points(s: Stretch): List<List<Double>> {
    val out = ArrayList<List<Double>>()
    out.add(pointAt(s.startM))
    for (i in cumulative.indices) if (cumulative[i] > s.startM + 1 && cumulative[i] < s.endM - 1) out.add(listOf(route[2 * i], route[2 * i + 1]))
    val last = pointAt(s.endM)
    if (last != out.last()) out.add(last)
    return out
  }

  private fun pointAt(m: Double): List<Double> {
    var i = java.util.Arrays.binarySearch(cumulative, m)
    if (i < 0) i = -i - 2
    i = i.coerceIn(0, cumulative.size - 2)
    val len = cumulative[i + 1] - cumulative[i]
    val t = if (len <= 0) 0.0 else ((m - cumulative[i]) / len).coerceIn(0.0, 1.0)
    return listOf(route[2 * i] + t * (route[2 * i + 2] - route[2 * i]), route[2 * i + 1] + t * (route[2 * i + 3] - route[2 * i + 1]))
  }

  /** Metres along the route of the nearest route point, or null when it is off the route. */
  private fun project(lat: Double, lon: Double): Double? {
    val r = WatchedZone.END_CORRIDOR_METERS
    var best = r
    var along: Double? = null
    for (i in index.segmentsNear(lat, lon, lat, lon, r)) {
      val p = WatchedZone.project(route[i], route[i + 1], route[i + 2], route[i + 3], lat, lon)
      if (p.distanceM > best || (along != null && p.distanceM == best)) continue
      best = p.distanceM
      along = cumulative[i / 2] + p.alongM
    }
    return along
  }

  private fun longestRun(zone: Hazard, line: List<List<Double>>, near: (Double, Double) -> Boolean): Stretch? {
    val box = LineBounds.of(zone) ?: return null
    var best: Stretch? = null
    var start = -1.0
    var end = -1.0
    fun close() {
      if (start >= 0 && end - start >= MIN_STRETCH_M && end - start > (best?.let { it.endM - it.startM } ?: 0.0)) {
        val p = pointAt(start)
        val q = pointAt(end)
        val advance = abs(WatchedZone.project(line, q[0], q[1]).alongM - WatchedZone.project(line, p[0], p[1]).alongM)
        if (advance >= MIN_ADVANCE * (end - start)) best = Stretch(start, end)
      }
      start = -1.0
    }
    var previous = -2
    for (i in index.segmentsNear(box[0], box[2], box[1], box[3], CHORD_CORRIDOR_M)) {
      if (i != previous + 2) close()
      previous = i
      val from = cumulative[i / 2]
      val len = cumulative[i / 2 + 1] - from
      val steps = maxOf(1, ceil(len / SAMPLE_M).toInt())
      for (k in 0..steps) {
        val t = k.toDouble() / steps
        if (near(route[i] + t * (route[i + 2] - route[i]), route[i + 1] + t * (route[i + 3] - route[i + 1]))) {
          if (start < 0) start = from + t * len
          end = from + t * len
        } else {
          close()
        }
      }
    }
    close()
    return best
  }

  private fun inEllipse(lat: Double, lon: Double, a: List<Double>, b: List<Double>, zoneM: Double) =
    WatchedZone.meters(lat, lon, a[0], a[1]) + WatchedZone.meters(lat, lon, b[0], b[1]) <= ELLIPSE_SLACK * zoneM

  private companion object {
    /** Same room for bends as kSectionSlack in libs/map/route_highlights.cpp. */
    const val ELLIPSE_SLACK = 1.15
    const val LINE_CORRIDOR_M = 60.0
    const val CHORD_CORRIDOR_M = 500.0
    const val MAX_DETOUR = 3.0
    const val MIN_STRETCH_M = 300.0
    /** Share of a stretch that must be progress along the zone. */
    const val MIN_ADVANCE = 0.6
    const val SAMPLE_M = 100.0
  }
}

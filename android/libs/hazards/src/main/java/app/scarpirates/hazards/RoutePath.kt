package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.ceil

/**
 * The route as a measured path: which part of it runs along a watched zone. A DGT zone row only
 * knows its two ends, so the stretch the route really drives gives the alert the true way in, the
 * true way out and the true length.
 */
internal class RoutePath(private val route: DoubleArray, roads: RouteRoads? = null) {
  private val given = roads

  /** Road numbers per segment; ignored unless they belong to this very polyline. */
  private val roads = roads?.takeIf { it.segments == route.size / 2 - 1 }

  /** The route's segments on a grid; also what [HazardRouteFilter] measures points against. */
  val index = HazardRouteFilter.RouteIndex(route)

  init {
    builds.incrementAndGet()
  }

  /** Metres from the start of the route to each of its points. */
  private val cumulative = DoubleArray(route.size / 2).also { c ->
    for (i in 1 until c.size) c[i] = c[i - 1] + WatchedZone.meters(route[2 * i - 2], route[2 * i - 1], route[2 * i], route[2 * i + 1])
  }

  /**
   * The part of the route on a zone, as metres along the route. [sure] is false when only the shape
   * of the road speaks for it and another road could have the same shape: warned about, not painted.
   */
  class Stretch(val startM: Double, val endM: Double, val sure: Boolean = true)

  /**
   * The stretch of the route that runs along [zone], or null when the route does not follow it.
   * Both ends on the route: everything between them, whatever the road does there. Otherwise the
   * route starts, ends, joins or leaves inside the zone: the longest part that stays by the zone
   * and advances along it (a road that only crosses the zone does not advance). The road's number,
   * where the route and the zone both have one, goes before the shape of the road.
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
      if (s.endM - s.startM <= MAX_DETOUR * zoneM + 2_000) return s.takeUnless { isOtherRoad(zone, it) }
    }
    val chord = line.size == 2
    val oneEnd = atA != null || atB != null
    if (chord && !oneEnd) {
      // Only two ends to go by, neither on the route: the trip must lie inside the zone as a whole.
      val n = route.size
      if (!inEllipse(route[0], route[1], a, b, zoneM) || !inEllipse(route[n - 2], route[n - 1], a, b, zoneM)) return null
    }
    val end = atA ?: atB
    val from = if (atA != null) a else b
    val other = if (atA != null) b else a
    if (chord && end != null) byRoadNumber(zone, end, from, other, zoneM)?.let { return it }
    val near = { lat: Double, lon: Double ->
      if (!chord) WatchedZone.project(line, lat, lon).distanceM <= LINE_CORRIDOR_M
      else inEllipse(lat, lon, a, b, zoneM) && (oneEnd || WatchedZone.project(line, lat, lon).distanceM <= CHORD_CORRIDOR_M)
    }
    val run = longestRun(zone, line, near) ?: return null
    if (end == null) return run.takeUnless { isOtherRoad(zone, it) }
    val kept = if (end <= run.startM || end >= run.endM) {
      run
    } else {
      // The route passes this end of the zone: keep the side that leads towards the other end.
      val atStart = pointAt(run.startM)
      val atEnd = pointAt(run.endM)
      val startIsInside = WatchedZone.meters(atStart[0], atStart[1], other[0], other[1]) <
        WatchedZone.meters(atEnd[0], atEnd[1], other[0], other[1])
      val cut = if (startIsInside) Stretch(run.startM, end) else Stretch(end, run.endM)
      cut.takeIf { it.endM - it.startM >= MIN_STRETCH_M } ?: return null
    }
    if (isOtherRoad(zone, kept)) return null
    return if (chord) byShape(kept, end, from, other) else kept
  }

  /** True when the route's own road numbers say that [s] runs on another road than [zone]'s. */
  private fun isOtherRoad(zone: Hazard, s: Stretch): Boolean {
    val match = matches(zone) ?: return false
    var other = 0.0
    var same = 0.0
    var i = segmentAt(s.startM)
    while (i < cumulative.size - 1 && cumulative[i] < s.endM) {
      val m = minOf(cumulative[i + 1], s.endM) - maxOf(cumulative[i], s.startM)
      when (match[roads!!.runOf(i)]) {
        WatchedZone.RoadMatch.SAME -> same += m
        WatchedZone.RoadMatch.OTHER -> other += m
        WatchedZone.RoadMatch.UNKNOWN -> {}
      }
      i++
    }
    // A few metres of the zone's road at its end, before the route turns off it, are not a drive along it.
    return same < MIN_STRETCH_M && other > (s.endM - s.startM) / 2
  }

  /** What each run of the route's road numbers says about [zone], or null when none are known. */
  private fun matches(zone: Hazard): Array<WatchedZone.RoadMatch>? {
    val r = roads ?: return null
    return Array(r.runs) { WatchedZone.roadMatch(zone, r.text(it)) }
  }

  /**
   * The part of the route that stays on the zone's own road, by number, from the zone end it passes
   * (at [endM] along the route) towards the other end, however the road bends. Pieces without the
   * number (a roundabout, a slip road, a gap in the map) are bridged up to [ROAD_GAP_M]. Null when
   * the numbers do not show such a part.
   */
  private fun byRoadNumber(zone: Hazard, endM: Double, from: List<Double>, other: List<Double>, zoneM: Double): Stretch? {
    val match = matches(zone) ?: return null
    var best: Stretch? = null
    for (step in intArrayOf(1, -1)) {
      var i = segmentAt(endM)
      var at = endM
      var last = endM
      var same = 0.0
      while (i >= 0 && i < cumulative.size - 1) {
        val next = if (step > 0) cumulative[i + 1] else cumulative[i]
        val p = pointAt(next)
        if (!inEllipse(p[0], p[1], from, other, zoneM)) break
        if (match[roads!!.runOf(i)] == WatchedZone.RoadMatch.SAME) {
          same += abs(next - at)
          last = next
        } else if (abs(next - last) > ROAD_GAP_M) {
          break
        }
        at = next
        i += step
      }
      if (same < MIN_STRETCH_M) continue
      val q = pointAt(last)
      val nearer = WatchedZone.meters(from[0], from[1], other[0], other[1]) - WatchedZone.meters(q[0], q[1], other[0], other[1])
      if (nearer < MIN_NEARER * abs(last - endM)) continue // the zone's road, but away from the zone
      if (best == null || abs(last - endM) > best!!.endM - best!!.startM) best = Stretch(minOf(endM, last), maxOf(endM, last))
    }
    return best
  }

  /**
   * [s] judged by its shape alone, for a zone of which only the two ends are known and the route
   * passes one ([from], at [endM] along the route). It leaves that end towards [other] within
   * [FORK_MAX_DEG]: the zone. It starts off to one side but turns back towards the zone's direction:
   * a bend of the zone's road, or another road that later runs parallel; the shape cannot tell, so
   * it is kept as not [Stretch.sure]. It keeps its angle: a fork, null.
   */
  private fun byShape(s: Stretch, endM: Double, from: List<Double>, other: List<Double>): Stretch? {
    val start = endM.coerceIn(s.startM, s.endM)
    // The stretch lies on one side of the end; go along it away from the end.
    val sign = if (s.endM - start >= start - s.startM) 1 else -1
    val length = if (sign > 0) s.endM - start else start - s.startM
    if (length < 1.0) return s
    val zoneBearing = bearing(from, other)
    fun off(m0: Double, m1: Double) = HazardRouteFilter.headingDeltaDeg(bearing(pointAt(start + sign * m0), pointAt(start + sign * m1)), zoneBearing)
    val first = off(0.0, minOf(length, FORK_CHECK_M))
    if (first <= FORK_MAX_DEG) return s
    var m = FORK_CHECK_M / 2
    while (m + FORK_CHECK_M <= length) {
      val later = off(m, m + FORK_CHECK_M)
      if (later <= FORK_MAX_DEG || later <= first - TURNS_BACK_DEG) return Stretch(s.startM, s.endM, sure = false)
      m += FORK_CHECK_M / 2
    }
    return null
  }

  /** The segment that holds [m] metres along the route. */
  private fun segmentAt(m: Double): Int {
    var i = java.util.Arrays.binarySearch(cumulative, m)
    if (i < 0) i = -i - 2
    return i.coerceIn(0, cumulative.size - 2)
  }

  private fun bearing(p: List<Double>, q: List<Double>): Double {
    val dx = (q[1] - p[1]) * Math.cos(Math.toRadians((p[0] + q[0]) / 2))
    return (Math.toDegrees(Math.atan2(dx, q[0] - p[0])) + 360.0) % 360.0
  }

  /** True when the route drives [zone] from its line's last point towards its first. Unknown -> false. */
  fun runsAgainst(zone: Hazard): Boolean {
    val (a, b) = WatchedZone.ends(zone) ?: return false
    val s = stretchOn(zone) ?: return false
    val p = pointAt(s.startM)
    val q = pointAt(s.endM)
    // Along the route the driver comes nearer to the end he drives towards.
    val gainA = WatchedZone.meters(p[0], p[1], a[0], a[1]) - WatchedZone.meters(q[0], q[1], a[0], a[1])
    val gainB = WatchedZone.meters(p[0], p[1], b[0], b[1]) - WatchedZone.meters(q[0], q[1], b[0], b[1])
    return gainA > gainB
  }

  /** Both ends of [zone] are on the route, but the route's road numbers say it is on another road there. */
  fun isOnAnotherRoad(zone: Hazard): Boolean {
    val (a, b) = WatchedZone.ends(zone) ?: return false
    if (roads == null) return false
    val atA = project(a[0], a[1]) ?: return false
    val atB = project(b[0], b[1]) ?: return false
    return isOtherRoad(zone, Stretch(minOf(atA, atB), maxOf(atA, atB)))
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
    val i = segmentAt(m)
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
    // A zone known by its two ends only may bend as far from the straight line as its ellipse is
    // wide (half the length times sqrt(slack² - 1)): look that far around its box, or a road that
    // bends is cut in pieces where it leaves a narrow box.
    val around = if (line.size == 2) maxOf(CHORD_CORRIDOR_M, 0.29 * WatchedZone.lengthM(zone)) else CHORD_CORRIDOR_M
    for (i in index.segmentsNear(box[0], box[2], box[1], box[3], around)) {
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

  companion object {
    /** How many paths were built since the app started (tests: one per route, not one per fix). */
    val builds = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The last route each thread asked about. A path costs megabytes on a long route (its index
     * and its distances), and the same route is asked about on every GPS fix and every map move.
     * Per thread because a path's index keeps scratch state between calls: the alert thread and
     * the map thread each hold their own.
     */
    private val last = ThreadLocal<RoutePath?>()

    /** The path of [route]: the one built last on this thread when the route is the same, else a new one. */
    fun of(route: DoubleArray, roads: RouteRoads? = null): RoutePath {
      val held = last.get()
      if (held != null && held.given == roads && (held.route === route || java.util.Arrays.equals(held.route, route))) return held
      return RoutePath(route, roads).also { last.set(it) }
    }

    /** Same room for bends as kSectionSlack in libs/map/route_highlights.cpp. */
    private const val ELLIPSE_SLACK = 1.15
    private const val LINE_CORRIDOR_M = 60.0
    private const val CHORD_CORRIDOR_M = 500.0
    private const val MAX_DETOUR = 3.0
    private const val MIN_STRETCH_M = 300.0
    /** Share of a stretch that must be progress along the zone. */
    private const val MIN_ADVANCE = 0.6
    private const val SAMPLE_M = 100.0
    /** How far from a zone end the route's direction is read, and how far off the zone's it may be. */
    private const val FORK_CHECK_M = 1_000.0
    private const val FORK_MAX_DEG = 15.0
    /** A road that turns back by this much towards the zone's direction may be the zone's, bending. */
    private const val TURNS_BACK_DEG = 10.0
    /** Longest piece without the zone's road number inside a stretch of that road. */
    private const val ROAD_GAP_M = 500.0
    /** Share of a stretch by road number that must bring the driver nearer the zone's other end. */
    private const val MIN_NEARER = 0.3
  }
}

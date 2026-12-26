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

  /** The part of the route on a zone, as metres along the route: spoken always, painted only when [sure]. */
  class Stretch(val startM: Double, val endM: Double, val sure: Boolean) {
    val lengthM: Double get() = endM - startM
  }

  /**
   * The stretch of the route that is on [zone], or null. The one place that decides, by one rule:
   *
   * 1. The road's number is the zone's: spoken and painted, on exactly the part that carries it.
   * 2. The road's number is another: neither.
   * 3. Nothing can tell (no number on one side): spoken where the route runs by the zone, not painted.
   *
   * A zone that comes with its road's own line, not just its two ends, needs no number: a route on
   * that line is on that road, so 3 is painted too.
   */
  fun stretchOn(zone: Hazard): Stretch? {
    val (a, b) = WatchedZone.ends(zone) ?: return null
    val line = zone.line ?: return null
    val drawn = line.size > 2
    val zoneM = WatchedZone.lengthM(zone)
    val atA = project(a[0], a[1])
    val atB = project(b[0], b[1])
    val match = roads?.let { matcher(zone, it) }
    // Both ends on the route: everything between them, whatever the road does there, unless the
    // route comes back to the other end by a long way round.
    if (atA != null && atB != null && abs(atA - atB) <= MAX_DETOUR * zoneM + 2_000) {
      val whole = minOf(atA, atB) to maxOf(atA, atB)
      match?.let { m -> sameRoad(whole, m)?.let { return Stretch(it.first, it.second, sure = true) } }
      return Stretch(whole.first, whole.second, drawn).takeUnless { match != null && isMostlyOther(whole, match) }
    }
    // The route starts, ends, joins or leaves inside the zone: the pieces of it that lie by the
    // zone, cut where it passes an end.
    val cuts = listOfNotNull(atA, atB)
    val pieces = piecesBy(zone, cuts) { lat, lon ->
      if (drawn) WatchedZone.project(line, lat, lon).distanceM <= LINE_CORRIDOR_M else inEllipse(lat, lon, a, b, zoneM)
    }
    if (match != null) {
      pieces.mapNotNull { sameRoad(it, match) }.filter { advance(line, it) >= MIN_ADVANCE_NUMBERED * length(it) }
        .maxByOrNull(::length)?.let { return Stretch(it.first, it.second, sure = true) }
    }
    if (!drawn && cuts.isEmpty() && !isInside(a, b, zoneM)) return null
    val best = pieces.map { if (drawn) it else whileAdvancing(line, it) }
      .filter { length(it) >= MIN_STRETCH_M && advance(line, it) >= MIN_ADVANCE * length(it) }
      .filterNot { match != null && isMostlyOther(it, match) }
      .maxByOrNull(::length) ?: return null
    return Stretch(best.first, best.second, drawn)
  }

  /** What the number of each route segment says about [zone]. */
  private fun matcher(zone: Hazard, roads: RouteRoads): (Int) -> WatchedZone.RoadMatch {
    val refs = WatchedZone.refsFor(zone, zone.road)
    val runs = roads.refsFor(zone)
    return { segment -> WatchedZone.roadMatch(zone, refs, runs[roads.runOf(segment)]) }
  }

  private fun length(piece: Pair<Double, Double>) = piece.second - piece.first

  /** How far [piece] of the route brings the driver along [line], in either direction. */
  private fun advance(line: List<List<Double>>, piece: Pair<Double, Double>) = abs(alongLine(line, piece.second) - alongLine(line, piece.first))

  private fun alongLine(line: List<List<Double>>, m: Double): Double {
    val p = pointAt(m)
    return WatchedZone.project(line, p[0], p[1]).alongM
  }

  /**
   * The longest part of [piece] on the zone's road, by number. A gap without a number (a tunnel, a
   * slip road, a hole in the map) does not end it when the number comes back; another road's number
   * does, but for the few metres of a junction. Null when it is not a drive along that road.
   */
  private fun sameRoad(piece: Pair<Double, Double>, match: (Int) -> WatchedZone.RoadMatch): Pair<Double, Double>? {
    var best: Pair<Double, Double>? = null
    var start = -1.0
    var end = -1.0
    var other = 0.0
    fun close() {
      if (start >= 0 && end - start >= MIN_STRETCH_M && end - start > (best?.let(::length) ?: 0.0)) best = start to end
      start = -1.0
    }
    eachSegment(piece) { segment, from, to ->
      when (match(segment)) {
        WatchedZone.RoadMatch.SAME -> {
          if (start >= 0 && other > JUNCTION_M) close()
          if (start < 0) start = from
          end = to
          other = 0.0
        }
        WatchedZone.RoadMatch.OTHER -> other += to - from
        WatchedZone.RoadMatch.UNKNOWN -> {}
      }
    }
    close()
    return best
  }

  private fun isMostlyOther(piece: Pair<Double, Double>, match: (Int) -> WatchedZone.RoadMatch): Boolean {
    var other = 0.0
    eachSegment(piece) { segment, from, to -> if (match(segment) == WatchedZone.RoadMatch.OTHER) other += to - from }
    return other > length(piece) / 2
  }

  private inline fun eachSegment(piece: Pair<Double, Double>, action: (Int, Double, Double) -> Unit) {
    var i = segmentAt(piece.first)
    while (i < cumulative.size - 1 && cumulative[i] < piece.second) {
      val from = maxOf(cumulative[i], piece.first)
      val to = minOf(cumulative[i + 1], piece.second)
      if (to > from) action(i, from, to)
      i++
    }
  }

  /** [piece] without the parts before and after that bring the driver no farther along the zone: he has left it there. */
  private fun whileAdvancing(line: List<List<Double>>, piece: Pair<Double, Double>): Pair<Double, Double> {
    val steps = maxOf(1, ceil(length(piece) / SAMPLE_M).toInt())
    val at = DoubleArray(steps + 1) { piece.first + length(piece) * it / steps }
    val along = DoubleArray(steps + 1) { alongLine(line, at[it]) }
    val low = along.min() + STANDSTILL_M
    val high = along.max() - STANDSTILL_M
    val forward = along.last() >= along.first()
    val from = along.indexOfLast { if (forward) it <= low else it >= high }
    val to = along.withIndex().indexOfFirst { (i, m) -> i >= from && if (forward) m >= high else m <= low }
    return if (to > from) at[from] to at[to] else piece
  }

  /** True when the whole trip lies by the zone: it starts and ends inside it. */
  private fun isInside(a: List<Double>, b: List<Double>, zoneM: Double): Boolean {
    val n = route.size
    return inEllipse(route[0], route[1], a, b, zoneM) && inEllipse(route[n - 2], route[n - 1], a, b, zoneM)
  }

  /** The segment that holds [m] metres along the route. */
  private fun segmentAt(m: Double): Int {
    var i = java.util.Arrays.binarySearch(cumulative, m)
    if (i < 0) i = -i - 2
    return i.coerceIn(0, cumulative.size - 2)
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

  /** The pieces of the route where [near] holds, in route order, cut at [cuts] (metres along the route). */
  private fun piecesBy(zone: Hazard, cuts: List<Double>, near: (Double, Double) -> Boolean): List<Pair<Double, Double>> {
    val box = LineBounds.of(zone) ?: return emptyList()
    val out = ArrayList<Pair<Double, Double>>()
    var start = -1.0
    var end = -1.0
    fun close() {
      if (start >= 0) {
        var from = start
        for (cut in cuts.sorted()) if (cut > from && cut < end) {
          out.add(from to cut)
          from = cut
        }
        out.add(from to end)
      }
      start = -1.0
    }
    var previous = -2
    // A zone known by its two ends only may bend as far from the straight line as its ellipse is
    // wide (half the length times sqrt(slack² - 1)): look that far around its box, or a road that
    // bends is cut in pieces where it leaves a narrow box.
    val around = if (zone.line!!.size == 2) maxOf(CHORD_CORRIDOR_M, 0.29 * WatchedZone.lengthM(zone)) else LINE_CORRIDOR_M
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
    return out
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
    /** Share of a stretch that must be progress along the zone; by number the road may wind more. */
    private const val MIN_ADVANCE = 0.6
    private const val MIN_ADVANCE_NUMBERED = 0.3
    private const val SAMPLE_M = 100.0
    /** Progress along the zone too small to count. */
    private const val STANDSTILL_M = 20.0
    /** Longest piece with another road's number inside a stretch of the zone's road. */
    private const val JUNCTION_M = 500.0
  }
}

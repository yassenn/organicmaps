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

  /** A part of the route on a zone, as metres along the route: painted only when [sure]. */
  class Stretch(val startM: Double, val endM: Double, val sure: Boolean) {
    val lengthM: Double get() = endM - startM
  }

  /**
   * The parts of the route that are on [zone], in route order; none when it is not on it. The one
   * place that decides, by one rule:
   *
   * 1. The road's number is the zone's: spoken and painted, on every part that carries it.
   * 2. The road's number is another: neither.
   * 3. Nothing can tell (no number on one side): spoken where the route runs close by the zone, not painted.
   *
   * A zone that comes with its road's own line, not just its two ends, needs no number: where the
   * route follows that line it is on that road, and only there.
   */
  fun stretchesOn(zone: Hazard): List<Stretch> {
    val (a, b) = WatchedZone.ends(zone) ?: return emptyList()
    val line = zone.line ?: return emptyList()
    val zoneM = WatchedZone.lengthM(zone)
    val ends = listOf(project(a[0], a[1]), project(b[0], b[1]))
    val cuts = ends.filterNotNull()
    val says = roads?.let { matcher(zone, it) }
    fun follows(piece: Pair<Double, Double>) = length(piece) >= MIN_STRETCH_M && advance(line, piece) >= MIN_ADVANCE * length(piece) &&
      (says == null || !isMostlyOther(piece, says))
    if (line.size > 2) {
      return piecesBy(zone, cuts) { lat, lon -> WatchedZone.project(line, lat, lon).distanceM <= LINE_CORRIDOR_M }
        .filter(::follows).map { Stretch(it.first, it.second, sure = true) }
    }

    // Both ends on the route: everything between them, whatever the road does there, unless the
    // route comes back to the other end by a long way round. Otherwise the route starts, ends,
    // joins or leaves inside the zone: the pieces of it inside, cut where it passes an end.
    val whole = if (cuts.size == 2 && abs(cuts[0] - cuts[1]) <= MAX_DETOUR * zoneM + 2_000) cuts.min() to cuts.max() else null
    if (says != null) {
      val numbered = if (whole != null) sameRoad(whole, says)
      else piecesBy(zone, cuts) { lat, lon -> inEllipse(lat, lon, a, b, zoneM) }
        .flatMap { sameRoad(it, says) }.filter { advance(line, it) >= MIN_ADVANCE_NUMBERED * length(it) }
      if (numbered.isNotEmpty()) return numbered.map { Stretch(it.first, it.second, sure = true) }
    }
    if (whole != null) return if (says != null && isMostlyOther(whole, says)) emptyList() else listOf(Stretch(whole.first, whole.second, sure = false))
    // Neither end on the route: only a trip that stays close to the zone's line from start to end,
    // or any road in the wide country a long zone's shape covers would be announced. The cost: a
    // trip on the zone's own road, where the route has no number and the road swings more than
    // [CHORD_CORRIDOR_M] off the straight line, is not warned.
    if (cuts.isEmpty() && !staysInside(line, a, b, zoneM)) return emptyList()
    val pieces = piecesBy(zone, cuts) { lat, lon -> inEllipse(lat, lon, a, b, zoneM) }
    val best = pieces.map { whileAdvancing(line, it) }.filter(::follows).maxByOrNull(::length) ?: return emptyList()
    return listOf(Stretch(best.first, best.second, sure = false))
  }

  /** What a route segment's number says about a zone; [UNPROVEN]: it has a number, and that proves nothing. */
  private enum class Says { SAME, OTHER, UNPROVEN, NOTHING }

  private fun matcher(zone: Hazard, roads: RouteRoads): (Int) -> Says {
    val refs = WatchedZone.refsFor(zone, zone.road)
    val says = roads.refsFor(zone).map {
      when (WatchedZone.roadMatch(zone, refs, it)) {
        WatchedZone.RoadMatch.SAME -> Says.SAME
        WatchedZone.RoadMatch.OTHER -> Says.OTHER
        WatchedZone.RoadMatch.UNKNOWN -> if (it.isEmpty()) Says.NOTHING else Says.UNPROVEN
      }
    }
    return { segment -> says[roads.runOf(segment)] }
  }

  private fun length(piece: Pair<Double, Double>) = piece.second - piece.first

  /** How far [piece] of the route brings the driver along [line], in either direction. */
  private fun advance(line: List<List<Double>>, piece: Pair<Double, Double>) = abs(alongLine(line, piece.second) - alongLine(line, piece.first))

  private fun alongLine(line: List<List<Double>>, m: Double): Double {
    val p = pointAt(m)
    return WatchedZone.project(line, p[0], p[1]).alongM
  }

  /** Metres [from]..[to] of the route, of which [same] carry the zone's number. */
  private class Numbered(val from: Double, var to: Double, var same: Double)

  /**
   * The parts of [piece] on the zone's road, by number. Every one holds [MIN_STRETCH_M] of road that
   * really carries the number. A junction's few metres without it, or with another road's, do not
   * end a part. A longer gap without any number (a tunnel, a hole in the map) does not either when
   * there is such a part on both sides of it. Another road's number does.
   */
  private fun sameRoad(piece: Pair<Double, Double>, says: (Int) -> Says): List<Pair<Double, Double>> {
    val parts = ArrayList<Numbered>()
    val open = ArrayList<Boolean>() // the gap before each part holds no number at all
    var other = 0.0
    var unproven = false
    eachSegment(piece) { segment, from, to ->
      when (says(segment)) {
        Says.SAME -> {
          val last = parts.lastOrNull()
          if (last != null && !unproven && from - last.to <= JUNCTION_M) {
            last.to = to
            last.same += to - from
          } else {
            parts.add(Numbered(from, to, to - from))
            open.add(!unproven && other <= JUNCTION_M)
          }
          other = 0.0
          unproven = false
        }
        Says.OTHER -> other += to - from
        Says.UNPROVEN -> unproven = true
        Says.NOTHING -> {}
      }
    }
    val out = ArrayList<Numbered>()
    var bridge = false
    for ((k, part) in parts.withIndex()) {
      if (!open[k]) bridge = false
      if (part.same < MIN_STRETCH_M) continue
      if (bridge) out.last().to = part.to else out.add(part)
      bridge = true
    }
    return out.map { it.from to it.to }
  }

  private fun isMostlyOther(piece: Pair<Double, Double>, says: (Int) -> Says): Boolean {
    var other = 0.0
    eachSegment(piece) { segment, from, to -> if (says(segment) == Says.OTHER) other += to - from }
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

  /** True when the whole trip lies inside the zone and close to its line ([line] is straight, so its points tell). */
  private fun staysInside(line: List<List<Double>>, a: List<Double>, b: List<Double>, zoneM: Double): Boolean =
    (0 until route.size step 2).all { i ->
      inEllipse(route[i], route[i + 1], a, b, zoneM) && WatchedZone.project(line, route[i], route[i + 1]).distanceM <= CHORD_CORRIDOR_M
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
    val parts = stretchesOn(zone)
    if (parts.isEmpty()) return false
    val p = pointAt(parts.first().startM)
    val q = pointAt(parts.last().endM)
    // Along the route the driver comes nearer to the end he drives towards.
    val gainA = WatchedZone.meters(p[0], p[1], a[0], a[1]) - WatchedZone.meters(q[0], q[1], a[0], a[1])
    val gainB = WatchedZone.meters(p[0], p[1], b[0], b[1]) - WatchedZone.meters(q[0], q[1], b[0], b[1])
    return gainA > gainB
  }

  /**
   * [zone] as a driver at [lat], [lon] has it before him: its line runs along the route from the
   * first part he has not driven yet to the end of the last one. So the warning comes at that part,
   * and driving on through the gaps between the parts stays one pass of one zone. Unchanged when the
   * route is not on it.
   */
  fun fitted(zone: Hazard, lat: Double, lon: Double): Hazard {
    val parts = stretchesOn(zone)
    if (parts.isEmpty()) return zone
    val here = if (parts.size > 1) project(lat, lon) else null
    val next = parts.firstOrNull { here == null || it.endM > here } ?: parts.last()
    return along(zone, Stretch(next.startM, parts.last().endM, next.sure))
  }

  /** [zone] with [s] of the route as its line. */
  fun along(zone: Hazard, s: Stretch): Hazard {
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
    /** The least road worth a word; by number, metres that carry the number. */
    private const val MIN_STRETCH_M = 300.0
    /** Share of a stretch that must be progress along the zone; by number the road may wind more. */
    private const val MIN_ADVANCE = 0.6
    private const val MIN_ADVANCE_NUMBERED = 0.3
    private const val SAMPLE_M = 100.0
    /** Progress along the zone too small to count. */
    private const val STANDSTILL_M = 20.0
    /** Longest piece without the zone's road number that is only a junction on it. */
    private const val JUNCTION_M = 500.0
  }
}

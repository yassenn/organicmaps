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

  /** A [Stretch] and how it lies on the zone: metres along the zone's line at its two ends. */
  private class Part(val s: Stretch, val fromM: Double, val toM: Double, val forward: Boolean, val whole: Int = -1)

  fun isSameRoute(other: RoutePath) = route === other.route || route.contentEquals(other.route)

  /** [passesOver] is asked several times for every fix; the zones around are few. */
  private val passesKnown = HashMap<Hazard, List<List<Stretch>>>()

  /** The parts of the route that are on [zone], in route order; none when it is not on it. */
  fun stretchesOn(zone: Hazard): List<Stretch> = passesOver(zone).flatten()

  /**
   * The route's passes over [zone], each with its parts, in route order; none when the route is not
   * on it. The one place that decides, by one rule:
   *
   * 1. The road's number is the zone's: spoken and painted, on every part that carries it.
   * 2. The road's number is another: neither.
   * 3. Nothing can tell (no number on one side): spoken where the route runs close by the zone, not painted.
   *
   * A zone that comes with its road's own line, not just its two ends, needs no number: where the
   * route follows that line it is on that road. Beside the line a matching number is spoken, not painted.
   *
   * A pass is one drive along the zone, in one direction: turning back ends it, and so does a gap
   * much longer than what is left of the zone. A one-way zone has only the passes along its line.
   */
  fun passesOver(zone: Hazard): List<List<Stretch>> {
    if (passesKnown.size > MAX_KNOWN) passesKnown.clear()
    return passesKnown.getOrPut(zone) { findPasses(zone) }
  }

  private fun findPasses(zone: Hazard): List<List<Stretch>> {
    val (a, b) = WatchedZone.ends(zone) ?: return emptyList()
    val line = zone.line ?: return emptyList()
    val zoneM = WatchedZone.lengthM(zone)
    val says = roads?.let { matcher(zone, it) }
    val turnM = minOf(TURN_M, zoneM / 2)
    // Every time the route comes by one of the zone's ends.
    val ends = (passings(a).map { it to true } + passings(b).map { it to false }).sortedBy { it.first }
    val cuts = ends.map { it.first }

    val found = ArrayList<Part>()
    fun add(piece: Pair<Double, Double>, sure: Boolean) {
      val from = alongLine(line, piece.first)
      val to = alongLine(line, piece.second)
      found.add(Part(Stretch(piece.first, piece.second, sure), from, to, to >= from))
    }
    fun follows(piece: Pair<Double, Double>) = length(piece) >= MIN_STRETCH_M && advance(line, piece) >= MIN_ADVANCE * length(piece) &&
      (says == null || !isMostlyOther(piece, says))
    fun numbered(pieces: List<Pair<Double, Double>>) = if (says == null) emptyList() else
      pieces.flatMap { sameRoad(it, says) }.filter { advance(line, it) >= MIN_ADVANCE_NUMBERED * length(it) }

    if (line.size > 2) {
      val on = turns(line, turnM, piecesBy(zone, cuts, LINE_CORRIDOR_M) { lat, lon -> WatchedZone.project(line, lat, lon).distanceM <= LINE_CORRIDOR_M })
        .filter(::follows)
      for (piece in on) add(piece, sure = true)
      val beside = numbered(turns(line, turnM, piecesBy(zone, cuts, CHORD_CORRIDOR_M) { lat, lon -> WatchedZone.project(line, lat, lon).distanceM <= CHORD_CORRIDOR_M }))
      for (piece in beside) for (rest in without(piece, on)) if (length(rest) >= MIN_STRETCH_M) add(rest, sure = false)
    } else {
      // From one end of the zone to the other: everything between them, whatever the road does
      // there, unless the route comes to the other end by a long way round.
      val wholes = ArrayList<Pair<Double, Double>>()
      for (k in 1 until ends.size) {
        val piece = cuts[k - 1] to cuts[k]
        if (ends[k - 1].second == ends[k].second || length(piece) > MAX_DETOUR * zoneM + 2_000) continue
        wholes.add(piece)
        val same = if (says == null) emptyList() else sameRoad(piece, says)
        val stretches = if (same.isNotEmpty()) same.map { Stretch(it.first, it.second, sure = true) }
        else if (says != null && isMostlyOther(piece, says)) emptyList()
        else listOf(Stretch(piece.first, piece.second, sure = false))
        for (s in stretches) found.add(Part(s, 0.0, 0.0, forward = ends[k - 1].second, whole = k))
      }
      // Elsewhere the route starts, ends, joins, leaves or turns back inside the zone: the pieces
      // of it inside, cut where it passes an end.
      // Beside a pass from end to end, only a drive on that same road is another pass: the road
      // going on beyond the end, however it winds, is not on the zone.
      val pieces = turns(line, turnM, piecesBy(zone, cuts, bendM(zoneM)) { lat, lon -> inEllipse(lat, lon, a, b, zoneM) }
        .filter { piece -> wholes.none { piece.first < it.second && piece.second > it.first } })
        .filter { piece -> wholes.isEmpty() || runsOn(wholes, piece) }
      val same = numbered(pieces)
      for (piece in same) add(piece, sure = true)
      // By no number, only from an end of the zone on. With no end on the route, only a trip that
      // stays close to the zone's line from start to end, or any road in the wide country a long
      // zone's shape covers would be announced. The cost: a trip on the zone's own road, where the
      // route has no number and the road swings more than [CHORD_CORRIDOR_M] off the straight
      // line, is not warned.
      if (found.none { it.s.sure } && (cuts.isNotEmpty() || staysInside(line, a, b, zoneM))) {
        for (piece in pieces) {
          if (cuts.isNotEmpty() && cuts.none { abs(it - piece.first) <= JUNCTION_M || abs(it - piece.second) <= JUNCTION_M }) continue
          val on = whileAdvancing(line, piece)
          if (follows(on)) add(on, sure = false)
        }
      }
    }

    val passes = ArrayList<ArrayList<Part>>()
    for (part in found.sortedBy { it.s.startM }) {
      val before = passes.lastOrNull()?.last()
      if (before != null && isSamePass(before, part, zoneM, turnM)) passes.last().add(part) else passes.add(arrayListOf(part))
    }
    return passes.filter { it[0].forward || !WatchedZone.isOneWay(zone) }.map { pass -> pass.map { it.s } }
  }

  private fun isSamePass(before: Part, next: Part, zoneM: Double, turnM: Double): Boolean {
    if (before.whole >= 0 || next.whole >= 0) return before.whole == next.whole
    if (before.forward != next.forward) return false
    if ((if (next.forward) before.toM - next.fromM else next.fromM - before.toM) > turnM) return false
    val left = if (before.forward) zoneM - before.toM else before.toM
    return next.s.startM - before.s.endM <= MAX_DETOUR * left + 2_000
  }

  /**
   * [pieces], cut where the driver turns back: from there on he loses more than [turnM] of his way
   * along [line]. A piece that brings him nowhere as a whole holds a shorter turn, or is none.
   */
  private fun turns(line: List<List<Double>>, turnM: Double, pieces: List<Pair<Double, Double>>): List<Pair<Double, Double>> =
    cutAtTurns(line, turnM, pieces).flatMap { piece ->
      if (advance(line, piece) >= MIN_ADVANCE_NUMBERED * length(piece)) listOf(piece) else cutAtTurns(line, minOf(turnM, MIN_STRETCH_M), listOf(piece))
    }

  private fun cutAtTurns(line: List<List<Double>>, turnM: Double, pieces: List<Pair<Double, Double>>): List<Pair<Double, Double>> =
    pieces.flatMap { piece ->
      val steps = maxOf(1, ceil(length(piece) / SAMPLE_M).toInt())
      val at = DoubleArray(steps + 1) { piece.first + length(piece) * it / steps }
      val along = DoubleArray(steps + 1) { alongLine(line, at[it]) }
      val cutAt = arrayListOf(piece.first)
      var low = 0
      var high = 0
      var way = 0 // 1: along the line, -1: against it, 0: not known yet
      for (i in 1..steps) {
        if (along[i] > along[high]) high = i
        if (along[i] < along[low]) low = i
        if (way >= 0 && along[high] - along[i] > turnM) {
          cutAt.add(turnNear(line, at[high], piece, 1))
          way = -1
          low = i
          high = i
        } else if (way <= 0 && along[i] - along[low] > turnM) {
          cutAt.add(turnNear(line, at[low], piece, -1))
          way = 1
          low = i
          high = i
        }
      }
      cutAt.add(piece.second)
      cutAt.zipWithNext().filter { length(it) > 0 }
    }

  /** True when most of [piece] of the route runs on the road that one of [wholes], other pieces of it, drives. */
  private fun runsOn(wholes: List<Pair<Double, Double>>, piece: Pair<Double, Double>): Boolean {
    val steps = maxOf(1, ceil(length(piece) / SAMPLE_M).toInt())
    val on = (0..steps).count { k ->
      val p = pointAt(piece.first + length(piece) * k / steps)
      index.segmentsNear(p[0], p[1], p[0], p[1], SAME_ROAD_M).any { i ->
        val at = cumulative[i / 2]
        wholes.any { at >= it.first && at < it.second } &&
          WatchedZone.project(route[i], route[i + 1], route[i + 2], route[i + 3], p[0], p[1]).distanceM <= SAME_ROAD_M
      }
    }
    return 2 * on > steps + 1
  }

  /** The point of the route where he turns, near [m] (known to [SAMPLE_M]): farthest along [line], or nearest its start for [way] -1. */
  private fun turnNear(line: List<List<Double>>, m: Double, piece: Pair<Double, Double>, way: Int): Double {
    var best = m
    var k = segmentAt(maxOf(piece.first, m - SAMPLE_M)) + 1
    while (k < cumulative.size && cumulative[k] < minOf(piece.second, m + SAMPLE_M)) {
      if (cumulative[k] > piece.first && way * alongLine(line, cumulative[k]) > way * alongLine(line, best)) best = cumulative[k]
      k++
    }
    return best
  }

  /** What is left of [piece] without [others] (in route order). */
  private fun without(piece: Pair<Double, Double>, others: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
    val out = ArrayList<Pair<Double, Double>>()
    var from = piece.first
    for (o in others) {
      if (o.second <= from || o.first >= piece.second) continue
      if (o.first > from) out.add(from to o.first)
      from = o.second
    }
    if (from < piece.second) out.add(from to piece.second)
    return out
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

  /** A zone as the driver has it before him, and which of the route's passes over it that is. */
  class Ahead(val zone: Hazard, val pass: Int)

  /**
   * [zone] as a driver [hereM] metres along the route has it before him (null: not known, taken as
   * the start): its line runs along the route from the first part of this pass he has not driven yet
   * to the end of the pass. So the warning comes at that part, and driving on through the gaps
   * between the parts stays one pass of one zone. The next pass counts once he comes near it. Null
   * when the route is not on the zone.
   */
  fun ahead(zone: Hazard, hereM: Double?): Ahead? {
    val passes = passesOver(zone)
    if (passes.isEmpty()) return null
    val here = hereM ?: 0.0
    var k = passes.indexOfFirst { it.last().endM > here }.let { if (it < 0) passes.size - 1 else it }
    if (k > 0 && here < passes[k].first().startM - APPROACH_M) k--
    val next = passes[k].firstOrNull { it.endM > here } ?: passes[k].last()
    return Ahead(along(zone, Stretch(next.startM, passes[k].last().endM, next.sure)), k)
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

  /** Where the route comes by [p], within [WatchedZone.END_CORRIDOR_METERS]: metres along it, once for each time. */
  private fun passings(p: List<Double>): List<Double> {
    val out = ArrayList<Double>()
    var best = Double.MAX_VALUE
    var previous = -4 // no segment before the first
    eachPlaceNear(p[0], p[1]) { i, place ->
      if (i != previous + 2) {
        out.add(place.alongM)
        best = place.distanceM
      } else if (place.distanceM < best) {
        out[out.size - 1] = place.alongM
        best = place.distanceM
      }
      previous = i
    }
    return out
  }

  /** Every segment of the route within [WatchedZone.END_CORRIDOR_METERS] of a position: its nearest place, metres along the route. */
  fun placesNear(lat: Double, lon: Double): List<WatchedZone.Projection> {
    val out = ArrayList<WatchedZone.Projection>()
    eachPlaceNear(lat, lon) { _, place -> out.add(place) }
    return out
  }

  /** The route's direction of travel, degrees, on each of its segments within [radiusM] of a position. */
  fun bearingsNear(lat: Double, lon: Double, radiusM: Double): List<Double> =
    index.segmentsNear(lat, lon, lat, lon, radiusM).toList().mapNotNull { i ->
      WatchedZone.project(route[i], route[i + 1], route[i + 2], route[i + 3], lat, lon).takeIf { it.distanceM <= radiusM }?.bearingDeg
    }

  /**
   * Whether the route drives an average-speed section the way its line runs; null when [camera] is
   * no section or the route does not come by both its ends, clearly apart.
   */
  fun drivesSection(camera: Hazard): Boolean? {
    val line = camera.line?.takeIf { camera.type == HazardType.FIXED_CAMERA && it.size >= 2 && LineBounds.isUsable(it) } ?: return null
    val a = line.first()
    val b = line.last()
    if (WatchedZone.meters(a[0], a[1], b[0], b[1]) <= 2 * WatchedZone.END_CORRIDOR_METERS) return null
    val entries = passings(a)
    val exits = passings(b)
    if (entries.isEmpty() || exits.isEmpty()) return null
    return exits.max() > entries.min()
  }

  /** Whether the route's own filter leaves [mark] to warn. */
  fun warnsOf(mark: Hazard, answers: Map<String, UserDirection>): Boolean =
    HazardRouteFilter.filter(listOf(mark), route, overrides = answers).isNotEmpty()

  /** Whether [mark] stands on the [pass]th pass over [zone], for a driver going the way the route goes there. */
  fun isOnPass(zone: Hazard, pass: Int, mark: Hazard): Boolean {
    val parts = passesOver(zone).getOrNull(pass) ?: return false
    val heading = mark.heading?.toDouble() ?: return false
    val from = parts.first().startM - MARK_SLACK_M
    val to = parts.last().endM + MARK_SLACK_M
    return placesNear(mark.lat, mark.lon).any {
      it.distanceM <= HazardRouteFilter.CAMERA_CORRIDOR_METERS && it.alongM in from..to &&
        HazardRouteFilter.headingDeltaDeg(heading, it.bearingDeg) <= 90.0
    }
  }

  private inline fun eachPlaceNear(lat: Double, lon: Double, action: (Int, WatchedZone.Projection) -> Unit) {
    val r = WatchedZone.END_CORRIDOR_METERS
    for (i in index.segmentsNear(lat, lon, lat, lon, r)) {
      val p = WatchedZone.project(route[i], route[i + 1], route[i + 2], route[i + 3], lat, lon)
      if (p.distanceM <= r) action(i, WatchedZone.Projection(p.distanceM, cumulative[i / 2] + p.alongM, p.bearingDeg))
    }
  }

  /**
   * How far a zone known by its two ends only may bend from the straight line: its ellipse is half
   * the length times sqrt(slack² - 1) wide. A narrower box would cut a road that bends in pieces.
   */
  private fun bendM(zoneM: Double) = maxOf(CHORD_CORRIDOR_M, 0.29 * zoneM)

  /** The pieces of the route where [near] holds, in route order, cut at [cuts] (metres along the route); [aroundM]: how far outside the zone's box to look. */
  private fun piecesBy(zone: Hazard, cuts: List<Double>, aroundM: Double, near: (Double, Double) -> Boolean): List<Pair<Double, Double>> {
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
    for (i in index.segmentsNear(box[0], box[2], box[1], box[3], aroundM)) {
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

    /** Whether a road from [a] to [b], [zoneM] apart, may come by a position: a zone known by its two ends only. */
    fun inEllipse(lat: Double, lon: Double, a: List<Double>, b: List<Double>, zoneM: Double) =
      WatchedZone.meters(lat, lon, a[0], a[1]) + WatchedZone.meters(lat, lon, b[0], b[1]) <= ELLIPSE_SLACK * zoneM

    private const val LINE_CORRIDOR_M = 60.0
    private const val CHORD_CORRIDOR_M = 500.0
    private const val MAX_DETOUR = 3.0
    /** Between a road's two carriageways at most. */
    private const val SAME_ROAD_M = 200.0
    private const val MAX_KNOWN = 2_000
    /** Way lost along the zone that is a turn back, not a bend. */
    private const val TURN_M = 1_000.0
    /** This near to its start, metres along the route, the next pass is before the driver (the farthest a zone warns). */
    private const val APPROACH_M = 1_200.0
    /** The least road worth a word; by number, metres that carry the number. */
    private const val MIN_STRETCH_M = 300.0
    /** Share of a stretch that must be progress along the zone; by number the road may wind more. */
    private const val MIN_ADVANCE = 0.6
    private const val MIN_ADVANCE_NUMBERED = 0.3
    private const val SAMPLE_M = 100.0
    /** GPS error along the road at the ends of a pass. */
    private const val MARK_SLACK_M = 60.0
    /** Progress along the zone too small to count. */
    private const val STANDSTILL_M = 20.0
    /** Longest piece without the zone's road number that is only a junction on it. */
    private const val JUNCTION_M = 500.0
  }
}

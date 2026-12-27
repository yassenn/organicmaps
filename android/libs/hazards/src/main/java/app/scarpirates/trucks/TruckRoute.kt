package app.scarpirates.trucks

import app.scarpirates.hazards.RouteRoads
import app.scarpirates.hazards.WatchedZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** A limit where the route meets it; [startM]..[endM] are metres along the route. */
data class TruckSpot(val limit: TruckLimit, val startM: Double, val endM: Double, val lat: Double, val lon: Double)

/** What is known about a route for one truck. */
data class TruckReport(
  /** Limits this truck exceeds and bans, in route order. */
  val limits: List<TruckSpot>,
  /** Bridges over the route whose height nobody recorded. */
  val bridgesWithoutHeight: List<TruckSpot>,
  /** Some of the route lies where there is no truck data at all. */
  val isPartlyUnknown: Boolean,
)

/**
 * Finds the truck limits on a route. The stretches and the route both come from OpenStreetMap's
 * points, so the route runs on a stretch only where the two lines coincide within a rounding error
 * and point the same way: a road above, below or beside it does not.
 */
internal class TruckRoute(private val route: DoubleArray, private val roads: RouteRoads?) {
  private val segments = route.size / 2 - 1

  /** Metres from the start to each point; the same measure as RoutePath's. */
  private val along = DoubleArray(route.size / 2).also { m ->
    for (i in 1 until m.size) m[i] = m[i - 1] + WatchedZone.meters(route[2 * i - 2], route[2 * i - 1], route[2 * i], route[2 * i + 1])
  }

  /** Cell and segment in one number, sorted: which segments pass through a cell of about 200 m. */
  private val grid: LongArray
  private val seen = IntArray(segments)
  private var stamp = 0

  /** Names of the areas the route passes, with the metres of road in each. */
  private val areas = LinkedHashMap<String, Double>()

  init {
    var cells = LongArray(maxOf(64, 2 * segments))
    var n = 0
    for (s in 0 until segments) {
      val length = along[s + 1] - along[s]
      val steps = maxOf(1, ceil(length / SAMPLE_M).toInt())
      var last = -1L
      for (k in 0..steps) {
        val lat = route[2 * s] + (route[2 * s + 2] - route[2 * s]) * k / steps
        val lon = route[2 * s + 1] + (route[2 * s + 3] - route[2 * s + 1]) * k / steps
        // Across the sea there is no road to know anything about.
        areas.merge(TruckArea.name(lat, lon), if (k > 0 && length < FERRY_M) length / steps else 0.0, Double::plus)
        val cell = cell(row(lat), col(lon))
        if (cell == last) continue
        last = cell
        if (n == cells.size) cells = cells.copyOf(2 * n)
        cells[n++] = cell or s.toLong()
      }
    }
    grid = cells.copyOf(n).also { it.sort() }
  }

  /** [area] gives a file's bytes, or null when there is none. Null when [isWanted] says to stop. */
  fun check(truck: TruckProfile, area: (String) -> ByteArray?, isWanted: () -> Boolean = { true }): TruckReport? {
    val found = ArrayList<TruckSpot>()
    var unknownM = 0.0
    val done = HashSet<List<Int>>()
    for ((name, metres) in areas) {
      if (!isWanted()) return null
      val data = area(name)
      val stretches = try {
        data?.let { TruckArea.read(it, ::isNear) }
      } catch (_: IllegalArgumentException) {
        null
      }
      if (stretches == null) {
        unknownM += metres
        continue
      }
      for (stretch in stretches) {
        // A stretch over an area's border is in both files.
        if (!done.add(stretch.points.asList() + stretch.limits.hashCode() + stretch.spot)) continue
        match(stretch, found)
      }
    }
    // A bridge's height counts even when this truck fits under it.
    val heights = found.filter { it.limit.kind == LimitKind.HEIGHT && !it.limit.atCertainTimes }
    val bridges = found.filter { it.limit.isBridgeWithoutHeight }
      .filter { b -> heights.none { it.startM - SAME_BRIDGE_M <= b.startM && b.startM <= it.endM + SAME_BRIDGE_M } }
      .sortedBy { it.startM }
    val apart = ArrayList<TruckSpot>()
    for (b in bridges) if (apart.isEmpty() || b.startM - apart.last().startM > SAME_BRIDGE_M) apart.add(b)
    return TruckReport(merge(found.filter { truck.isStoppedBy(it.limit) }), apart, unknownM > UNKNOWN_M)
  }

  private fun row(lat: Double) = floor(lat / CELL_DEG).toInt() + ROWS / 2
  private fun col(lon: Double) = floor(lon / CELL_DEG).toInt() + COLS / 2
  private fun cell(row: Int, col: Int) = (row.toLong() * COLS + col) shl SEGMENT_BITS

  /** Calls [use] with the route's segments in the cells around a position, until it says true. */
  private inline fun around(lat: Double, lon: Double, use: (Int) -> Boolean): Boolean {
    val r = row(lat)
    val c = col(lon)
    for (y in r - 1..r + 1) {
      // The three cells of a row follow each other.
      var i = grid.binarySearch(cell(y, c - 1)).let { if (it < 0) -it - 1 else it }
      val end = cell(y, c + 2)
      while (i < grid.size && grid[i] < end) {
        if (use((grid[i] and SEGMENT_MASK).toInt())) return true
        i++
      }
    }
    return false
  }

  /** Calls [use] along a stretch often enough to miss no cell. */
  private inline fun walk(points: IntArray, size: Int, use: (Double, Double) -> Boolean): Boolean {
    for (i in 0 until size - 2 step 2) {
      val lat = points[i] / UNITS
      val lon = points[i + 1] / UNITS
      val dLat = points[i + 2] / UNITS - lat
      val dLon = points[i + 3] / UNITS - lon
      val steps = maxOf(1, ceil(maxOf(abs(dLat), abs(dLon)) / (CELL_DEG / 2)).toInt())
      for (k in 0..steps) if (use(lat + dLat * k / steps, lon + dLon * k / steps)) return true
    }
    return false
  }

  private fun isNear(points: IntArray, size: Int): Boolean = walk(points, size) { lat, lon -> around(lat, lon) { true } }

  /** The route's segments near [stretch], in route order. */
  private fun candidates(stretch: TruckStretch): IntArray {
    stamp++
    var out = IntArray(32)
    var n = 0
    walk(stretch.points, stretch.points.size) { lat, lon ->
      around(lat, lon) { s ->
        if (seen[s] != stamp) {
          seen[s] = stamp
          if (n == out.size) out = out.copyOf(2 * n)
          out[n++] = s
        }
        false
      }
    }
    return out.copyOf(n).also { it.sort() }
  }

  /** A stretch in metres around its first point. */
  private class Line(stretch: TruckStretch) {
    val lat0 = stretch.points[0] / UNITS
    val lon0 = stretch.points[1] / UNITS
    private val perLon = M_PER_DEG * cos(Math.toRadians(lat0))
    private val n = stretch.points.size / 2
    private val xs = DoubleArray(n) { x(stretch.points[2 * it + 1] / UNITS) }
    private val ys = DoubleArray(n) { y(stretch.points[2 * it] / UNITS) }
    private val at = DoubleArray(n).also { for (i in 1 until n) it[i] = it[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) }
    val length: Double get() = at.last()

    // Set by [project].
    var off = 0.0
    var alongM = 0.0
    var dirX = 0.0
    var dirY = 0.0
    var tolerance = 0.0

    fun x(lon: Double) = (lon - lon0) * perLon
    fun y(lat: Double) = (lat - lat0) * M_PER_DEG

    fun project(px: Double, py: Double) {
      off = Double.MAX_VALUE
      for (i in 0 until n - 1) {
        val dx = xs[i + 1] - xs[i]
        val dy = ys[i + 1] - ys[i]
        val len = at[i + 1] - at[i]
        if (len <= 0.0) continue
        val t = (((px - xs[i]) * dx + (py - ys[i]) * dy) / (len * len)).coerceIn(0.0, 1.0)
        val d = hypot(xs[i] + t * dx - px, ys[i] + t * dy - py)
        if (d >= off) continue
        off = d
        alongM = at[i] + t * len
        dirX = dx / len
        dirY = dy / len
        // Points are rounded to about a metre, which turns a short piece.
        tolerance = if (len < SHORT_M) SHORT_COS else ALIGNED_COS
      }
    }

    fun pointAt(m: Double): Pair<Double, Double> {
      for (i in 0 until n - 1) if (m <= at[i + 1] || i == n - 2) {
        val len = at[i + 1] - at[i]
        val t = if (len <= 0.0) 0.0 else ((m - at[i]) / len).coerceIn(0.0, 1.0)
        return xs[i] + t * (xs[i + 1] - xs[i]) to ys[i] + t * (ys[i + 1] - ys[i])
      }
      return 0.0 to 0.0
    }
  }

  private fun match(stretch: TruckStretch, found: MutableList<TruckSpot>) {
    val near = candidates(stretch)
    if (near.isEmpty()) return
    val line = Line(stretch)
    if (line.length <= 0.0) return
    if (stretch.spot >= 0) matchSpot(stretch, line, near, found) else matchAll(stretch, line, near, found)
  }

  /** 1 driven along the line, 2 against it, 0 another road. */
  private fun sense(line: Line, dx: Double, dy: Double, size: Double): Int {
    val c = (dx * line.dirX + dy * line.dirY) / size
    return if (c >= line.tolerance) 1 else if (c <= -line.tolerance) 2 else 0
  }

  private fun matchSpot(stretch: TruckStretch, line: Line, near: IntArray, found: MutableList<TruckSpot>) {
    val (px, py) = line.pointAt(stretch.spot / 255.0 * line.length)
    line.project(px, py)
    var lastM = Double.NEGATIVE_INFINITY
    for (s in near) {
      val ax = line.x(route[2 * s + 1])
      val ay = line.y(route[2 * s])
      val dx = line.x(route[2 * s + 3]) - ax
      val dy = line.y(route[2 * s + 2]) - ay
      val size = hypot(dx, dy)
      if (size <= 0.0) continue
      val t = (((px - ax) * dx + (py - ay) * dy) / (size * size)).coerceIn(0.0, 1.0)
      if (hypot(ax + t * dx - px, ay + t * dy - py) > SPOT_M) continue
      val sense = sense(line, dx, dy, size)
      if (sense == 0 || isOtherRoad(stretch, s)) continue
      val m = along[s] + t * (along[s + 1] - along[s])
      if (m - lastM > SAME_BRIDGE_M) add(stretch, sense, m, m, found)
      lastM = m
    }
  }

  private fun matchAll(stretch: TruckStretch, line: Line, near: IntArray, found: MutableList<TruckSpot>) {
    var sense = 0
    var startM = 0.0
    var endM = 0.0
    var lowM = 0.0
    var highM = 0.0
    var offs = 0.0
    var samples = 0
    var otherM = 0.0

    fun close() {
      if (sense == 0) return
      val driven = highM - lowM
      // Where two roads part they lie together for some metres, farther and farther off each other.
      val isOnIt = driven >= SURE_M || driven >= COVERED * line.length || (driven >= LEAST_M && offs / samples <= EXACT_M)
      if (isOnIt && otherM <= (endM - startM) / 2) add(stretch, sense, startM, endM, found)
      sense = 0
    }

    for (s in near) {
      val ax = line.x(route[2 * s + 1])
      val ay = line.y(route[2 * s])
      val dx = line.x(route[2 * s + 3]) - ax
      val dy = line.y(route[2 * s + 2]) - ay
      val size = hypot(dx, dy)
      if (size <= 0.0) continue
      val length = along[s + 1] - along[s]
      val steps = maxOf(1, ceil(size / STEP_M).toInt())
      val isOther = isOtherRoad(stretch, s)
      var before = Double.NaN
      for (k in 0..steps) {
        val t = k.toDouble() / steps
        line.project(ax + t * dx, ay + t * dy)
        val here = if (line.off <= ON_M) sense(line, dx, dy, size) else 0
        val m = along[s] + t * length
        if (here == 0) {
          before = Double.NaN
          continue
        }
        if (sense != 0 && (here != sense || m - endM > GAP_M)) close()
        if (sense == 0) {
          sense = here
          startM = m
          lowM = line.alongM
          highM = line.alongM
          offs = 0.0
          samples = 0
          otherM = 0.0
        }
        endM = m
        lowM = minOf(lowM, line.alongM)
        highM = maxOf(highM, line.alongM)
        offs += line.off
        samples++
        if (isOther && !before.isNaN()) otherM += m - before
        before = m
      }
    }
    close()
  }

  private fun add(stretch: TruckStretch, sense: Int, startM: Double, endM: Double, found: MutableList<TruckSpot>) {
    val (lat, lon) = pointAt(startM)
    for (l in stretch.limits) if (l.direction == 0 || l.direction == sense) found.add(TruckSpot(l.copy(direction = 0), startM, endM, lat, lon))
  }

  private fun pointAt(m: Double): Pair<Double, Double> {
    val i = along.binarySearch(m).let { if (it < 0) -it - 2 else it }.coerceIn(0, segments - 1)
    val length = along[i + 1] - along[i]
    val t = if (length <= 0.0) 0.0 else ((m - along[i]) / length).coerceIn(0.0, 1.0)
    return route[2 * i] + t * (route[2 * i + 2] - route[2 * i]) to route[2 * i + 1] + t * (route[2 * i + 3] - route[2 * i + 1])
  }

  // Few different numbers on a route, asked for at every segment.
  private val numbersKnown = HashMap<String, Set<String>>()

  /** Both have a number and share none: two roads one above the other. */
  private fun isOtherRoad(stretch: TruckStretch, segment: Int): Boolean {
    if (stretch.roadNumbers.isEmpty() || roads == null || roads.segments != segments) return false
    val run = roads.runOf(segment)
    if (run < 0) return false
    val own = numbersKnown.getOrPut(roads.text(run)) { numbers(roads.text(run)) }
    val its = numbersKnown.getOrPut(stretch.roadNumbers) { numbers(stretch.roadNumbers) }
    return own.isNotEmpty() && its.isNotEmpty() && own.none { it in its }
  }

  companion object {
    private const val UNITS = TruckArea.UNITS.toDouble()
    private const val M_PER_DEG = 111_320.0
    private const val CELL_DEG = 0.002
    private const val ROWS = 90_000
    private const val COLS = 180_002
    private const val SEGMENT_BITS = 28
    private const val SEGMENT_MASK = (1L shl SEGMENT_BITS) - 1
    private const val SAMPLE_M = 60.0
    /** A straight this long is a ferry. */
    private const val FERRY_M = 5_000.0
    private const val UNKNOWN_M = 1_000.0

    /** Both lines are OpenStreetMap's, the stretches simplified and rounded by a metre. */
    private const val ON_M = 2.0
    private const val SPOT_M = 3.0
    private const val STEP_M = 5.0
    private const val GAP_M = 12.0
    private const val SURE_M = 40.0
    private const val LEAST_M = 12.0
    private const val EXACT_M = 0.6
    private const val COVERED = 0.8
    private const val SHORT_M = 10.0
    private val ALIGNED_COS = cos(Math.toRadians(20.0))
    private val SHORT_COS = cos(Math.toRadians(45.0))
    private const val SAME_BRIDGE_M = 30.0
    /** The same limit again this soon is still the same one to the driver. */
    private const val SAME_LIMIT_M = 200.0
    private const val COVERS_M = 15.0

    /** The digits of each road number: "N-340", "N340" and "ES:N/340" are written by different hands. */
    internal fun numbers(text: String): Set<String> =
      text.split(';', ',').mapNotNullTo(HashSet()) { part -> part.substringAfterLast('/').filter(Char::isDigit).trimStart('0').ifEmpty { null } }

    /** One entry per limit the driver meets: the strictest where sources differ. */
    internal fun merge(spots: List<TruckSpot>): List<TruckSpot> {
      val joined = ArrayList<TruckSpot>()
      for (same in spots.groupBy { it.limit }.values) {
        var last: TruckSpot? = null
        for (s in same.sortedBy { it.startM }) {
          last = if (last != null && s.startM - last.endM <= SAME_LIMIT_M) last.copy(endM = maxOf(last.endM, s.endM))
            else { last?.let(joined::add); s }
        }
        last?.let(joined::add)
      }
      fun covers(a: TruckSpot, b: TruckSpot) = a !== b && a.startM <= b.startM + COVERS_M && a.endM >= b.endM - COVERS_M &&
        (a.limit.isAtLeastAsStrictAs(b.limit) ||
          (a.limit.kind == LimitKind.BAN && a.limit.copy(kind = LimitKind.UNSUITABLE, value = 0).isAtLeastAsStrictAs(b.limit)))
      return joined.filter { b -> joined.none { covers(it, b) } }.sortedBy { it.startM }
    }
  }
}

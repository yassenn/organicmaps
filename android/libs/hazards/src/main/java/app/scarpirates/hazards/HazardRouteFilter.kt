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
 *    points the same way the route travels there (within [DEFAULT_MAX_HEADING_OFFSET_DEG]). A route
 *    that comes by more than once, out and back on one road, keeps it when any of its ways fits.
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

  /** Two directions farther apart than this are two ways of the route, not one way round a bend. */
  private const val OTHER_WAY_DEG = 120.0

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
   * [roads]: the route's road numbers, where known; they tell a zone's road from one beside it.
   */
  @JvmOverloads
  fun filter(
    hazards: List<Hazard>,
    routeLatLon: DoubleArray,
    corridorMeters: Double = DEFAULT_CORRIDOR_METERS,
    maxHeadingOffsetDeg: Double = DEFAULT_MAX_HEADING_OFFSET_DEG,
    overrides: Map<String, UserDirection> = emptyMap(),
    roads: RouteRoads? = null,
  ): List<Hazard> {
    // Fewer than two points is not a usable polyline -> no route -> show everything.
    if (routeLatLon.size < 4) return hazards
    val corridor = if (corridorMeters > 0) corridorMeters else DEFAULT_CORRIDOR_METERS
    // Every point to measure: one per hazard, two per watched zone (its entry and its exit; the
    // stored midpoint of a long zone can sit far off a bendy road and is never used).
    val first = IntArray(hazards.size)
    var n = 0
    for (k in hazards.indices) {
      first[k] = n
      n += if (WatchedZone.isZone(hazards[k])) 2 else 1
    }
    val latLon = DoubleArray(2 * n)
    for (k in hazards.indices) {
      val h = hazards[k]
      val p = 2 * first[k]
      val ends = WatchedZone.ends(h)
      if (ends != null) {
        latLon[p] = ends.first[0]; latLon[p + 1] = ends.first[1]
        latLon[p + 2] = ends.second[0]; latLon[p + 3] = ends.second[1]
      } else {
        latLon[p] = h.lat; latLon[p + 1] = h.lon
      }
    }
    // Long routes x many hazards: measure all points in one native call (same answers).
    val native = nearestSegmentsBatch(latLon, routeLatLon)
    // No native library (JVM tests, or it failed to load): index the route's segments once so a
    // long route does not measure every point against every segment. Same answers inside the
    // corridor; a point farther out is dropped either way.
    val segIndex =
      if (native == null && n * (routeLatLon.size / 2) > INDEX_MIN_WORK) RoutePath.of(routeLatLon, roads).index else null
    val radius = maxOf(corridor, WatchedZone.END_CORRIDOR_METERS)
    val dist = DoubleArray(n)
    val bearing = DoubleArray(n)
    for (i in 0 until n) {
      if (native != null) {
        dist[i] = native[3 * i]
        bearing[i] = native[3 * i + 1]
      } else if (segIndex != null) {
        val seg = segIndex.nearestWithin(latLon[2 * i], latLon[2 * i + 1], radius)
        dist[i] = seg?.distanceM ?: Double.POSITIVE_INFINITY // beyond the radius: dropped either way
        bearing[i] = seg?.bearingDeg ?: 0.0
      } else {
        val seg = nearestSegment(latLon[2 * i], latLon[2 * i + 1], routeLatLon)
        dist[i] = seg?.distanceM ?: Double.NaN
        bearing[i] = seg?.bearingDeg ?: 0.0
      }
    }
    val path by lazy(LazyThreadSafetyMode.NONE) { RoutePath.of(routeLatLon, roads) }
    val kept = ArrayList<Hazard>(hazards.size)
    for (k in hazards.indices) {
      val h = hazards[k]
      val i = first[k]
      if (WatchedZone.isZone(h)) {
        // RoutePath.passesOver alone decides whether the route is on a zone, and a one-way zone
        // only when the route drives it the way its line runs.
        val a = dist[i]
        val b = dist[i + 1]
        if (a.isNaN() || b.isNaN() || path.passesOver(h).isNotEmpty()) kept.add(h)
        continue
      }
      // The route's own way along a section beats a compass bearing: a mountain road turns back on itself.
      val drives = if (dist[i] <= corridorOf(h, corridor) && overrides[h.id].let { it == null || it == UserDirection.UNSURE }) path.drivesSection(h) else null
      if (drives != null) {
        if (drives) kept.add(h)
        continue
      }
      // NaN: the hazard could not be measured against the route -> never hide it.
      if (dist[i].isNaN() || keep(h, dist[i], bearing[i], corridor, maxHeadingOffsetDeg, overrides)) {
        kept.add(h)
        continue
      }
      // Near the route and turned down for its direction: the route may come by again the other way.
      // A mere bend near the hazard is not another way.
      val width = corridorOf(h, corridor)
      if (dist[i] > width) continue
      val otherWay = path.bearingsNear(h.lat, h.lon, width).any {
        headingDeltaDeg(it, bearing[i]) > OTHER_WAY_DEG && keep(h, dist[i], it, corridor, maxHeadingOffsetDeg, overrides)
      }
      if (otherWay) kept.add(h)
    }
    return kept
  }

  private fun corridorOf(h: Hazard, corridor: Double) = if (isCamera(h.type)) minOf(corridor, CAMERA_CORRIDOR_METERS) else corridor

  private fun keep(
    h: Hazard,
    distanceM: Double,
    bearingDeg: Double,
    corridor: Double,
    maxHeadingOffsetDeg: Double,
    overrides: Map<String, UserDirection>,
  ): Boolean {
    if (distanceM > corridorOf(h, corridor)) return false
    return when (overrides[h.id]) {
      // Driver's answers always keep the camera: "other side" is drawn green, not hidden.
      UserDirection.OPPOSITE, UserDirection.OURS -> true
      // UNSURE (or no answer): a known heading decides; no heading -> kept (unknown side).
      else -> {
        val heading = h.watchedHeading
        heading == null || headingDeltaDeg(heading.toDouble(), bearingDeg) <= maxHeadingOffsetDeg
      }
    }
  }

  /**
   * [nearestSegment] for every hazard in one native call, as `[distanceM, bearingDeg, lateralM]`
   * per hazard (NaN distance = no segment), or null when the Kotlin loop should be used (no
   * native library, or too little work for the JNI call to pay off).
   */
  private fun nearestSegmentsBatch(latLon: DoubleArray, routeLatLon: DoubleArray): DoubleArray? {
    if (!HazardRouteNative.available) return null
    if ((latLon.size / 2).toLong() * (routeLatLon.size / 2) < HazardRouteNative.MIN_WORK) return null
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
    return nearestOf(lat, lon, routeLatLon, null, 0)
  }

  /**
   * The full scan behind [nearestSegment], over every segment ([candidates] null) or over the
   * first [count] segment start offsets of [candidates] (ascending, so ties resolve the same way).
   */
  private fun nearestOf(lat: Double, lon: Double, routeLatLon: DoubleArray, candidates: IntArray?, count: Int): Segment? {
    val metersPerDegLat = 111_132.0
    val metersPerDegLon = 111_320.0 * cos(Math.toRadians(lat))

    var bestDist = Double.MAX_VALUE
    var bestBearing = 0.0
    var bestLateral = 0.0
    var k = 0
    var i = if (candidates == null) 0 else if (count > 0) candidates[0] else routeLatLon.size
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
      if (candidates == null) {
        i += 2
      } else {
        k++
        i = if (k < count) candidates[k] else routeLatLon.size
      }
    }
    return if (bestDist == Double.MAX_VALUE) null else Segment(bestDist, bestBearing, bestLateral)
  }

  /** Below this many hazard x segment pairs the plain scan is cheaper than building an index. */
  private const val INDEX_MIN_WORK = 20_000

  /**
   * Uniform lat/lon grid over the route's segments. [nearestWithin] returns exactly what
   * [nearestSegment] returns whenever that segment lies within the given radius, and null
   * otherwise: every segment within the radius has its bounding box inside the query box, and
   * candidates are scanned in route order with the same arithmetic.
   */
  internal class RouteIndex(private val route: DoubleArray) {
    private val minLat: Double
    private val minLon: Double
    private val cols: Int
    private val rows: Int
    private val cellStart: IntArray // CSR: cell -> range in cellItems
    private val cellItems: IntArray // segment start offsets into [route]
    private val seen: IntArray // per segment: last query stamp
    private var stamp = 0
    private var buf = IntArray(64)

    init {
      var aLat = Double.MAX_VALUE
      var aLon = Double.MAX_VALUE
      var bLat = -Double.MAX_VALUE
      var bLon = -Double.MAX_VALUE
      var i = 0
      while (i + 1 < route.size) {
        aLat = min(aLat, route[i])
        bLat = maxOf(bLat, route[i])
        aLon = min(aLon, route[i + 1])
        bLon = maxOf(bLon, route[i + 1])
        i += 2
      }
      minLat = aLat
      minLon = aLon
      cols = (((bLon - aLon) / CELL_DEG).toInt() + 1).coerceIn(1, MAX_SIDE)
      rows = (((bLat - aLat) / CELL_DEG).toInt() + 1).coerceIn(1, MAX_SIDE)
      val segments = route.size / 2 - 1
      seen = IntArray(maxOf(segments, 0))
      val counts = IntArray(cols * rows + 1)
      forEachCell { cell, _ -> counts[cell + 1]++ }
      for (c in 1 until counts.size) counts[c] += counts[c - 1]
      cellStart = counts.copyOf()
      cellItems = IntArray(counts[counts.size - 1])
      val fill = counts.copyOf()
      forEachCell { cell, seg -> cellItems[fill[cell]++] = seg }
    }

    private fun col(lon: Double) = ((lon - minLon) / CELL_DEG).toInt().coerceIn(0, cols - 1)

    private fun row(lat: Double) = ((lat - minLat) / CELL_DEG).toInt().coerceIn(0, rows - 1)

    private inline fun forEachCell(action: (Int, Int) -> Unit) {
      var i = 0
      while (i + 3 < route.size) {
        val r0 = row(min(route[i], route[i + 2]))
        val r1 = row(maxOf(route[i], route[i + 2]))
        val c0 = col(min(route[i + 1], route[i + 3]))
        val c1 = col(maxOf(route[i + 1], route[i + 3]))
        for (r in r0..r1) for (c in c0..c1) action(r * cols + c, i)
        i += 2
      }
    }

    fun nearestWithin(lat: Double, lon: Double, radiusM: Double): Segment? {
      val n = collect(lat, lon, lat, lon, radiusM)
      if (n == 0) return null
      val best = nearestOf(lat, lon, route, buf, n) ?: return null
      return if (best.distanceM <= radiusM) best else null
    }

    /** Start offsets of the segments within [marginM] of a box (possibly a few more), in route order. */
    fun segmentsNear(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, marginM: Double): IntArray =
      collect(minLat, minLon, maxLat, maxLon, marginM).let { buf.copyOf(it) }

    /** Fills [buf] with the segments of every cell the box touches, in route order; returns their number. */
    private fun collect(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, marginM: Double): Int {
      // 1% slack over the radius in the hazard's own local metric (see nearestOf).
      val dLat = marginM * 1.01 / 111_132.0
      val dLon = marginM * 1.01 / (111_320.0 * cos(Math.toRadians(maxOf(abs(minLat), abs(maxLat)))))
      val r0 = row(minLat - dLat)
      val r1 = row(maxLat + dLat)
      val c0 = col(minLon - dLon)
      val c1 = col(maxLon + dLon)
      if (++stamp == Int.MAX_VALUE) {
        seen.fill(0)
        stamp = 1
      }
      var n = 0
      for (r in r0..r1) {
        for (c in c0..c1) {
          val cell = r * cols + c
          for (j in cellStart[cell] until cellStart[cell + 1]) {
            val seg = cellItems[j]
            val s = seg / 2
            if (seen[s] == stamp) continue
            seen[s] = stamp
            if (n == buf.size) buf = buf.copyOf(n * 2)
            buf[n++] = seg
          }
        }
      }
      java.util.Arrays.sort(buf, 0, n)
      return n
    }

    private companion object {
      const val CELL_DEG = 0.01 // ~1.1 km
      const val MAX_SIDE = 512
    }
  }

  /** True when the driver marked this camera as watching the other side (draw it green). */
  @JvmStatic
  fun isOtherSide(h: Hazard, overrides: Map<String, UserDirection>): Boolean =
    isCamera(h.type) && !WatchedZone.isZone(h) && overrides[h.id] == UserDirection.OPPOSITE

  /**
   * True when the app cannot tell which side this camera enforces and should ask the driver on
   * approach: a camera with no heading whose answer is missing, "not sure", or "other side"
   * (asked again so a wrong "other side" can be taken back). "My side" is never asked again. A
   * watched zone has no side: it is checked both ways.
   */
  @JvmStatic
  fun needsDirectionAnswer(h: Hazard, overrides: Map<String, UserDirection>): Boolean =
    isCamera(h.type) && !WatchedZone.isZone(h) && h.watchedHeading == null && overrides[h.id] != UserDirection.OURS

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
  internal fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dl = Math.toRadians(lon2 - lon1)
    val y = sin(dl) * cos(p2)
    val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
  }
}

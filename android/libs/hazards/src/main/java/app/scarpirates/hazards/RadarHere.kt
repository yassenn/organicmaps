package app.scarpirates.hazards

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * The one-tap "Radar here" button. It saves the place the driver taps at as a mark of his own. It is
 * [offered][isOffered] while he is on a stretch where a radar is known to be but not where
 * ([WatchedZone]); the driving screens keep it there on any other road too.
 *
 * A mark is a row of the on-device store and nothing else. It is never written to the report queue
 * ([HazardStore.queueReport]), so no sync, now or switched on later, can send it anywhere.
 */
object RadarHere {
  /** Ids of the driver's marks. They start like his reports', which no pack or feed ever replaces. */
  const val MARK_PREFIX = HazardReporter.LOCAL_ID_PREFIX + "here-"

  /** How long a saved mark offers to be undone. */
  const val UNDO_MS = 8_000L

  /** With no fix for this long the app no longer knows that the driver is in the zone. */
  const val LOST_MS = 120_000L

  private const val FRESH_FIX_MS = 5_000L
  private const val MAX_ACCURACY_M = 50f
  private const val WAY_KEPT_MS = 600_000L
  private const val WAY_KEPT_M = 100.0
  private const val SAME_PLACE_M = 200.0
  private const val SAME_WAY_DEG = 45.0
  private const val KNOWN_CAMERA_M = 100.0
  private const val SIGHTING_HOURS = 2

  enum class Result { SAVED, ALREADY_MARKED, NO_POSITION, NO_DIRECTION, NOT_IN_ZONE, FAILED }

  /** A mark just tapped, which can be undone until [untilMs], also while it is still being [isStored]. */
  class Saved(@JvmField val mark: Hazard, @JvmField val untilMs: Long) {
    @Volatile var isStored = false
      internal set
  }

  /** What became of a tap. Told once, on the main thread. */
  fun interface TapDone {
    fun onTapDone(result: Result)
  }

  /** Whether the mark is gone. Told once, on the main thread. */
  fun interface RemoveDone {
    fun onRemoved(removed: Boolean)
  }

  /** Told on the main thread, on every fix, whether the button is to be offered. */
  fun interface Listener {
    fun onRadarHere(offered: Boolean)
  }

  private class Place(val fix: HazardFix, val accuracyM: Float?, val atMs: Long)
  private class Way(val lat: Double, val lon: Double, val headingDeg: Double, val atMs: Long)

  internal val listeners = CopyOnWriteArraySet<Listener>()

  @Volatile private var place: Place? = null
  @Volatile private var way: Way? = null
  @Volatile private var zone: Hazard? = null
  @Volatile private var checkedAtMs = 0L
  @Volatile private var saved: Saved? = null

  /** The zones he is in, by id: once in, a zone known by its two ends only may bend away from its line. */
  private var inside: Set<String> = emptySet()

  /** A zone known by its two ends only that he entered at end [from] (0: the line's first point). */
  private class Entered(val zone: Hazard, val from: Int)

  /** By id, in free driving: these hold him until the other end, however far the road swings. */
  private val entered = HashMap<String, Entered>()

  /** A Moroccan zone whose radar he has just marked, going [headingDeg]. */
  private class Marked(val zoneId: String, val headingDeg: Double)

  /** By the mark's id: the button has done its work there until he leaves the zone. */
  private val marked = ConcurrentHashMap<String, Marked>()

  /** Writes and deletes the marks, in the order of his taps: an Undo never overtakes its save. */
  private val writes = Executors.newSingleThreadExecutor { r -> Thread(r, "ScarRadarHere") }
  private val mainHandler = Handler(Looper.getMainLooper())

  @JvmStatic
  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  @JvmStatic
  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  @JvmStatic
  fun isMark(id: String?): Boolean = id != null && id.startsWith(MARK_PREFIX)

  /** Whether the button is to be on screen at [nowMs]. */
  @JvmStatic
  fun isOffered(nowMs: Long): Boolean = zone != null && nowMs - checkedAtMs <= LOST_MS

  /** The mark that can still be undone at [nowMs], if any. */
  @JvmStatic
  fun undoable(nowMs: Long): Saved? = saved?.takeIf { nowMs < it.untilMs }

  /** A location fix, taken at [atMs]. */
  internal fun onFix(fix: HazardFix, accuracyM: Float?, atMs: Long) {
    place = Place(fix, accuracyM, atMs)
    fix.headingDeg?.let { way = Way(fix.lat, fix.lon, it, atMs) }
  }

  /** The way he is going, or went just before he stopped here; null when that is not known. */
  internal fun wayAt(fix: HazardFix, nowMs: Long): Double? {
    fix.headingDeg?.let { return it }
    val last = way ?: return null
    val near = WatchedZone.meters(last.lat, last.lon, fix.lat, fix.lon) <= WAY_KEPT_M
    return if (near && nowMs - last.atMs <= WAY_KEPT_MS) last.headingDeg else null
  }

  /**
   * Works out the zone the button is for. [zones]: those around (cut to the route when there is
   * one); [around]: every row around; [isPlaceKnown]: the exact place of this zone's radar is
   * already known for the way he is going. Runs off the main thread.
   *
   * With a route a zone comes cut to it, bends and all. Without one ([hasRoute]) a zone known by its
   * two ends only holds a driver who came in at an end until he is out at one or has clearly left:
   * its road may swing further than the search around him reaches.
   */
  internal fun update(
    zones: List<Hazard>,
    around: List<Hazard>,
    fix: HazardFix,
    atMs: Long,
    hasRoute: Boolean = false,
    isPlaceKnown: (Hazard, Double) -> Boolean,
  ) {
    val travel = wayAt(fix, atMs)
    if (hasRoute || atMs - checkedAtMs > LOST_MS) entered.clear()
    val known = zones.mapTo(HashSet()) { it.id }
    val on = (zones + entered.values.map { it.zone }.filter { it.id !in known })
      .filter { !WatchedZone.onOtherRoad(it, fix.road) && if (hasRoute) isOn(it, fix, travel) else isWithin(it, fix, travel) }
    val now = if (travel == null) on else on.sortedBy { !runsWith(it, fix, travel) }
    inside = on.mapTo(HashSet()) { it.id }
    entered.keys.retainAll(inside)
    marked.values.removeAll { it.zoneId !in inside }
    zone = when {
      travel == null || onAverageSpeedSection(around, fix, travel) -> null
      // Kept among those he is in: a number that changes along the road must not end the zone.
      else -> now.firstOrNull { (hasRoute || it.id !in fix.elsewhere) && !isMarked(it, travel) && !isPlaceKnown(it, travel) }
    }
    checkedAtMs = atMs
  }

  private fun isMarked(zone: Hazard, travel: Double): Boolean =
    marked.values.any { it.zoneId == zone.id && HazardRouteFilter.headingDeltaDeg(it.headingDeg, travel) <= 90.0 }

  /** [isOn], and between the two ends of a zone he came into at one of them. */
  private fun isWithin(zone: Hazard, fix: HazardFix, travel: Double?): Boolean {
    val on = isOn(zone, fix, travel)
    val line = zone.line
    if (line == null || line.size != 2) return on
    val toEnds = line.map { WatchedZone.meters(fix.lat, fix.lon, it[0], it[1]) }
    val atEnd = toEnds.min() <= WatchedZone.END_CORRIDOR_METERS
    val came = entered[zone.id]
    if (came == null) {
      if (on && atEnd && travel != null) {
        val from = if (toEnds[0] <= toEnds[1]) 0 else 1
        if (HazardRouteFilter.headingDeltaDeg(travel, bearing(line[from], line[1 - from])) <= 90.0) entered[zone.id] = Entered(zone, from)
      }
      return on
    }
    // Near either end the zone's own rule tells in from out.
    if (on || atEnd) return on
    val out = line[1 - came.from]
    val beyond = WatchedZone.project(line, fix.lat, fix.lon).let { if (came.from == 0) it.alongM >= WatchedZone.lengthM(zone) - 1 else it.alongM <= 1 }
    val awayFromOut = travel != null && HazardRouteFilter.headingDeltaDeg(travel, bearing(listOf(fix.lat, fix.lon), out)) > 90.0
    return !(beyond && awayFromOut) && RoutePath.inEllipse(fix.lat, fix.lon, line[0], line[1], WatchedZone.lengthM(zone))
  }

  private fun bearing(from: List<Double>, to: List<Double>): Double =
    WatchedZone.project(from[0], from[1], to[0], to[1], from[0], from[1]).bearingDeg

  private fun isOn(zone: Hazard, fix: HazardFix, travel: Double?): Boolean {
    if (zone.id in inside) return WatchedZone.holds(zone, fix.lat, fix.lon, bend = 0.6)
    return travel != null && WatchedZone.holds(zone, fix.lat, fix.lon) && runsWith(zone, fix, travel)
  }

  /** Driving along the zone, and not against it when it holds for one way only. */
  private fun runsWith(zone: Hazard, fix: HazardFix, travel: Double): Boolean {
    val line = zone.line ?: return false
    val off = HazardRouteFilter.headingDeltaDeg(travel, WatchedZone.project(line, fix.lat, fix.lon).bearingDeg)
    return off <= ALONG_DEG || (!WatchedZone.isOneWay(zone) && off >= 180 - ALONG_DEG)
  }

  private const val ALONG_DEG = 50.0

  /** On an average-speed section both cameras are known: there is nothing to declare. */
  private fun onAverageSpeedSection(around: List<Hazard>, fix: HazardFix, travel: Double): Boolean = around.any { h ->
    val line = h.line
    if (h.type != HazardType.FIXED_CAMERA || line == null || line.size < 2 || !LineBounds.isUsable(line)) return@any false
    WatchedZone.isOnLine(line, fix.lat, fix.lon, bend = 0.2) &&
      HazardRouteFilter.headingDeltaDeg(travel, WatchedZone.project(line, fix.lat, fix.lon).bearingDeg) <= 90.0
  }

  /**
   * Saves a radar where the driver is now. A Moroccan zone's radar is a fixed one: it stays until he
   * removes it. The other zones are watched by mobile radars: a sighting that expires. On a road in no
   * zone, where only a button that is there [anywhere] saves, it is taken for a fixed one: losing a
   * real one is worse than keeping one that is gone.
   *
   * Called on the main thread, which never waits for the database: [undoable] answers at once, and
   * [done] is told whether the mark is really stored.
   */
  @JvmStatic
  fun tap(context: Context, nowMs: Long, anywhere: Boolean, done: TapDone) {
    // While the last mark is still shown as saved, a tap on it is no second radar.
    if (undoable(nowMs) != null) return done.onTapDone(Result.ALREADY_MARKED)
    val zone = zone?.takeIf { isOffered(nowMs) }
    if (zone == null && !anywhere) return done.onTapDone(Result.NOT_IN_ZONE)
    // A fix from the future, the clock having been set back, may be of any age.
    val here = place?.takeIf { nowMs - it.atMs in 0..FRESH_FIX_MS && (it.accuracyM ?: 0f) <= MAX_ACCURACY_M }
      ?: return done.onTapDone(Result.NO_POSITION)
    val heading = wayAt(here.fix, nowMs) ?: return done.onTapDone(Result.NO_DIRECTION)
    val fixed = zone == null || WatchedZone.isRadarStretch(zone)
    val mark = Hazard(
      id = MARK_PREFIX + UUID.randomUUID(),
      type = if (fixed) HazardType.FIXED_CAMERA else HazardType.MOBILE_CAMERA,
      lat = here.fix.lat,
      lon = here.fix.lon,
      heading = Math.round(heading).toInt() % 360,
      createdAt = HazardTimes.nowUtc(nowMs),
      expiresAt = if (fixed) null else HazardTimes.nowUtc(nowMs + SIGHTING_HOURS * 3_600_000L),
      road = zone?.road,
    )
    val tapped = Saved(mark, nowMs + UNDO_MS)
    saved = tapped
    if (zone != null && fixed) {
      marked[mark.id] = Marked(zone.id, heading)
      this.zone = null
    }
    val app = context.applicationContext
    writes.execute {
      val result = try {
        store(app, tapped, fixed, inZone = zone != null, nowMs)
      } catch (_: Exception) {
        Result.FAILED
      }
      if (result == Result.FAILED) marked.remove(mark.id)
      HazardMapLayer.requestRefresh()
      mainHandler.post {
        // Nothing new was stored: there is nothing to undo.
        if (result != Result.SAVED && saved === tapped) saved = null
        done.onTapDone(result)
      }
    }
  }

  private fun store(context: Context, tapped: Saved, fixed: Boolean, inZone: Boolean, nowMs: Long): Result = HazardStore(context).use { store ->
    val mark = tapped.mark
    val nowUtc = HazardTimes.nowUtc(nowMs)
    val same = store.marks(nowUtc).firstOrNull { isSamePlace(it, mark) }
    val known = if (same == null && !inZone) knownCamera(store, mark, HazardDirectionStore(context).all(), nowUtc) else null
    // He is standing at it: neither the new mark nor the camera must warn him on the spot.
    HazardAlertService.countAsWarned(same?.id ?: known?.id ?: mark.id, nowMs)
    if (known != null) return@use Result.ALREADY_MARKED
    if (same != null) {
      // Seen again: a sighting lasts from the last time, and a fixed radar stays one.
      val now = when {
        fixed -> same.copy(type = mark.type, expiresAt = null)
        same.expiresAt != null -> same.copy(expiresAt = mark.expiresAt)
        else -> same
      }
      if (now != same) store.upsert(listOf(now))
      marked.remove(mark.id)?.let { marked[same.id] = it }
      Result.ALREADY_MARKED
    } else {
      store.upsert(listOf(mark))
      tapped.isStored = true
      Result.SAVED
    }
  }

  /** Whether the mark [id] is a fixed radar, kept until removed (true also once it is gone). */
  @JvmStatic
  fun isFixedMark(context: Context, id: String): Boolean = try {
    HazardStore(context).use { it.activeHazardById(id, HazardTimes.nowUtc(System.currentTimeMillis())) }?.expiresAt == null
  } catch (_: Exception) {
    true
  }

  /** The published camera that [mark] is, if any: a mark beside it would warn him twice at one spot. */
  private fun knownCamera(store: HazardStore, mark: Hazard, answers: Map<String, UserDirection>, nowUtc: String): Hazard? {
    val way = mark.heading?.toDouble() ?: return null
    val dLat = KNOWN_CAMERA_M / 111_000.0
    val dLon = dLat / Math.cos(Math.toRadians(mark.lat)).coerceAtLeast(0.01)
    return store.activeHazardsInBox(nowUtc, mark.lat - dLat, mark.lon - dLon, mark.lat + dLat, mark.lon + dLon).firstOrNull { camera ->
      if (camera.type != HazardType.FIXED_CAMERA || camera.line != null) return@firstOrNull false
      if (isMark(camera.id) || !HazardAlertEngine.isPublishedRow(camera)) return@firstOrNull false
      if (WatchedZone.meters(camera.lat, camera.lon, mark.lat, mark.lon) > KNOWN_CAMERA_M) return@firstOrNull false
      when (answers[camera.id]) {
        UserDirection.OPPOSITE -> false
        UserDirection.OURS -> true
        else -> camera.heading?.let { HazardRouteFilter.headingDeltaDeg(it.toDouble(), way) <= SAME_WAY_DEG } ?: true
      }
    }
  }

  private fun isSamePlace(a: Hazard, b: Hazard): Boolean {
    val wayA = a.heading ?: return false
    val wayB = b.heading ?: return false
    return WatchedZone.meters(a.lat, a.lon, b.lat, b.lon) <= SAME_PLACE_M &&
      HazardRouteFilter.headingDeltaDeg(wayA.toDouble(), wayB.toDouble()) <= SAME_WAY_DEG
  }

  /**
   * Removes a mark of the driver's (Undo, or its card on the map) and nothing else: any other id is
   * refused. The zone it had silenced speaks again and the button comes back, from the next fix on.
   * Off the main thread like [tap], after any save still under way.
   */
  @JvmStatic
  fun remove(context: Context, id: String, done: RemoveDone) {
    if (!isMark(id)) return done.onRemoved(false)
    val undone = saved?.takeIf { it.mark.id == id }
    if (undone != null) saved = null
    val app = context.applicationContext
    writes.execute {
      val removed = try {
        // A save that failed or found the radar already marked left nothing to delete.
        HazardStore(app).use { it.deleteMark(id) } || (undone != null && !undone.isStored)
      } catch (_: Exception) {
        false
      }
      if (removed) {
        marked.remove(id)
        HazardAlertService.speakSilencedZonesAgain()
      }
      HazardMapLayer.requestRefresh()
      mainHandler.post { done.onRemoved(removed) }
    }
  }

  /** Waits until every tap so far is stored (tests). */
  internal fun awaitWrites() {
    writes.submit {}.get()
  }

  /** Forgets where the driver is (tests). */
  internal fun reset() {
    place = null
    way = null
    zone = null
    saved = null
    checkedAtMs = 0L
    inside = emptySet()
    entered.clear()
    marked.clear()
  }

  private inline fun <T> HazardStore.use(block: (HazardStore) -> T): T = try {
    block(this)
  } finally {
    close()
  }
}

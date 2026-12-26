package app.scarpirates.hazards

import android.content.Context
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The one-tap "Radar here" button. It is offered while the driver is on a stretch where a radar is
 * known to be but not where ([WatchedZone]), and saves the place he taps at as a mark of his own.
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

  private const val DOUBLE_TAP_MS = 5_000L
  private const val FRESH_FIX_MS = 5_000L
  private const val MAX_ACCURACY_M = 50f
  private const val WAY_KEPT_MS = 600_000L
  private const val WAY_KEPT_M = 100.0
  private const val SAME_PLACE_M = 200.0
  private const val SAME_WAY_DEG = 45.0
  private const val SIGHTING_HOURS = 2

  enum class Result { SAVED, ALREADY_MARKED, NO_POSITION, NO_DIRECTION, NOT_IN_ZONE, FAILED }

  /** A mark just saved, which can be undone until [untilMs]. */
  class Saved(@JvmField val mark: Hazard, @JvmField val untilMs: Long)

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
   */
  internal fun update(
    zones: List<Hazard>,
    around: List<Hazard>,
    fix: HazardFix,
    atMs: Long,
    isPlaceKnown: (Hazard, Double) -> Boolean,
  ) {
    val travel = wayAt(fix, atMs)
    val on = zones.filter { !WatchedZone.onOtherRoad(it, fix.road) && isOn(it, fix, travel) }
    val now = if (travel == null) on else on.sortedBy { !runsWith(it, fix, travel) }
    inside = on.mapTo(HashSet()) { it.id }
    zone = when {
      travel == null || onAverageSpeedSection(around, fix, travel) -> null
      else -> now.firstOrNull { !isPlaceKnown(it, travel) }
    }
    checkedAtMs = atMs
  }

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
   * removes it. Everywhere else the zones are watched by mobile radars: a sighting that expires.
   */
  @JvmStatic
  fun tap(context: Context, nowMs: Long): Result {
    val zone = zone?.takeIf { isOffered(nowMs) } ?: return if (justSaved(nowMs)) Result.ALREADY_MARKED else Result.NOT_IN_ZONE
    if (justSaved(nowMs)) return Result.ALREADY_MARKED
    val here = place?.takeIf { nowMs - it.atMs <= FRESH_FIX_MS && (it.accuracyM ?: 0f) <= MAX_ACCURACY_M }
      ?: return Result.NO_POSITION
    val heading = wayAt(here.fix, nowMs) ?: return Result.NO_DIRECTION
    val fixed = WatchedZone.isRadarStretch(zone)
    val mark = Hazard(
      id = MARK_PREFIX + UUID.randomUUID(),
      type = if (fixed) HazardType.FIXED_CAMERA else HazardType.MOBILE_CAMERA,
      lat = here.fix.lat,
      lon = here.fix.lon,
      heading = Math.round(heading).toInt() % 360,
      createdAt = HazardTimes.nowUtc(nowMs),
      expiresAt = if (fixed) null else HazardTimes.nowUtc(nowMs + SIGHTING_HOURS * 3_600_000L),
      road = zone.road,
    )
    return try {
      HazardStore(context).use { store ->
        val same = store.marks(HazardTimes.nowUtc(nowMs)).firstOrNull { isSamePlace(it, mark) }
        // He is standing at it: the new mark must not warn him on the spot.
        HazardAlertService.countAsWarned(same?.id ?: mark.id, nowMs)
        if (same != null) {
          // Seen again: a sighting lasts from the last time.
          if (!fixed) store.upsert(listOf(same.copy(expiresAt = mark.expiresAt)))
          Result.ALREADY_MARKED
        } else {
          store.upsert(listOf(mark))
          saved = Saved(mark, nowMs + UNDO_MS)
          if (fixed) this.zone = null
          Result.SAVED
        }
      }
    } catch (_: Exception) {
      Result.FAILED
    }.also { HazardMapLayer.requestRefresh() }
  }

  /** Whether the mark [id] is a fixed radar, kept until removed (true also once it is gone). */
  @JvmStatic
  fun isFixedMark(context: Context, id: String): Boolean = try {
    HazardStore(context).use { it.activeHazardById(id, HazardTimes.nowUtc(System.currentTimeMillis())) }?.expiresAt == null
  } catch (_: Exception) {
    true
  }

  private fun justSaved(nowMs: Long): Boolean = saved?.let { nowMs < it.untilMs - UNDO_MS + DOUBLE_TAP_MS } ?: false

  private fun isSamePlace(a: Hazard, b: Hazard): Boolean {
    val wayA = a.heading ?: return false
    val wayB = b.heading ?: return false
    return a.type == b.type && WatchedZone.meters(a.lat, a.lon, b.lat, b.lon) <= SAME_PLACE_M &&
      HazardRouteFilter.headingDeltaDeg(wayA.toDouble(), wayB.toDouble()) <= SAME_WAY_DEG
  }

  /**
   * Removes a mark of the driver's (Undo, or its card on the map) and nothing else: any other id is
   * refused. The zone it had silenced speaks again and the button comes back, from the next fix on.
   */
  @JvmStatic
  fun remove(context: Context, id: String): Boolean {
    if (!isMark(id)) return false
    val removed = try {
      HazardStore(context).use { it.deleteMark(id) }
    } catch (_: Exception) {
      return false
    }
    if (saved?.mark?.id == id) saved = null
    HazardAlertService.speakSilencedZonesAgain()
    HazardMapLayer.requestRefresh()
    return removed
  }

  /** Forgets where the driver is (tests). */
  internal fun reset() {
    place = null
    way = null
    zone = null
    saved = null
    checkedAtMs = 0L
    inside = emptySet()
  }

  private inline fun <T> HazardStore.use(block: (HazardStore) -> T): T = try {
    block(this)
  } finally {
    close()
  }
}

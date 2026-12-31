package app.scarpirates.hazards

import android.app.PendingIntent
import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.sound.TtsPlayer
import app.scarpirates.trucks.TruckLimits
import app.scarpirates.voice.SharedPrefsCustomPromptStore
import app.scarpirates.voice.SharedPrefsVoiceProfileStore
import app.scarpirates.voice.SpeechSink
import app.scarpirates.voice.VoiceProfileManager
import app.scarpirates.voice.VoicePromptPlayer
import app.scarpirates.voice.VoicePromptResolver
import app.scarpirates.voice.VoicePromptSource
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Owns the proximity-alert pipeline for every UI (phone banner + Android Auto
 * car screen): subscribes to [LocationHelper] once, feeds fixes into the
 * [HazardAlertEngine] against the settings-filtered active hazards, and emits
 * one alert per hazard (the engine dedups) to the listeners.
 *
 * Speech reuses the existing TtsPlayer path (no new TTS engine) and respects
 * the hazard voice toggle plus the shared TTS state.
 *
 * Singleton because both the app process and the car session must observe the
 * same engine dedup state — separate instances would double-alert.
 */
object HazardAlertService {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val listeners = CopyOnWriteArraySet<Listener>()

  /** One background thread for the per-fix store query; fixes that pile up behind it are dropped. */
  private val checks = LatestOnlyRunner(Executors.newSingleThreadExecutor { r -> Thread(r, "ScarHazardAlerts") })
  private val engineLock = Any()

  @VisibleForTesting
  internal var engine: HazardAlertEngine = HazardAlertEngine(HazardAlertThresholds())

  /** Where on the active route the driver is; guarded by [engineLock] too. */
  private val progress = RouteProgress()

  /** The zones of the last check, cut to the route when there is one; used on [checks] only. */
  private var zonesNow: List<Hazard> = emptyList()

  /** Which of the route's passes over each of [zonesNow] the driver has before him; empty without a route. */
  private var passesNow: Map<String, Int> = emptyMap()

  /** Zones that stayed silent because their radar's place is known; guarded by [engineLock]. */
  private val silenced = HashSet<String>()

  /** The driver has just marked [id] where he is: no warning about it until he comes back. */
  internal fun countAsWarned(id: String, atMillis: Long) = synchronized(engineLock) { engine.countAsWarned(id, atMillis) }

  /** A mark is gone: a zone it kept silent is checked again on the next fix. */
  internal fun speakSilencedZonesAgain() = synchronized(engineLock) {
    silenced.forEach(engine::forget)
    silenced.clear()
  }

  @Volatile
  private var appContext: Context? = null
  private val locationListener = object : LocationListener {
    override fun onLocationUpdated(location: Location) = onLocationChanged(location)
    override fun onLocationUpdateTimeout() = onLocationLost()
    override fun onLocationDisabled() = onLocationLost()
    override fun onLocationResolutionRequired(pendingIntent: PendingIntent) = onLocationLost()
  }

  private val tracker = HazardWarningTracker()
  private val warningListeners = CopyOnWriteArraySet<WarningListener>()
  private val locationLostRunnable = Runnable { onLocationLost() }
  private var lastStoreCheckMs = 0L // used on the checks thread only
  // The rest of the shown warning's state belongs to the main thread.
  private var isLocationLost = false
  private var speedLimitMps: Double? = null
  private var speedLimitAtMs = 0L

  @VisibleForTesting
  internal var speedLimitLookup: (HazardFix) -> Double = { fix ->
    Framework.nativeGetRoadSpeedLimitMps(fix.lat, fix.lon, fix.headingDeg!!)
  }

  /** Read the map, on [checks]. */
  @VisibleForTesting
  internal var roadNumberLookup: (HazardFix) -> String? = { fix ->
    Framework.nativeGetRoadNumber(fix.lat, fix.lon, fix.headingDeg!!)
  }

  @VisibleForTesting
  internal var roadNumbersAroundLookup: (Double, Double) -> String? = Framework::nativeGetRoadNumbersAround

  /** What is on another road than the driver's when there is no route; used on [checks], reset from any thread. */
  private val otherRoads = OtherRoads({ roadNumberLookup(it) }, { lat, lon -> roadNumbersAroundLookup(lat, lon) })

  /**
   * The warning that applies now, for screens that show it for as long as it does; null when there
   * is none or the location is lost. Main thread.
   */
  @JvmStatic
  @Volatile
  var currentWarning: HazardWarning? = null
    private set

  // SCA-166 voice parity: when the user has recorded their own navigation prompts and switched
  // them on, play the recording; otherwise speak the standard phrase through the existing TTS
  // path. Built once from the app context; a null resolver (custom prompts unavailable) keeps
  // the original TTS-only behaviour.
  @Volatile
  private var promptResolver: VoicePromptResolver? = null
  private val speechSink = SpeechSink { text -> TtsPlayer.INSTANCE.speak(text) }
  private val promptPlayer by lazy { VoicePromptPlayer(speechSink) }

  /** When a hazard warning was last spoken (elapsedRealtime), so less urgent speech can wait its turn. */
  @Volatile
  @JvmStatic
  var lastSpeechElapsedMs: Long = 0L
    private set

  /** One hazard warning; delivered on the main thread. */
  fun interface Listener {
    fun onHazardAlert(alert: HazardAlert)
  }

  /** [currentWarning] looks different now or is gone; delivered on the main thread. */
  fun interface WarningListener {
    fun onHazardWarningChanged()
  }

  @JvmStatic
  fun addWarningListener(listener: WarningListener) {
    warningListeners.add(listener)
  }

  @JvmStatic
  fun removeWarningListener(listener: WarningListener) {
    warningListeners.remove(listener)
  }

  /** The driver said the hazard is not there: stop showing it. It may warn again on another approach. */
  @JvmStatic
  @UiThread
  fun dismissWarning(hazardId: String) {
    tracker.remove(hazardId)
    publishWarning(null)
  }

  @JvmStatic
  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  @JvmStatic
  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  /** Called once per process by the app bootstrap; the car session reuses it. */
  @JvmStatic
  fun start(context: Context, locationHelper: LocationHelper) {
    mainHandler.post {
      if (appContext != null) return@post
      appContext = context.applicationContext
      locationHelper.addListener(locationListener)
    }
  }

  /**
   * Feeds one location fix (called by the internal LocationListener). Native state is read here on
   * the main thread; the store query and the engine run on [checks], off the main thread, and the
   * warning comes back to the main thread.
   */
  @JvmStatic
  fun onLocationChanged(location: Location) {
    // Keep the map layer's "around the user" area and route-change detection current.
    HazardMapLayer.onUserLocation(location.latitude, location.longitude)
    val context = appContext ?: return
    val fix = HazardFix(
      lat = location.latitude,
      lon = location.longitude,
      // GPS bearing is noise when (nearly) stopped; let the engine derive it from fixes.
      headingDeg = if (location.hasBearing() && (!location.hasSpeed() || location.speed >= MIN_BEARING_SPEED_MPS))
        location.bearing.toDouble() else null,
      speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
      road = currentRoad(),
    )
    val route = try { Framework.nativeGetRoutePolyline() } catch (_: Throwable) { null }
    val roads = if (route == null || route.size < 4) null
      else try { RouteRoads.parse(Framework.nativeGetRouteRoadRefs(), route.size / 2 - 1) } catch (_: Throwable) { null }
    val atMillis = System.currentTimeMillis()
    // A provider may hand out an old position first: its age counts from when it was measured.
    val ageMs = if (location.elapsedRealtimeNanos <= 0) 0L
      else maxOf(0L, (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000)
    // An estimate in a tunnel may be far off, no place for a mark that stays.
    if (!LocationUtils.isEstimated(location) && !LocationUtils.isPreview(location))
      RadarHere.onFix(fix, if (location.hasAccuracy()) location.accuracy else null, atMillis - ageMs)
    onLocationFound()
    val accuracyM = if (location.hasAccuracy()) location.accuracy else null
    checks.submit { checkFix(context, fix, route, roads, atMillis, accuracyM) }
  }

  private fun checkFix(context: Context, fix: HazardFix, route: DoubleArray?, roads: RouteRoads?, atMillis: Long, accuracyM: Float?) {
    var raised: HazardAlert? = null
    try {
      val answers = HazardDirectionStore(context).all()
      val alert = nextAlert(context, fix, route, atMillis, answers, roads, accuracyM)
      mainHandler.post { RadarHere.listeners.forEach { it.onRadarHere(RadarHere.isOffered(System.currentTimeMillis())) } }
      if (alert == null) return
      raised = alert
      // A camera the driver marked "other side" (green) is not spoken: it only re-opens the
      // direction card so a wrong answer can be taken back. Everything else is warned,
      // including cameras whose direction is still unknown.
      val otherSide = HazardRouteFilter.isOtherSide(alert.hazard, answers)
      val speak = !otherSide && HazardSettings(context).isVoiceEnabled()
      mainHandler.post {
        if (speak && TtsPlayer.getState().isReady) speakAlert(context, alert)
        listeners.forEach { listener -> listener.onHazardAlert(alert) }
      }
    } catch (_: Exception) {
      // A locked/corrupt store must never crash the app while driving. The next fix retries;
      // no alert is emitted.
    } finally {
      trackWarning(context, fix, raised, atMillis)
    }
    try {
      TruckLimits.onFix(context, fix, route, roads)
    } catch (_: Exception) {
      // As above: the next fix tries again.
    }
  }

  /** Keeps [currentWarning] up to date with one fix and the warning raised for it, if any. Off the main thread. */
  @VisibleForTesting
  internal fun trackWarning(context: Context, fix: HazardFix, alert: HazardAlert?, atMillis: Long) {
    if (alert == null && tracker.isEmpty && currentWarning == null) return
    try {
      val settings = HazardSettings(context)
      val answers = HazardDirectionStore(context).all()
      val nowUtc = HazardTimes.nowUtc(atMillis)
      val isStoreCheckDue = atMillis - lastStoreCheckMs !in 0 until STORE_CHECK_MS
      if (isStoreCheckDue) lastStoreCheckMs = atMillis
      val store = if (isStoreCheckDue) HazardStore(context) else null
      try {
        tracker.onFix(fix, alert, atMillis) { hazard ->
          settings.isAlertEnabled(WatchedZone.shownType(hazard)) && !HazardRouteFilter.isOtherSide(hazard, answers) &&
            (store == null || isStored(store, hazard, nowUtc))
        }
      } finally {
        store?.close()
      }
    } catch (_: Exception) {
      // As in checkFix: the next fix tries again.
    }
    mainHandler.post { publishWarning(fix) }
  }

  /** False once the row has expired or was removed. A database that cannot be read removes nothing. */
  private fun isStored(store: HazardStore, hazard: Hazard, nowUtc: String): Boolean = try {
    store.hasActiveHazard(hazard.id, nowUtc)
  } catch (_: Exception) {
    true
  }

  /** The provider can also stop without a word, so silence counts as a lost location too. */
  @VisibleForTesting
  @UiThread
  internal fun onLocationFound() {
    isLocationLost = false
    mainHandler.removeCallbacks(locationLostRunnable)
    mainHandler.postDelayed(locationLostRunnable, LOCATION_LOST_MS)
  }

  /** Hides the warning. A hazard still ahead when the location returns is shown again. */
  @VisibleForTesting
  @UiThread
  internal fun onLocationLost() {
    isLocationLost = true
    publishWarning(null)
    TruckLimits.onLocationLost()
  }

  @UiThread
  private fun publishWarning(fix: HazardFix?) {
    val alert = if (isLocationLost) null else tracker.current
    if (alert == null) {
      speedLimitMps = null
      speedLimitAtMs = 0L
    } else if (fix != null) {
      updateSpeedLimit(fix)
    }
    val warning = alert?.let { HazardWarning.of(it, speedLimitMps, currentWarning) }
    if (warning == currentWarning) return
    currentWarning = warning
    warningListeners.forEach { it.onHazardWarningChanged() }
  }

  /** A map lookup that must run on the main thread: only while a screen shows the warning, and not on every fix. */
  @UiThread
  private fun updateSpeedLimit(fix: HazardFix) {
    if (warningListeners.isEmpty()) {
      speedLimitMps = null
      speedLimitAtMs = 0L
      return
    }
    // Without a direction (standing at a junction) the nearest road may be the one that crosses.
    if (fix.headingDeg == null) return
    val now = SystemClock.elapsedRealtime()
    if (speedLimitAtMs != 0L && now - speedLimitAtMs < SPEED_LIMIT_MS) return
    speedLimitAtMs = now
    speedLimitMps = try {
      speedLimitLookup(fix).takeIf { it > 0 }
    } catch (_: Throwable) {
      null
    }
  }

  /** From the database to the warning for one fix (null = nothing to say). Runs off the main thread. */
  @VisibleForTesting
  internal fun nextAlert(
    context: Context,
    located: HazardFix,
    route: DoubleArray?,
    atMillis: Long,
    answers: Map<String, UserDirection> = emptyMap(),
    roads: RouteRoads? = null,
    accuracyM: Float? = null,
  ): HazardAlert? {
    val settings = HazardSettings(context)
    synchronized(engineLock) { engine.setDistanceFactor(settings.distanceFactor().toDouble()) }
    val store = HazardStore(context)
    try {
      val hasRoute = route != null && route.size >= 4
      val nowUtc = HazardTimes.nowUtc(atMillis)
      val around = store.activeHazardsInBox(
        nowUtc, located.lat - BOX_DEG, located.lon - BOX_DEG, located.lat + BOX_DEG, located.lon + BOX_DEG,
      )
      // Stretches he was kept quiet about, whose road may swing out of the box.
      val farther = if (hasRoute) emptyList()
        else (synchronized(engineLock) { engine.heldIds() } - around.mapTo(HashSet()) { it.id }).mapNotNull { store.activeHazardById(it, nowUtc) }
      val nearby = (around + farther).filter { settings.isAlertEnabled(WatchedZone.shownType(it)) }
      val fix = withOtherRoads(located, around + farther, route, atMillis, accuracyM)
      val alert = warningFor(nearby, fix, route, atMillis, answers, roads)
      val path = if (hasRoute) RoutePath.of(route!!, roads) else null
      RadarHere.update(zonesNow - farther.toSet(), around, fix, atMillis, hasRoute = path != null) { zone, travel ->
        val at = zone.line?.let { WatchedZone.project(it, fix.lat, fix.lon) }
        val forward = at == null || HazardRouteFilter.headingDeltaDeg(travel, at.bearingDeg) <= 90.0
        isPlaceKnown(store, zone, around.firstOrNull { it.id == zone.id } ?: zone, forward, null, path, atMillis, answers)
      }
      if (alert == null) return null
      val zone = alert.hazard
      if (!WatchedZone.isRadarStretch(zone) || !settings.isAlertEnabled(HazardType.FIXED_CAMERA)) return alert
      val hereM = if (alert.distanceM > 0) -1.0 else WatchedZone.project(zone.line!!, fix.lat, fix.lon).alongM
      val stored = nearby.firstOrNull { it.id == zone.id } ?: zone
      if (!isPlaceKnown(store, zone, stored, alert.zoneForward, hereM, path, atMillis, answers)) return alert
      // The zone counts as announced all the same: once past the camera it does not start talking.
      synchronized(engineLock) { silenced.add(zone.id) }
      return null
    } finally {
      store.close()
    }
  }

  /** [fix] with the stretches [around] it that are on another road, and on his, when there is no route to tell the road. */
  private fun withOtherRoads(fix: HazardFix, around: List<Hazard>, route: DoubleArray?, atMillis: Long, accuracyM: Float?): HazardFix {
    if ((route != null && route.size >= 4) || fix.road != null) {
      otherRoads.reset()
      return fix
    }
    return otherRoads.at(fix, accuracyM, atMillis, around)
  }

  /** The warning due now among [nearby] hazards, if any. */
  @VisibleForTesting
  internal fun warningFor(
    nearby: List<Hazard>,
    fix: HazardFix,
    route: DoubleArray?,
    atMillis: Long,
    answers: Map<String, UserDirection> = emptyMap(),
    roads: RouteRoads? = null,
  ): HazardAlert? {
    // With an active route, warn ONLY about what the map shows: hazards on the route that
    // enforce our direction of travel (same filter as the map layer, incl. the driver's
    // approach-card answers). No route -> free-driving, every nearby hazard qualifies.
    val passes = HashMap<String, Int>()
    if (route == null || route.size < 4) synchronized(engineLock) {
      // Navigation has ended: the same route started again is another drive.
      if (progress.hasRoute) {
        engine.onNewRoute()
        progress.reset()
      }
    }
    val candidates = if (route != null && route.size >= 4)
      onRoute(HazardRouteFilter.filter(nearby, route, overrides = answers, roads = roads), route, roads, fix, passes)
    else nearby
    var entries = nearby.mapNotNull(CameraSection::atEntry)
    if (route != null && route.size >= 4 && entries.isNotEmpty()) entries = HazardRouteFilter.filter(entries, route)
    zonesNow = candidates.filter(WatchedZone::isZone)
    passesNow = passes
    return synchronized(engineLock) { engine.onLocation(fix, atMillis, candidates, answers, passes, entries.associateBy { it.id }) }
  }

  /**
   * True when [zone] is an official radar zone and the place of its radar is known for a driver going
   * [forward] along it: the camera speaks and the zone stays silent. [stored] is the zone as the
   * store has it, not cut to the route.
   *
   * A published camera counts when it stands on the zone's line, and only ahead of [hereM] metres
   * along it when that is given (it is this pass's warning). On an approximate zone or a town's street it never counts.
   *
   * The driver's own mark is the zone's radar itself, wherever it stands along this pass, but only
   * on the road of this drive: where the mark would not warn him, the zone must. With a route that
   * is the route's own stretch over the zone ([path]). Without one it is the zone's line, and a zone
   * known by its two ends only has none where its road bends: there the zone goes on speaking.
   */
  private fun isPlaceKnown(
    store: HazardStore,
    zone: Hazard,
    stored: Hazard,
    forward: Boolean,
    hereM: Double?,
    path: RoutePath?,
    atMillis: Long,
    answers: Map<String, UserDirection>,
  ): Boolean {
    if (!WatchedZone.isRadarStretch(zone)) return false
    val line = zone.line ?: return false
    val nowUtc = HazardTimes.nowUtc(atMillis)
    fun faces(heading: Int, at: WatchedZone.Projection, maxOff: Double): Boolean =
      HazardRouteFilter.headingDeltaDeg(heading.toDouble(), if (forward) at.bearingDeg else at.bearingDeg + 180.0) <= maxOff
    val marked = store.marks(nowUtc).any { mark ->
      val heading = mark.heading
      if (mark.type != HazardType.FIXED_CAMERA || heading == null || answers[mark.id] == UserDirection.OPPOSITE) return@any false
      if (path != null) {
        return@any path.isOnPass(stored, passesNow[zone.id] ?: 0, mark) && path.warnsOf(mark, answers)
      }
      val at = WatchedZone.project(line, mark.lat, mark.lon)
      at.distanceM <= HazardRouteFilter.CAMERA_CORRIDOR_METERS && WatchedZone.holds(zone, mark.lat, mark.lon) && faces(heading, at, 90.0)
    }
    if (marked) return true
    // The stretch itself may lie elsewhere: a camera on it does not prove that it is this zone's radar.
    // In a town the list allows checks on the whole street: one camera on it says nothing of the rest.
    if (zone.isApproximate || WatchedZone.isTownStreet(zone)) return false
    val box = LineBounds.of(zone) ?: return false
    return store.activeHazardsInBox(nowUtc, box[0] - NEAR_LINE_DEG, box[2] - NEAR_LINE_DEG,
      box[1] + NEAR_LINE_DEG, box[3] + NEAR_LINE_DEG).any { camera ->
      if (camera.type != HazardType.FIXED_CAMERA || camera.line != null || RadarHere.isMark(camera.id)) return@any false
      if (answers[camera.id] == UserDirection.OPPOSITE || WatchedZone.onOtherRoad(zone, camera.road)) return@any false
      val at = WatchedZone.project(line, camera.lat, camera.lon)
      if (at.distanceM > HazardRouteFilter.CAMERA_CORRIDOR_METERS) return@any false
      // Before the zone (-1) every camera on it is ahead.
      val ahead = hereM == null || hereM < 0 || (if (forward) at.alongM > hereM else at.alongM < hereM)
      val heading = camera.heading
      ahead && (heading == null || answers[camera.id] == UserDirection.OURS ||
        faces(heading, at, HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG))
    }
  }

  /**
   * Watched zones take the stretch of road the route drives: its real entry, exit and length on this
   * pass. Which of the route's passes over each zone that is goes to [passes], by id.
   */
  private fun onRoute(hazards: List<Hazard>, route: DoubleArray, roads: RouteRoads?, fix: HazardFix, passes: MutableMap<String, Int>): List<Hazard> {
    val path = RoutePath.of(route, roads)
    val here = synchronized(engineLock) {
      if (progress.isNew(path)) engine.onNewRoute()
      progress.update(path, fix)
    }
    return hazards.map { h ->
      val ahead = (if (WatchedZone.isZone(h)) path.ahead(h, here) else null) ?: return@map h
      passes[h.id] = ahead.pass
      ahead.zone
    }
  }

  /** Drops dedup state (settings change, route restart). */
  @JvmStatic
  fun reset() {
    synchronized(engineLock) {
      engine.reset()
      progress.reset()
      silenced.clear()
    }
    otherRoads.reset()
    tracker.clear()
  }

  /** A fresh engine for a test. In the app every fix takes the factor from the settings ([nextAlert]). */
  @VisibleForTesting
  internal fun applyDistanceFactor(factor: Float) {
    synchronized(engineLock) { engine = HazardAlertEngine(HazardAlertThresholds(distanceFactor = factor.toDouble())) }
  }

  /** Road being driven, from the route following info (navigation only), or null. */
  private fun currentRoad(): String? = try {
    if (Framework.nativeIsRoutingActive()) Framework.nativeGetRouteFollowingInfo()?.currentStreet else null
  } catch (_: Throwable) {
    null
  }

  /** Spoken phrase for one hazard, e.g. "Police 300 meters ahead". */
  @VisibleForTesting
  internal fun speech(alert: HazardAlert): String {
    alert.zoneKm?.let { km ->
      if (WatchedZone.isRadarStretch(alert.hazard)) return "Possible radar zone, next $km ${if (km == 1) "kilometer" else "kilometers"}"
      if (alert.hazard.type == HazardType.DANGER_ZONE) {
        return if (alert.distanceM <= 0.0) "Danger zone, next $km kilometers" else "Danger zone ${alert.distanceM.toInt()} meters ahead, $km kilometers"
      }
      if (alert.distanceM <= 0.0) return "Watched zone for mobile radar, helicopter or drone, next $km kilometers"
      return "Watched zone for mobile radar, helicopter or drone, $km kilometers, " +
        "starting ${alert.distanceM.toInt()} meters ahead"
    }
    val kind = when (alert.hazard.type) {
      HazardType.FIXED_CAMERA -> "Speed camera"
      HazardType.MOBILE_CAMERA -> "Mobile speed camera"
      HazardType.POLICE -> "Police"
      HazardType.ACCIDENT -> "Accident"
      HazardType.HAZARD -> "Hazard"
      HazardType.TRAFFIC_JAM -> "Traffic jam"
      HazardType.RED_LIGHT_CAMERA -> "Red-light camera"
      HazardType.ROADWORKS -> "Roadworks"
      HazardType.CLOSURE -> "Road closure"
      HazardType.WEATHER -> "Weather warning"
      HazardType.OBSTACLE -> "Obstacle"
      HazardType.DANGER_ZONE -> "Danger zone"
      HazardType.SURVEILLANCE_CAMERA -> "Surveillance camera"
      HazardType.POSSIBLE_RADAR -> "Possible radar zone"
    }
    return "$kind ${alert.distanceM.toInt()} meters ahead"
  }

  /**
   * Deliver one hazard warning: the user's own recording for this hazard kind when custom prompts
   * are enabled and a clip exists, otherwise the standard spoken phrase via TTS. A playback failure
   * inside [VoicePromptPlayer] degrades to the same TTS fallback, so the driver is always warned.
   */
  private fun speakAlert(context: Context, alert: HazardAlert) {
    lastSpeechElapsedMs = android.os.SystemClock.elapsedRealtime()
    val resolver = promptResolver ?: synchronized(this) {
      promptResolver ?: buildResolver(context).also { promptResolver = it }
    }
    val key = HazardPrompts.promptKey(alert.hazard)
    promptPlayer.play(if (key == null) VoicePromptSource.TtsFallback else resolver.resolve(key), speech(alert))
  }

  private fun buildResolver(context: Context): VoicePromptResolver {
    val profileManager = VoiceProfileManager(SharedPrefsVoiceProfileStore(context))
    return VoicePromptResolver(
      { profileManager.get() },
      SharedPrefsCustomPromptStore(context),
      File(context.filesDir, VOICE_PROMPTS_DIR),
    )
  }

  private const val MIN_BEARING_SPEED_MPS = 2.0f
  private const val BOX_DEG = 0.02 // ~2.2 km square around the fix: enough for the 1 km jam threshold.
  private const val NEAR_LINE_DEG = 0.001 // ~100 m, covers the camera corridor around a zone's line.
  private const val STORE_CHECK_MS = 2_000L
  private const val SPEED_LIMIT_MS = 2_000L
  /** Fixes come every 3 s at the slowest. */
  private const val LOCATION_LOST_MS = 10_000L
  private const val VOICE_PROMPTS_DIR = "voice-prompts"
}

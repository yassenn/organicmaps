package app.scarpirates.fuel

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.PositionMarker
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.sound.TtsPlayer
import app.organicmaps.sdk.util.Config
import app.scarpirates.hazards.HazardAlertService
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One low-fuel warning. */
class LowFuelWarning(val level: FuelLevel, val reading: FuelReading, val atElapsedMs: Long)

/**
 * The running part of the fuel feature, one per process: holds the car data, watches the fuel
 * level, speaks and shows the low-fuel warning and keeps the price cache warm. Started from the
 * application; the phone screens and the Android Auto session both use it.
 *
 * Everything here is optional for navigation: any failure is swallowed and at worst a warning
 * or a price is missing.
 */
object FuelCenter {
  /** Delivered on the main thread. */
  fun interface WarningListener {
    fun onLowFuel(warning: LowFuelWarning)
  }

  private val main = Handler(Looper.getMainLooper())

  /** Files and map lookups. One at a time, never the main thread. */
  @JvmField
  val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
    Thread(task, "fuel-worker").apply { isDaemon = true }
  }

  /** Price downloads, which can take minutes on a weak signal, so lists never queue behind them. */
  @JvmField
  val network: ExecutorService = Executors.newSingleThreadExecutor { task ->
    Thread(task, "fuel-network").apply { isDaemon = true }
  }

  /** Where a station search runs: downloads on [network], saved data on [worker]. */
  @JvmStatic
  fun executorFor(refresh: Refresh): ExecutorService = if (refresh == Refresh.NONE) worker else network

  @Volatile
  private var app: Context? = null

  @JvmField
  val hub = CarDataHub(PrefsCarMemory { app }) { System.currentTimeMillis() }

  private val warningListeners = CopyOnWriteArraySet<WarningListener>()
  private val trip = TripMeter()
  // One watch per source: the car's values and the manual estimate must not clear or re-arm each other.
  private var carMonitor: LowFuelMonitor? = null
  private var manualMonitor: LowFuelMonitor? = null
  private val lastAnnouncedElapsedMs = HashMap<FuelLevel, Long>()
  private var lastSeenCarReading: FuelReading? = null

  @Volatile
  private var lastToldCar: ConnectedCar.Told? = null
  private var manualKm = Double.NaN
  private var manualKmSaved = 0.0
  private var lastCheckElapsedMs = 0L
  private var lastPrefetchElapsedMs = 0L
  private var locationHelper: LocationHelper? = null

  @Volatile
  private var core: OrganicMaps? = null
  private var resumed: WeakReference<Activity>? = null
  private var bannerPending: LowFuelWarning? = null

  @Volatile
  private var lastWarning: LowFuelWarning? = null

  private var repositoryInstance: PriceRepository? = null
  private var userPricesInstance: UserPrices? = null

  private val locationListener = LocationListener { location -> onFix(location) }

  /** Called once per process by the application. */
  @JvmStatic
  fun start(context: Context, organicMaps: OrganicMaps) {
    main.post {
      if (app != null) return@post
      val appContext = context.applicationContext
      app = appContext
      core = organicMaps
      val helper = organicMaps.locationHelper
      locationHelper = helper
      try {
        val saved = FuelSettings(appContext)
        carMonitor = LowFuelMonitor(saved.warnedLevel)
        manualMonitor = LowFuelMonitor(saved.warnedLevelManual)
        helper.addListener(locationListener)
        hub.addListener { onCarDataChanged() }
        (appContext as? Application)?.registerActivityLifecycleCallbacks(activityWatcher)
      } catch (_: RuntimeException) {
        // The fuel feature is off for this run; the app itself is unaffected.
      }
    }
  }

  @JvmStatic
  fun context(): Context? = app

  /**
   * False until the map engine is up. A screen restored by the system after the app was killed
   * can run before that, and must not touch the map then.
   */
  @JvmStatic
  fun isCoreReady(): Boolean = try {
    core?.arePlatformAndCoreInitialized() == true
  } catch (_: RuntimeException) {
    false
  }

  @JvmStatic
  fun settings(): FuelSettings? = app?.let { FuelSettings(it) }

  @JvmStatic
  fun addWarningListener(listener: WarningListener) {
    warningListeners.add(listener)
  }

  @JvmStatic
  fun removeWarningListener(listener: WarningListener) {
    warningListeners.remove(listener)
  }

  /** The newest warning while the fuel is still low, else null. */
  @JvmStatic
  fun activeWarning(): LowFuelWarning? = lastWarning

  @JvmStatic
  @Synchronized
  fun repository(): PriceRepository? {
    repositoryInstance?.let { return it }
    val context = app ?: return null
    return PriceRepository(PriceCache(File(context.filesDir, "fuel/prices")), AndroidFuelHttp()) { System.currentTimeMillis() }
      .also { repositoryInstance = it }
  }

  @JvmStatic
  @Synchronized
  fun userPrices(): UserPrices? {
    userPricesInstance?.let { return it }
    val context = app ?: return null
    return UserPrices(File(context.filesDir, "fuel/user_prices.json")).also { userPricesInstance = it }
  }

  @JvmStatic
  fun locationHelper(): LocationHelper? = locationHelper

  /** Last position the phone knows, or null. Main thread. */
  @JvmStatic
  fun lastLocation(): Location? = try {
    locationHelper?.savedLocation
  } catch (_: RuntimeException) {
    null
  }

  /** Flat `[lat, lon, ...]` of the route being planned or driven, or null. Main thread. */
  @JvmStatic
  fun routePolyline(): DoubleArray? = try {
    if (Framework.nativeIsRoutingActive()) Framework.nativeGetRoutePolyline()?.takeIf { it.size >= 4 } else null
  } catch (_: Throwable) {
    null
  }

  /**
   * What is known about the tank now: the car's own values when Android Auto sends any,
   * otherwise the manual estimate when the driver switched it on, otherwise null.
   */
  @JvmStatic
  fun currentReading(): FuelReading? = hub.liveFuelReading() ?: manualEstimate()

  /** The manual estimate, or null when it is off or not set up. */
  @JvmStatic
  fun manualEstimate(): FuelReading? {
    val settings = settings() ?: return null
    if (!settings.isManualEnabled) return null
    val tank = settings.manualTank() ?: return null
    val km = if (manualKm.isNaN()) tank.kmSinceSet else manualKm
    return ManualTank(tank.tankLitres, tank.consumptionLPer100, tank.levelLitres, km).estimate()
  }

  /** "Filled up", or a level typed by the driver (0..100). Main thread. */
  @JvmStatic
  fun setManualLevel(percent: Double) {
    val settings = settings() ?: return
    val tank = settings.tankLitres ?: return
    settings.setManualLevelLitres(tank * percent.coerceIn(0.0, 100.0) / 100.0)
    manualKm = 0.0
    manualKmSaved = 0.0
    trip.reset()
    check(force = true)
  }

  /** Settings changed: read them again at the next check. Main thread. */
  @JvmStatic
  fun onSettingsChanged() {
    manualKm = Double.NaN
    check(force = true)
  }

  private fun onFix(location: Location) {
    // The car stands still: nothing is burnt and the stations are not near.
    if (LocationUtils.isPreview(location)) return
    try {
      val settings = settings() ?: return
      if (settings.isManualEnabled) countDistance(settings, location)
      passOnConnectedCar()
      check(force = false)
      prefetch(settings, location)
    } catch (_: RuntimeException) {
      // Never let a fuel problem reach the location pipeline.
    }
  }

  private fun countDistance(settings: FuelSettings, location: Location) {
    if (manualKm.isNaN()) {
      manualKm = settings.manualTank()?.kmSinceSet ?: return
      manualKmSaved = manualKm
    }
    val accuracy = if (location.hasAccuracy()) location.accuracy else null
    manualKm += trip.onFix(location.latitude, location.longitude, SystemClock.elapsedRealtime(), accuracy)
    if (manualKm - manualKmSaved >= SAVE_EVERY_KM) {
      manualKmSaved = manualKm
      settings.setManualKm(manualKm)
    }
  }

  /** Car values arrive many times a second (sensors); only a change in the fuel values matters here. */
  private fun onCarDataChanged() {
    passOnConnectedCar()
    val reading = hub.liveFuelReading()
    if (reading == lastSeenCarReading) return
    lastSeenCarReading = reading
    main.post {
      try {
        check(force = true)
      } catch (_: RuntimeException) {
      }
    }
  }

  /** Tells the map which car it is, for the car marker: once per car, as soon as the map engine is up. */
  private fun passOnConnectedCar() {
    val told = ConnectedCar.told(hub) ?: return
    if (told == lastToldCar) return
    main.post {
      if (told == lastToldCar || !isCoreReady()) return@post
      try {
        PositionMarker.setConnectedCar(ConnectedCar.markerFor(told).orEmpty())
        lastToldCar = told
      } catch (_: RuntimeException) {
        // The marker is an extra: it stays as it was.
      }
    }
  }

  private fun check(force: Boolean) {
    val settings = settings() ?: return
    val now = SystemClock.elapsedRealtime()
    if (!force && now - lastCheckElapsedMs < CHECK_EVERY_MS) return
    lastCheckElapsedMs = now
    if (!settings.isWarnEnabled) return
    val reading = currentReading() ?: return
    val watch = (if (reading.estimated) manualMonitor else carMonitor) ?: return
    val before = watch.level
    val announce = watch.update(reading, settings.limits)
    if (watch.level != before) {
      if (reading.estimated) settings.warnedLevelManual = watch.level else settings.warnedLevel = watch.level
    }
    if (watch.level == FuelLevel.OK) {
      lastWarning = null
      bannerPending = null
    }
    if (announce == null) return
    // A gauge or low-fuel light that flickers must not nag: the same warning at most every 15 minutes.
    val last = lastAnnouncedElapsedMs[announce]
    if (last != null && now - last < MIN_REPEAT_MS) return
    lastAnnouncedElapsedMs[announce] = now
    warn(LowFuelWarning(announce, reading, now), settings)
  }

  private fun warn(warning: LowFuelWarning, settings: FuelSettings) {
    lastWarning = warning
    for (listener in warningListeners) {
      try {
        listener.onLowFuel(warning)
      } catch (_: RuntimeException) {
      }
    }
    val context = app ?: return
    if (settings.isVoiceEnabled) speakWhenQuiet(FuelText.spoken(spokenContext(context), warning), 0)
    val activity = resumed?.get()
    if (activity != null) showBanner(activity, warning) else bannerPending = warning
  }

  /**
   * The shared speech player cuts off whatever is being said, so a fuel warning waits until
   * the last radar warning has had time to finish. Radar warnings never wait for fuel.
   */
  private fun speakWhenQuiet(text: String, attempt: Int) {
    val since = SystemClock.elapsedRealtime() - HazardAlertService.lastSpeechElapsedMs
    if (since in 0 until HAZARD_HOLD_MS && attempt < MAX_SPEECH_WAITS) {
      main.postDelayed({ speakWhenQuiet(text, attempt + 1) }, HAZARD_HOLD_MS - since + 250)
      return
    }
    try {
      if (TtsPlayer.getState().isReady) TtsPlayer.INSTANCE.speak(text)
    } catch (_: RuntimeException) {
    }
  }

  /** Speech is worded in the voice's language where we have it, so the engine pronounces it right. */
  private fun spokenContext(context: Context): Context = try {
    val language = Config.TTS.getLanguage().orEmpty().substringBefore('-').substringBefore('_')
    if (language.isEmpty()) context
    else context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale(language)) })
  } catch (_: RuntimeException) {
    context
  }

  private fun showBanner(activity: Activity, warning: LowFuelWarning) {
    bannerPending = null
    try {
      val root = activity.findViewById<android.view.View>(android.R.id.content) ?: return
      val bar = Snackbar.make(root, FuelText.banner(activity, warning), BANNER_MS)
      if (activity !is FuelActivity) {
        bar.setAction(R.string.fuel_action_stations) { FuelActivity.open(activity, FuelActivity.PAGE_STATIONS) }
      }
      bar.show()
    } catch (_: RuntimeException) {
      // An activity without a Material theme cannot host the banner; the voice warning still ran.
    }
  }

  private fun prefetch(settings: FuelSettings, location: Location) {
    if (!settings.isAutoRefresh) return
    val now = SystemClock.elapsedRealtime()
    if (lastPrefetchElapsedMs != 0L && now - lastPrefetchElapsedMs < PREFETCH_EVERY_MS) return
    lastPrefetchElapsedMs = now
    val context = app ?: return
    val route = routePolyline()?.let { OfflinePlaces.routeAhead(location.latitude, location.longitude, it, PREFETCH_AHEAD_KM) }
    val region = try {
      MapManager.nativeFindCountry(location.latitude, location.longitude)
    } catch (_: Throwable) {
      null
    }
    val provinces = StationSearch.provinces(location.latitude, location.longitude, region, route)
    if (provinces.isEmpty()) return
    network.execute {
      try {
        if (FuelNet.isOnline(context)) repository()?.refresh(provinces, manual = false, allowLargeFile = FuelNet.isUnmetered(context))
      } catch (_: RuntimeException) {
      }
    }
  }

  private val activityWatcher = object : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
      resumed = WeakReference(activity)
      // After the activity has finished resuming, so the map screen is attached to the router again.
      // Only the map screen is attached to the router, so only it may act on a requested stop.
      if (activity.javaClass.simpleName == MAP_ACTIVITY) main.post { if (resumed?.get() === activity) FuelStops.runPending(activity) }
      val pending = bannerPending ?: return
      // A warning raised while the screen was off is still worth showing for a while.
      if (SystemClock.elapsedRealtime() - pending.atElapsedMs < PENDING_BANNER_MS) showBanner(activity, pending)
      else bannerPending = null
    }

    override fun onActivityPaused(activity: Activity) {
      if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
  }

  private const val CHECK_EVERY_MS = 5_000L
  private const val MIN_REPEAT_MS = 15 * 60 * 1000L
  private const val MAP_ACTIVITY = "MwmActivity"
  private const val SAVE_EVERY_KM = 0.3
  private const val PREFETCH_EVERY_MS = 10 * 60 * 1000L
  private const val PREFETCH_AHEAD_KM = 300.0
  private const val HAZARD_HOLD_MS = 8_000L
  private const val MAX_SPEECH_WAITS = 6
  private const val BANNER_MS = 12_000
  private const val PENDING_BANNER_MS = 10 * 60 * 1000L
}

/** Remembered car values as one JSON string in the fuel preferences. */
internal class PrefsCarMemory(private val context: () -> Context?) : CarDataMemory {
  private val gson = Gson()

  override fun load(): Map<CarItem, CarReading> {
    val json = context()?.let { FuelSettings(it).carMemoryJson } ?: return emptyMap()
    val type = object : TypeToken<Map<String, CarReading>>() {}.type
    val raw: Map<String, CarReading?> = try {
      gson.fromJson(json, type) ?: emptyMap()
    } catch (_: RuntimeException) {
      emptyMap()
    }
    val values = HashMap<CarItem, CarReading>()
    for ((name, reading) in raw) {
      val item = CarItem.entries.firstOrNull { it.name == name } ?: continue
      if (reading != null) values[item] = reading
    }
    return values
  }

  override fun save(values: Map<CarItem, CarReading>) {
    val context = context() ?: return
    FuelSettings(context).carMemoryJson = gson.toJson(values.mapKeys { it.key.name })
  }
}

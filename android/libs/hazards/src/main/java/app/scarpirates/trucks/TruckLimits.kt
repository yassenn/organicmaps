package app.scarpirates.trucks

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.RoutingOptions
import app.organicmaps.sdk.sound.TtsPlayer
import app.scarpirates.hazards.HazardAlertService
import app.scarpirates.hazards.HazardFix
import app.scarpirates.hazards.HazardMapLayer
import app.scarpirates.hazards.HazardSettings
import app.scarpirates.hazards.LatestOnlyRunner
import app.scarpirates.hazards.RoutePath
import app.scarpirates.hazards.RouteProgress
import app.scarpirates.hazards.RouteRoads
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Truck limits on the planned route, for the phone and the car alike: checks a route once in the
 * background, keeps the result, and warns while driving it. Does nothing while the "Truck" section
 * of the settings is off, and nothing without a route.
 */
object TruckLimits {
  /** The result for the route on the map has changed; main thread. */
  fun interface ReportListener {
    fun onTruckReportChanged()
  }

  /** [currentWarning] has changed; main thread. */
  fun interface WarningListener {
    fun onTruckWarningChanged()
  }

  private class Checked(val route: DoubleArray, val truck: TruckProfile, val report: TruckReport?) {
    fun isFor(route: DoubleArray, truck: TruckProfile) =
      this.truck == truck && (this.route === route || this.route.contentEquals(route))
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val checks = LatestOnlyRunner(Executors.newSingleThreadExecutor { r -> Thread(r, "TruckLimits") })
  private val reportListeners = CopyOnWriteArraySet<ReportListener>()
  private val warningListeners = CopyOnWriteArraySet<WarningListener>()

  /** The route being checked (without a report yet) or checked last. */
  @Volatile private var checked: Checked? = null

  // Guarded by [warner].
  private val warner = TruckWarner()
  private val progress = RouteProgress()

  /** The warning a screen shows now; null when there is none. */
  @JvmStatic
  @Volatile
  var currentWarning: TruckWarning? = null
    private set

  @VisibleForTesting
  internal var isNavigating: () -> Boolean = { RoutingController.get().isVehicleNavigation }

  /** Not for a walk or a bicycle. */
  @VisibleForTesting
  internal var isCarRoute: () -> Boolean = { RoutingController.get().isVehicleRouterType }

  /** Tells the router the truck; true when it had another one. */
  @VisibleForTesting
  internal var setRouterTruck: (TruckProfile?) -> Boolean = { truck ->
    if (truck == null) RoutingOptions.clearTruck()
    else RoutingOptions.setTruck(truck.height ?: 0, truck.weight ?: 0, truck.length ?: 0, truck.width ?: 0, truck.axle ?: 0)
  }

  @VisibleForTesting
  internal var rebuildPlannedRoute: () -> Unit = { RoutingController.get().onRoutingOptionsChanged() }

  @JvmStatic fun addReportListener(listener: ReportListener) { reportListeners.add(listener) }
  @JvmStatic fun removeReportListener(listener: ReportListener) { reportListeners.remove(listener) }
  @JvmStatic fun addWarningListener(listener: WarningListener) { warningListeners.add(listener) }
  @JvmStatic fun removeWarningListener(listener: WarningListener) { warningListeners.remove(listener) }

  @JvmStatic
  fun isEnabled(context: Context): Boolean = TruckSettings(context).isEnabled()

  /** What is known about the route on the map; null while it is being checked, or when the section is off. */
  @JvmStatic
  @UiThread
  fun reportForCurrentRoute(context: Context): TruckReport? {
    if (!isEnabled(context)) return null
    val route = Framework.nativeGetRoutePolyline() ?: return null
    if (route.size < 4) return null
    return reportFor(context, route, RouteRoads.parse(Framework.nativeGetRouteRoadRefs(), route.size / 2 - 1))
  }

  /** What to say about the route on the map before the drive; empty when there is nothing to say. */
  @JvmStatic
  @UiThread
  fun summaryForCurrentRoute(context: Context): List<String> {
    val truck = TruckSettings(context).profile()
    if (truck == null || !isCarRoute()) return emptyList()
    return TruckText.summary(context, reportForCurrentRoute(context), truck)
  }

  /** The report for [route] if it is ready, else starts working on it. Any thread. */
  @JvmStatic
  fun reportFor(context: Context, route: DoubleArray?, roads: RouteRoads?): TruckReport? {
    if (route == null || route.size < 4 || !isCarRoute()) return null
    val truck = TruckSettings(context).profile() ?: return null
    return check(context, truck, route, roads)
  }

  @Synchronized
  private fun check(context: Context, truck: TruckProfile, route: DoubleArray, roads: RouteRoads?): TruckReport? {
    checked?.let { if (it.isFor(route, truck)) return it.report }
    val work = Checked(route, truck, null)
    checked = work
    val assets = context.applicationContext.assets
    checks.submit {
      val report = try {
        TruckRoute(route, roads).check(truck, { name -> read(assets, name) }) { checked === work }
      } catch (_: Exception) {
        // Nothing can be said about this route, and nothing is pretended.
        TruckReport(emptyList(), emptyList(), isPartlyUnknown = true)
      }
      if (report != null) publish(work, Checked(route, truck, report))
    }
    return null
  }

  @Synchronized
  private fun publish(work: Checked, done: Checked) {
    if (checked !== work) return
    checked = done
    mainHandler.post {
      reportListeners.forEach { it.onTruckReportChanged() }
      HazardMapLayer.requestRefresh()
    }
  }

  private fun read(assets: android.content.res.AssetManager, area: String): ByteArray? = try {
    assets.open("$FOLDER/$area.trk").use { it.readBytes() }
  } catch (_: FileNotFoundException) {
    null
  } catch (_: IOException) {
    null
  }

  /** The router keeps its own copy of the truck: brings it in line when the app starts, once the core is ready. */
  @JvmStatic
  @UiThread
  fun onCoreReady(context: Context) {
    setRouterTruck(TruckSettings(context).profile())
  }

  /**
   * The settings have changed: a planned route is built again for the truck as it is now, and checked again.
   * A route being driven stays until the next reroute.
   */
  @JvmStatic
  @UiThread
  fun onSettingsChanged(context: Context) {
    updateRouter(context)
    if (!isEnabled(context)) stop()
    reportForCurrentRoute(context)
    reportListeners.forEach { it.onTruckReportChanged() }
    HazardMapLayer.requestRefresh()
  }

  @VisibleForTesting
  internal fun updateRouter(context: Context) {
    if (setRouterTruck(TruckSettings(context).profile()) && isCarRoute()) rebuildPlannedRoute()
  }

  private fun stop() {
    checked = null
    synchronized(warner) {
      warner.reset()
      progress.reset()
    }
    show(null)
  }

  /** One location fix, on the alert thread; the route and its road numbers are those of this fix. */
  internal fun onFix(context: Context, fix: HazardFix, route: DoubleArray?, roads: RouteRoads?) {
    val truck = TruckSettings(context).profile()
    if (truck == null || route == null || route.size < 4 || !isNavigating()) {
      if (truck == null && checked == null && currentWarning == null) return
      synchronized(warner) {
        warner.reset()
        progress.reset()
      }
      show(null)
      return
    }
    val report = check(context, truck, route, roads) ?: return
    val path = RoutePath.of(route, roads)
    val say = synchronized(warner) {
      // A camera warning cut the last one off: it is still to be said.
      spoken?.let { if (HazardAlertService.lastSpeechElapsedMs in spokenFromMs until spokenUntilMs) { warner.markUnsaid(it); spoken = null } }
      val alongM = progress.update(path, fix)
      if (alongM == null || path.index.nearestWithin(fix.lat, fix.lon, OFF_ROUTE_M) == null) {
        warner.hide()
        null
      } else {
        warner.onProgress(report, alongM, fix.speedMps, HazardSettings(context).distanceFactor().toDouble(), fix.lat to fix.lon)
      }
    }
    show(synchronized(warner) { warner.current })
    if (say != null) mainHandler.post { speak(context, say, fix.speedMps) }
  }

  // The last truck warning spoken, and when it began and will have ended. Guarded by [warner].
  private var spoken: TruckWarning? = null
  private var spokenFromMs = 0L
  private var spokenUntilMs = 0L

  /** On the main thread, after a camera warning of the same fix: what is being said is not cut off. */
  @UiThread
  private fun speak(context: Context, warning: TruckWarning, speedMps: Double?) {
    val now = SystemClock.elapsedRealtime()
    val cameraMs = HazardAlertService.lastSpeechElapsedMs
    if (cameraMs > 0 && now < cameraMs + SPEECH_PAUSE_MS) return
    val text = TruckText.speech(warning)
    synchronized(warner) {
      // The next fix brings what is left to say; nothing more is said on a road already left.
      if (now < spokenUntilMs || currentWarning == null) return
      warner.markSaid(warning, speedMps)
      if (!HazardSettings(context).isVoiceEnabled() || !TtsPlayer.getState().isReady) return
      spoken = warning
      spokenFromMs = now
      spokenUntilMs = now + maxOf(SPEECH_PAUSE_MS, text.length * MS_PER_LETTER)
    }
    TtsPlayer.INSTANCE.speak(text)
  }

  /** The location is lost: what is ahead is not known. */
  internal fun onLocationLost() {
    synchronized(warner) { warner.hide() }
    show(null)
  }

  private fun show(warning: TruckWarning?) {
    if (warning == currentWarning) return
    currentWarning = warning
    mainHandler.post { warningListeners.forEach { it.onTruckWarningChanged() } }
  }

  private const val FOLDER = "trucks"
  private const val OFF_ROUTE_M = 40.0
  private const val SPEECH_PAUSE_MS = 4_000L
  private const val MS_PER_LETTER = 80L
}

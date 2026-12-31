package app.scarpirates.drive

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import androidx.core.location.LocationCompat
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.routing.RoutingController
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Feeds [DrivingHabitsTracker] with the fixes the app gets anyway and keeps what it learns on this phone, in a
 * file that Android neither backs up nor moves to another phone. It asks for no location and no sensors, uses
 * no network and logs nothing. Main thread; only the file is read and written elsewhere.
 */
@UiThread
object DrivingHabitsService {
    /** A card, the trip, whether the car moves or the habits are not what they were. */
    fun interface Listener {
        fun onDrivingHabitsChanged()
    }

    private const val PREFS = "scar_driving_nickname"
    private const val KEY_ON = "on"
    private const val FILE = "driving_habits.txt"
    private const val TICK_MS = 30_000L

    private val handler = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "DrivingHabits") }
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val ticker = Runnable {
        isTicking = false
        tracker?.tick()
        publish()
    }
    private var isTicking = false
    private var published: Any? = null
    private var isCarConnected = false

    private lateinit var prefs: SharedPreferences
    private lateinit var file: DrivingHabitsFile
    private lateinit var locationHelper: LocationHelper

    /** Null until the file has been read. */
    private var tracker: DrivingHabitsTracker? = null

    /** The last limit read for the free-drive speedometer, and when. */
    private var sharedLimitMps = 0.0
    private var sharedLimitAtMs: Long? = null

    /** Reads the map. */
    @VisibleForTesting
    internal var limitLookup: (lat: Double, lon: Double, bearing: Double) -> Double =
        Framework::nativeGetRoadSpeedLimitMps

    private val locationListener = object : LocationListener {
        override fun onLocationUpdated(location: Location) = onLocation(location)
        override fun onLocationResolutionRequired(pendingIntent: PendingIntent) = Unit
    }

    /** Null while the file is being read. */
    @JvmStatic
    val habits: DrivingHabits? get() = tracker?.habits

    @JvmStatic
    val isOnTrip: Boolean get() = tracker?.isOnTrip == true

    /** On unless he switched it off. Off, not even the fixes are listened to. */
    @JvmStatic
    var isOn: Boolean
        get() = prefs.getBoolean(KEY_ON, true)
        set(value) {
            if (value == isOn) return
            prefs.edit().putBoolean(KEY_ON, value).apply()
            tracker?.let {
                it.isOn = value
                listen(value)
            }
            publish()
        }

    /** The nickname to show on the phone's map now, or null. */
    @JvmStatic
    val card: Nickname?
        get() = RoutingController.get().let { tracker?.card(isRouteActive = it.isNavigating || it.isPlanning) }

    /** The nickname to show on the car's screen now, or null. */
    @JvmStatic
    val carCard: Nickname?
        get() = RoutingController.get().let { tracker?.carCard(isRouteActive = it.isNavigating || it.isPlanning) }

    /** False when the car moves, or when the nickname was erased or switched off. */
    fun isCarCardKept(nickname: Nickname): Boolean = tracker?.isCarCardKept(nickname) == true

    fun onCarCardShown() {
        tracker?.onCarCardShown()
        publish()
    }

    /** An Android Auto session begins or ends. */
    fun onCarConnected(isConnected: Boolean) {
        isCarConnected = isConnected
        tracker?.onCarConnected(isConnected)
        publish()
    }

    /** Once per process. */
    @JvmStatic
    fun start(context: Context, locationHelper: LocationHelper) {
        val app = context.applicationContext
        this.locationHelper = locationHelper
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        RoutingController.get().addNavigationStateListener(::onNavigation)
        disk.execute {
            file = DrivingHabitsFile(File(app.noBackupFilesDir, FILE))
            val saved = file.read()
            handler.post {
                tracker = DrivingHabitsTracker(SystemClock::elapsedRealtime, ::roadLimit, saved, isOn) { habits ->
                    disk.execute { file.write(habits) }
                }
                tracker?.onCarConnected(isCarConnected)
                if (isOn) listen(true)
                publish()
            }
        }
    }

    @JvmStatic
    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @JvmStatic
    fun dismissCard() {
        tracker?.dismissCard()
        publish()
    }

    @JvmStatic
    fun erase() {
        tracker?.erase()
        disk.execute { file.delete() }
        publish()
    }

    /** Saves a second lookup: the free-drive speedometer has just read the limit of the road under [location]. */
    @JvmStatic
    fun shareRoadLimit(location: Location, limitMps: Double) {
        sharedLimitMps = limitMps
        sharedLimitAtMs = location.atMs()
    }

    private fun listen(isOn: Boolean) {
        if (isOn) locationHelper.addListener(locationListener) else locationHelper.removeListener(locationListener)
    }

    /** Told before the engine drops the route: it still knows whether he is there or has cancelled it. */
    private fun onNavigation(isActive: Boolean) {
        if (isActive) {
            tracker?.forgetArrival()
        } else if (RoutingController.get().isVehicleRouterType && !locationHelper.isRouteSimulated &&
            isRouteFinished()
        ) {
            tracker?.onArrival()
        }
        publish()
    }

    private fun isRouteFinished() = try {
        Framework.nativeIsRouteFinished()
    } catch (_: UnsatisfiedLinkError) { // no native library
        false
    }

    private fun onLocation(location: Location) {
        val tracker = tracker ?: return
        if (isMeasured(location)) {
            val routing = RoutingController.get()
            tracker.onFix(location.toFix(), isByCar = !routing.isNavigating || routing.isVehicleRouterType)
        } else {
            tracker.onEstimatedFix()
        }
        publish()
    }

    /** The one place that refuses positions nobody measured: estimated in a tunnel, a simulated route, a fake GPS. */
    private fun isMeasured(location: Location) = !LocationUtils.isEstimated(location) &&
        !locationHelper.isRouteSimulated && !LocationCompat.isMock(location)

    private fun Location.toFix() = DrivingFix(
        atMs = atMs(),
        lat = latitude,
        lon = longitude,
        speedMps = if (hasSpeed()) speed.toDouble() else null,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
        accuracyM = if (hasAccuracy()) accuracy.toDouble() else null,
        speedAccuracyMps = if (LocationCompat.hasSpeedAccuracy(this)) {
            LocationCompat.getSpeedAccuracyMetersPerSecond(this).toDouble()
        } else {
            null
        },
    )

    private fun Location.atMs() = elapsedRealtimeNanos / 1_000_000

    /** The limit navigation shows, or without a route the one of the road under the car. */
    @VisibleForTesting
    internal fun roadLimit(fix: DrivingFix): Double? = try {
        if (RoutingController.get().isNavigating) {
            Framework.nativeGetRouteFollowingInfo()?.speedLimitMps
        } else {
            val sharedAt = sharedLimitAtMs
            when {
                sharedAt != null && fix.atMs - sharedAt in 0 until HabitMeter.LIMIT_LOOKUP_MS -> sharedLimitMps

                // Without a direction it may be the road that crosses.
                fix.bearingDeg == null -> null

                else -> limitLookup(fix.lat, fix.lon, fix.bearingDeg)
            }
        }
    } catch (_: Throwable) { // no native library, or a map that cannot be read
        null
    }

    private fun publish() {
        val card = card
        val carCard = carCard
        if (!isTicking && (isOnTrip || card != null || carCard != null)) {
            isTicking = true
            handler.postDelayed(ticker, TICK_MS)
        }
        // The totals change with every fix; nobody is shown them while driving.
        val now = listOf(
            tracker != null,
            card,
            carCard,
            isOnTrip,
            tracker?.isMoving,
            habits?.nickname,
            habits?.totals == HabitTotals(),
        )
        if (now == published) return
        published = now
        listeners.forEach(Listener::onDrivingHabitsChanged)
    }
}

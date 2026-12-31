package app.scarpirates.journey

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.UiThread
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.routing.RoutingController
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Writes down each drive with a route when it ends: date, distance, times and speeds, never a place. It stays on this
 * phone, in a file that Android does not back up. Main thread; only the file is read and written elsewhere.
 */
@UiThread
object TripLogService {
    fun interface Listener {
        fun onTripsChanged()
    }

    private const val PREFS = "scar_trip_log"
    private const val KEY_ON = "on"

    /** In the folder of the files that are not backed up. */
    const val FILE = "trips.txt"

    /** The drive that isn't in it yet. */
    const val CURRENT_FILE = FILE + TripFile.CURRENT

    /** Rerouting and adding a stop leave the navigation for a moment: that is still the same drive. */
    private const val PAUSE_MS = 5 * 60_000L

    private const val SAVE_EVERY_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "TripLog") }
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val finish = Runnable(::finishTrip)

    private lateinit var prefs: SharedPreferences
    private lateinit var file: TripFile
    private lateinit var locationHelper: LocationHelper
    private var meter: TripMeter? = null
    private var isListening = false
    private var savedAtMs = 0L

    /** Null while the file is being read. */
    @JvmStatic
    var trips: List<Trip>? = null
        private set

    private val locationListener = object : LocationListener {
        override fun onLocationUpdated(location: Location) = onLocation(location)
        override fun onLocationResolutionRequired(pendingIntent: PendingIntent) = Unit
    }

    /** On unless switched off. */
    @JvmStatic
    var isOn: Boolean
        get() = prefs.getBoolean(KEY_ON, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ON, value).apply()
            if (!value) forgetCurrent()
            listen()
        }

    /** Once per process. */
    @JvmStatic
    fun start(context: Context, locationHelper: LocationHelper) {
        val app = context.applicationContext
        this.locationHelper = locationHelper
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        RoutingController.get().addNavigationStateListener { onNavigation(it) }
        disk.execute {
            file = TripFile(File(app.noBackupFilesDir, FILE))
            val left = file.readCurrent()
            // The app was closed in the middle of a drive, or after it.
            if (left != null && System.currentTimeMillis() - left.second in 0..PAUSE_MS) handler.post { goOn(left.first) }
            publish(if (left == null) file.read() else file.add(left.first))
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

    /** A drive that is still going on is written again under the same start, with what came since. */
    private fun goOn(trip: Trip) {
        if (meter != null || !isOn) return
        meter = TripMeter(trip)
        onNavigation(RoutingController.get().isNavigating)
    }

    private fun forgetCurrent() {
        handler.removeCallbacks(finish)
        meter = null
        disk.execute { file.deleteCurrent() }
    }

    /** The trips so far; the one being driven begins again. */
    @JvmStatic
    fun erase() {
        handler.removeCallbacks(finish)
        meter = null
        disk.execute {
            file.delete()
            publish(emptyList())
        }
    }

    private fun publish(trips: List<Trip>) {
        handler.post {
            this.trips = trips
            listeners.forEach(Listener::onTripsChanged)
        }
    }

    private fun onNavigation(isNavigating: Boolean) {
        handler.removeCallbacks(finish)
        if (!isNavigating && meter != null) {
            // The app may be closed right after the arrival.
            save()
            handler.postDelayed(finish, PAUSE_MS)
        }
        listen()
    }

    private fun listen() {
        val wanted = isOn && RoutingController.get().isVehicleNavigation
        if (wanted == isListening) return
        isListening = wanted
        if (wanted) locationHelper.addListener(locationListener) else locationHelper.removeListener(locationListener)
    }

    private fun onLocation(location: Location) {
        // A preview is no drive. Nobody measured an estimated position either, but the car did drive there.
        if (locationHelper.isRouteSimulated || LocationUtils.isPreview(location)) return
        val meter = meter ?: TripMeter(System.currentTimeMillis()).also { meter = it }
        meter.onFix(
            atMs = location.elapsedRealtimeNanos / 1_000_000,
            lat = location.latitude,
            lon = location.longitude,
            speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
            accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else 0.0,
        )
        if (SystemClock.elapsedRealtime() - savedAtMs > SAVE_EVERY_MS) save()
    }

    private fun save() {
        savedAtMs = SystemClock.elapsedRealtime()
        meter?.finish()?.let { disk.execute { file.saveCurrent(it) } }
    }

    private fun finishTrip() {
        val trip = meter?.finish()
        meter = null
        if (trip != null) disk.execute { publish(file.add(trip)) }
    }
}

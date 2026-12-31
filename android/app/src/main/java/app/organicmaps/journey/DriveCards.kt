package app.organicmaps.journey

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.Distance
import app.scarpirates.journey.BorderWatch
import app.scarpirates.journey.StopsAhead
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** What the drive has to say now: a border was crossed, or there are car parks near the destination. */
@UiThread
object DriveCards {
    sealed interface Card {
        /** [region] is the map region the car is in. */
        data class Country(val name: String, val region: String) : Card
        data class Parking(val count: Int, val lat: Double, val lon: Double) : Card
    }

    fun interface Listener {
        fun onDriveCardChanged()
    }

    const val PARKING_RADIUS_M = 400.0
    private const val COUNTRY_SHOWN_MS = 30_000L
    private const val PARKING_SHOWN_MS = 25_000L
    private const val LOOK_EVERY_MS = 30_000L
    private const val DRIVING_MPS = 3f

    /** A drive that began closer than this needs no offer: the driver knows the place. */
    private const val FAR_M = 3_000.0

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val searches = Executors.newSingleThreadExecutor { Thread(it, "ParkingOffer") }
    private var border: BorderWatch? = null
    private var lookedAtMs = 0L

    /** The destination that was far away when last seen, as latitude and longitude. */
    private var farDestination: Pair<Double, Double>? = null

    var card: Card? = null
        private set

    /** The picture of the junction has the place of the card. */
    var isJunctionShown = false
        set(value) {
            if (field == value) return
            field = value
            notifyListeners()
        }

    @JvmStatic
    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun close() = show(null, 0)

    @VisibleForTesting
    internal fun show(card: Card?, forMs: Long) {
        handler.removeCallbacksAndMessages(null)
        this.card = card
        if (card != null) handler.postDelayed(::close, forMs)
        notifyListeners()
    }

    private fun notifyListeners() = listeners.forEach(Listener::onDriveCardChanged)

    /** Every measured position while the map is on the screen. */
    @JvmStatic
    fun onLocation(context: Context, location: Location) {
        if (RoutingController.get().isPreview) return
        val now = SystemClock.elapsedRealtime()
        if (location.speed < DRIVING_MPS || lookedAtMs != 0L && now - lookedAtMs < LOOK_EVERY_MS) return
        lookedAtMs = now
        onRegion(JourneySettings(context), MapManager.nativeFindCountry(location.latitude, location.longitude))
    }

    @VisibleForTesting
    internal fun onRegion(settings: JourneySettings, region: String?) {
        val watch = border ?: BorderWatch(settings.lastCountry).also { border = it }
        val entered = watch.onRegion(region)
        if (watch.current != settings.lastCountry) settings.lastCountry = watch.current
        if (entered != null && settings.hasCountryCard)
            show(Card.Country(MapManager.nativeGetName(entered) ?: entered, region!!), COUNTRY_SHOWN_MS)
    }

    /** To the end of the route, as the navigation told it last; null when there is none. */
    var remainingM: Double? = null
        private set

    /** With every position on a car route. */
    fun onRemaining(distance: Distance) {
        val routing = RoutingController.get()
        remainingM = if (routing.isNavigating) meters(distance) else null
        val end = routing.endPoint
        if (!routing.isVehicleNavigation || routing.isPreview || end == null) {
            farDestination = null
            return
        }
        val meters = meters(distance)
        if (meters > FAR_M) farDestination = end.lat to end.lon
        val destination = farDestination ?: return
        // A new destination nearby is not the one that was far away.
        if (meters > StopsAhead.PARKING_AHEAD_M || destination != end.lat to end.lon) return
        farDestination = null
        searches.execute {
            val count = try {
                StopsAhead.parkingsNear(end.lat, end.lon, PARKING_RADIUS_M).size
            } catch (_: RuntimeException) {
                0
            }
            if (count > 0) {
                handler.post {
                    if (routing.isVehicleNavigation) show(Card.Parking(count, end.lat, end.lon), PARKING_SHOWN_MS)
                }
            }
        }
    }

    fun meters(distance: Distance): Double = distance.mDistance * when (distance.mUnits) {
        Distance.Units.Meters -> 1.0
        Distance.Units.Kilometers -> 1000.0
        Distance.Units.Feet -> 0.3048
        Distance.Units.Miles -> 1609.344
    }
}

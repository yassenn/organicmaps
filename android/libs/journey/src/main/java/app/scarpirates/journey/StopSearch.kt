package app.scarpirates.journey

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.downloader.MapManager
import java.util.concurrent.Executors

/** A place to stop at, [distanceM] ahead or away from the destination. */
class FoundStop(val distanceM: Double, val stop: RouteStop)

/** Looks for stops off the main thread and answers on it, with nothing when the maps cannot be read just now. */
object StopSearch {
    fun interface Listener {
        fun onFound(stops: List<FoundStop>)
    }

    private const val MAX_OFF_ROUTE_M = 500.0
    private val main = Handler(Looper.getMainLooper())
    private val searches = Executors.newSingleThreadExecutor { Thread(it, "StopsAhead") }

    @JvmStatic
    fun ahead(location: Location?, listener: Listener) {
        val points = Framework.nativeGetRoutePolyline()
        if (location == null || points.size < 4) return listener.onFound(emptyList())
        val region = MapManager.nativeFindCountry(location.latitude, location.longitude)
        val remainingM = DriveCards.remainingM
        search(listener) {
            val route = RouteLine(points)
            val currentM =
                route.projectCar(location.latitude, location.longitude, MAX_OFF_ROUTE_M, remainingM)?.alongM ?: 0.0
            StopsAhead.find(route, currentM, StopsAhead.AHEAD_M, StopsAhead.isLeftHandTraffic(region))
                .map { FoundStop(it.alongM - currentM, it) }
        }
    }

    @JvmStatic
    fun parking(lat: Double, lon: Double, listener: Listener) = search(listener) {
        StopsAhead.parkingsNear(lat, lon, DriveCards.PARKING_RADIUS_M).map { place ->
            val metersAway = RouteLine(doubleArrayOf(lat, lon, place.lat, place.lon)).lengthM
            FoundStop(
                metersAway,
                RouteStop(
                    place.name, place.lat, place.lon, metersAway, setOf(Service.PARKING), isServiceArea = false,
                    isRestArea = false, isOtherSide = false, isClosedNow = place.isClosedNow,
                ),
            )
        }
    }

    private fun search(listener: Listener, find: () -> List<FoundStop>) {
        searches.execute {
            // A map that is just being replaced cannot be read: then there is nothing to show.
            val found = try {
                find()
            } catch (_: RuntimeException) {
                emptyList()
            }
            main.post { listener.onFound(found) }
        }
    }
}

/** What a stop is, in words and pictures. */
object StopText {
    /** The area, or each thing that is there. */
    fun kinds(stop: RouteStop): List<Int> = when {
        stop.isServiceArea -> listOf(R.string.scar_stop_service_area)
        stop.isRestArea -> listOf(R.string.scar_stop_rest_area)
        else -> stop.services.map(::nameOf)
    }

    @JvmStatic
    fun name(context: Context, stop: RouteStop): String =
        stop.name.ifEmpty { kinds(stop).firstOrNull()?.let(context::getString).orEmpty() }

    /** What the name does not say. */
    @JvmStatic
    fun notes(context: Context, stop: RouteStop): String {
        val notes = kinds(stop).drop(if (stop.name.isEmpty()) 1 else 0) + listOfNotNull(
            R.string.scar_stop_other_side.takeIf { stop.isOtherSide },
            R.string.scar_stop_closed.takeIf { stop.isClosedNow },
        )
        return notes.joinToString(", ") { context.getString(it) }
    }

    @StringRes
    fun nameOf(service: Service) = when (service) {
        Service.FUEL -> R.string.scar_stops_fuel
        Service.CHARGING -> R.string.scar_stop_charging
        Service.RESTAURANT -> R.string.scar_stop_restaurant
        Service.FAST_FOOD -> R.string.scar_stop_fast_food
        Service.CAFE -> R.string.scar_stop_cafe
        Service.PARKING -> R.string.scar_stops_parking
    }

    @JvmStatic
    @DrawableRes
    fun iconOf(service: Service) = when (service) {
        Service.FUEL -> R.drawable.ic_scar_fuel
        Service.CHARGING -> R.drawable.ic_scar_charging
        Service.RESTAURANT -> R.drawable.ic_scar_restaurant
        Service.FAST_FOOD -> R.drawable.ic_scar_fast_food
        Service.CAFE -> R.drawable.ic_scar_cafe
        Service.PARKING -> R.drawable.ic_scar_parking_p
    }
}

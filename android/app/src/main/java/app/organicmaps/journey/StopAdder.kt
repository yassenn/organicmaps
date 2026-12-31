package app.organicmaps.journey

import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.organicmaps.sdk.routing.RouteMarkType
import app.organicmaps.sdk.routing.RoutingController

/** Adds a stop while driving with one tap: once the new route is there the drive goes on by itself. */
@UiThread
object StopAdder {
    /** A route that takes longer is shown as a plan: the driver may be doing something else by then. */
    private const val WAIT_MS = 60_000L
    private var addedAtMs = 0L

    /** The plan with the new stop: any other one is the driver's to start. */
    private var plan = emptyList<Pair<Double, Double>>()

    fun add(name: String, kind: String, lat: Double, lon: Double) {
        val routing = RoutingController.get()
        val wasNavigating = routing.isNavigating && !routing.isPreview
        routing.addStop(MapObject.createMapObject(MapObject.POI, name.ifEmpty { kind }, kind, lat, lon))
        // With too many stops nothing was added and the drive just goes on.
        if (wasNavigating && !routing.isNavigating) expect() else forget()
    }

    @VisibleForTesting
    internal fun expect() {
        addedAtMs = SystemClock.elapsedRealtime()
        plan = points()
    }

    /** The plan was closed, or there is no such route. */
    @JvmStatic
    fun forget() {
        addedAtMs = 0L
        plan = emptyList()
    }

    /** @return whether the drive is to go on now, once for each stop. */
    @JvmStatic
    fun takeResume(): Boolean {
        val isDue = addedAtMs != 0L && SystemClock.elapsedRealtime() - addedAtMs < WAIT_MS && plan == points()
        forget()
        return isDue
    }

    /** Without the start: that is the car, and it moves. */
    private fun points() = Framework.nativeGetRoutePoints().orEmpty()
        .filter { it.mPointType != RouteMarkType.Start }.map { it.mLat to it.mLon }
}

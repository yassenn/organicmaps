package app.scarpirates.fuel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.organicmaps.sdk.routing.RouteMarkType
import app.organicmaps.sdk.routing.RoutingController

/** Puts a station into the route. Main thread only. */
object FuelStops {
  enum class Outcome {
    /** Added as a stop; guidance carries on once the new route is ready. */
    STOP_ADDED,

    /** Added as a stop to the route being planned. */
    STOP_ADDED_PLANNING,

    /** There was no route: a new one to the station is being planned. */
    ROUTE_STARTED,
    FAILED,
  }

  private val main = Handler(Looper.getMainLooper())
  private const val POLL_MS = 500L
  private const val MAX_POLLS = 180 // 90 s: a long rebuild on a slow phone
  private const val PENDING_MS = 60_000L

  private class Pending(val name: String, val lat: Double, val lon: Double, val atElapsedMs: Long)

  private var pending: Pending? = null

  /**
   * Phone: remember the place and let the map screen route to it when it is back in front.
   * While another page covers the map, the map screen is detached from the router, and a stop
   * added then would never be built.
   */
  @JvmStatic
  fun request(name: String, lat: Double, lon: Double) {
    pending = Pending(name, lat, lon, SystemClock.elapsedRealtime())
  }

  /** Called when a screen other than the fuel pages has resumed. */
  @JvmStatic
  fun runPending(context: Context) {
    val wanted = pending ?: return
    pending = null
    // A request the driver walked away from is not sprung on them later.
    if (SystemClock.elapsedRealtime() - wanted.atElapsedMs > PENDING_MS) return
    val outcome = go(wanted.name, wanted.lat, wanted.lon)
    try {
      Toast.makeText(context.applicationContext, message(outcome), Toast.LENGTH_LONG).show()
    } catch (_: RuntimeException) {
    }
  }

  @JvmStatic
  fun message(outcome: Outcome): Int = when (outcome) {
    Outcome.STOP_ADDED -> R.string.fuel_stop_added
    Outcome.STOP_ADDED_PLANNING -> R.string.fuel_stop_added_planning
    Outcome.ROUTE_STARTED -> R.string.fuel_route_started
    Outcome.FAILED -> R.string.fuel_stop_failed
  }

  @JvmStatic
  fun go(name: String, lat: Double, lon: Double): Outcome = try {
    val place = MapObject.createMapObject(MapObject.POI, name, "", lat, lon)
    val controller = RoutingController.get()
    when {
      controller.isNavigating -> {
        // Adding a stop drops guidance back to planning; pick it up again when the route is built.
        controller.addStop(place)
        if (controller.isPlanning) {
          resumeGuidance(0, lat, lon, undoOnFailure = true)
          Outcome.STOP_ADDED
        } else {
          // Refused (the route has no room for another stop): guidance was never interrupted.
          Outcome.FAILED
        }
      }
      controller.isPlanning -> {
        controller.addStop(place)
        Outcome.STOP_ADDED_PLANNING
      }
      else -> {
        val start = FuelCenter.locationHelper()?.myPosition
        if (start == null) Outcome.FAILED
        else {
          controller.prepare(start, place)
          Outcome.ROUTE_STARTED
        }
      }
    }
  } catch (_: RuntimeException) {
    Outcome.FAILED
  }

  /**
   * Waits for the rebuilt route and starts guidance again. If the route with the new stop cannot
   * be built (no map there, no road to it) or takes too long, the stop is taken out again and the
   * old route rebuilt, so a failed detour never leaves the driver without guidance.
   */
  private fun resumeGuidance(attempt: Int, lat: Double, lon: Double, undoOnFailure: Boolean) {
    main.postDelayed({
      try {
        val controller = RoutingController.get()
        val failed = controller.buildState == RoutingController.BuildState.ERROR || attempt >= MAX_POLLS
        when {
          // Already guiding again, or the driver left planning: nothing to do.
          controller.isNavigating || !controller.isPlanning -> Unit
          controller.buildState == RoutingController.BuildState.BUILT -> controller.start()
          failed && undoOnFailure -> undoStop(controller, lat, lon)
          failed -> Unit
          else -> resumeGuidance(attempt + 1, lat, lon, undoOnFailure)
        }
      } catch (_: RuntimeException) {
      }
    }, POLL_MS)
  }

  private fun undoStop(controller: RoutingController, lat: Double, lon: Double) {
    val points = Framework.nativeGetRoutePoints() ?: return
    val stop = points.firstOrNull {
      it.mPointType == RouteMarkType.Intermediate && FuelGeo.distanceM(it.mLat, it.mLon, lat, lon) < SAME_POINT_M
    } ?: return
    Framework.nativeRemoveRoutePoint(RouteMarkType.Intermediate, stop.mIntermediateIndex)
    controller.launchPlanning()
    resumeGuidance(0, lat, lon, undoOnFailure = false)
    FuelCenter.context()?.let { Toast.makeText(it, R.string.fuel_stop_failed, Toast.LENGTH_LONG).show() }
  }

  private const val SAME_POINT_M = 30.0
}

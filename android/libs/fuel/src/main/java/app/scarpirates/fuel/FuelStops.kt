package app.scarpirates.fuel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import app.organicmaps.sdk.bookmarks.data.MapObject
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
        if (controller.isPlanning) resumeGuidance(0)
        Outcome.STOP_ADDED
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

  private fun resumeGuidance(attempt: Int) {
    main.postDelayed({
      try {
        val controller = RoutingController.get()
        when {
          // Already guiding again, or the driver left planning: nothing to do.
          controller.isNavigating || !controller.isPlanning -> Unit
          controller.buildState == RoutingController.BuildState.BUILT -> controller.start()
          controller.buildState == RoutingController.BuildState.ERROR -> Unit
          attempt < MAX_POLLS -> resumeGuidance(attempt + 1)
        }
      } catch (_: RuntimeException) {
      }
    }, POLL_MS)
  }
}

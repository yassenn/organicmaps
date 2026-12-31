package app.scarpirates.hazards

import java.util.concurrent.CopyOnWriteArraySet

/** The hazards the map layer has just drawn for the active route, and that route. Main thread. */
object RouteHazards {
  /** [route] is `[lat, lon, ...]`, of at least two points. */
  class Snapshot(@JvmField val route: DoubleArray, @JvmField val hazards: List<Hazard>)

  fun interface Listener {
    fun onRouteHazards(snapshot: Snapshot?)
  }

  private val listeners = CopyOnWriteArraySet<Listener>()

  /** Null while there is no route. */
  @JvmStatic
  var current: Snapshot? = null
    private set

  @JvmStatic
  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  @JvmStatic
  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  @JvmStatic
  fun publish(route: DoubleArray, hazards: List<Hazard>) {
    if (route.size < 4 && current == null) return
    current = if (route.size < 4) null else Snapshot(route, hazards)
    listeners.forEach { it.onRouteHazards(current) }
  }
}

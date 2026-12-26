package app.scarpirates.hazards

import kotlin.math.abs

/**
 * How far along the route the driver is. On a trip out and back over the same road the position
 * alone fits both ways: the way he travels and where he was before tell which one he is on. Fed
 * with every fix; not thread-safe.
 */
internal class RouteProgress {
  private var path: RoutePath? = null
  private var last: HazardFix? = null
  private var atM: Double? = null
  private var furthestM = 0.0

  /** The pass of each zone the driver was given last, by id. */
  private val passes = HashMap<String, Int>()

  fun reset() {
    path = null
    last = null
    atM = null
    passes.clear()
  }

  /** Metres along [route] at [fix]; null until it can be told. Off the route: where he was last. */
  fun update(route: RoutePath, fix: HazardFix): Double? {
    if (route !== path) {
      path = route
      atM = null
      passes.clear()
    }
    val before = last
    last = fix
    val moved = if (before == null) 0.0 else WatchedZone.meters(before.lat, before.lon, fix.lat, fix.lon)
    val bearing = fix.headingDeg
      ?: if (before != null && moved >= MIN_BEARING_M) WatchedZone.project(before.lat, before.lon, fix.lat, fix.lon, fix.lat, fix.lon).bearingDeg else null
    val places = route.placesNear(fix.lat, fix.lon)
    if (places.isEmpty()) return atM
    fun against(p: WatchedZone.Projection) = bearing != null && HazardRouteFilter.headingDeltaDeg(bearing, p.bearingDeg) > 90.0

    // Going on from the last place, unless the route is clearly nearer elsewhere (a part skipped).
    // Falling back behind it for long means the place was wrong: look again.
    val at = atM
    val nearest = places.minOf { it.distanceM }
    val next = if (at == null) null else places
      .filter { it.alongM in furthestM - SLIP_M..at + 3 * moved + SLIP_M && it.distanceM <= nearest + BESIDE_M }
      .minByOrNull { it.distanceM + 0.1 * abs(it.alongM - at - moved) + if (against(it)) 100.0 else 0.0 }
    if (next != null) {
      atM = next.alongM
      furthestM = maxOf(furthestM, next.alongM)
      return atM
    }
    if (bearing == null && places.maxOf { it.alongM } - places.minOf { it.alongM } > SEVERAL_M) return atM
    val found = places.minByOrNull { it.distanceM + if (against(it)) 1_000.0 else 0.0 }!!
    furthestM = found.alongM
    atM = found.alongM
    return atM
  }

  /** Notes that [zone] is given to the driver as its pass number [pass]; true when that is a new pass. */
  fun startsPass(zone: String, pass: Int): Boolean {
    val before = passes.put(zone, pass)
    return before != null && pass > before
  }

  private companion object {
    const val MIN_BEARING_M = 5.0
    const val SLIP_M = 300.0
    /** Two carriageways' distance and a GPS error. */
    const val BESIDE_M = 60.0
    /** The route comes by here more than once. */
    const val SEVERAL_M = 1_000.0
  }
}

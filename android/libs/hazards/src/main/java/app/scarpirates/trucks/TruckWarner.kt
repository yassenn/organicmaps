package app.scarpirates.trucks

import app.scarpirates.hazards.WatchedZone
import kotlin.math.roundToInt

/** Limits this truck exceeds that lie just ahead (or began here). [distanceM]: metres to the first, 0 = here. */
data class TruckWarning(val spots: List<TruckSpot>, val distanceM: Int) {
  /** The same limits at the same places, on whatever route. */
  fun isAbout(places: List<Any>?): Boolean = places == this.places
  val places: List<Any> get() = spots.map { it.key() }
}

/** The limit and its place to about 100 m: found on another route it starts at the same point or near it. */
private fun TruckSpot.key(): List<Any> = listOf(limit, (lat * 1_000).roundToInt(), (lon * 1_000).roundToInt())

/**
 * Decides from the driver's place on the route which limits to show and when to say them: once
 * early, while there is time to choose another road, and once shortly before. Bridges without a
 * recorded height are never announced. Not thread-safe.
 */
internal class TruckWarner {
  /** What was said, by limit and place: a new route over the same road does not repeat it. */
  private val said = HashMap<List<Any>, Int>()

  private var report: TruckReport? = null

  /** Limits the driver was already told of on the road he is on. */
  private var under = emptySet<TruckLimit>()
  private var underAt: Pair<Double, Double>? = null

  /** Spots of [report] that need no word: a new route began on their road, or they lie far behind. */
  private val done = HashSet<TruckSpot>()

  /** The warning to show now, if any. */
  var current: TruckWarning? = null
    private set

  fun reset() {
    said.clear()
    done.clear()
    report = null
    under = emptySet()
    underAt = null
    current = null
  }

  /** The driver has left the route or his place on it is not known. */
  fun hide() {
    current = null
  }

  /**
   * Updates [current] for a driver [alongM] metres along the route. Returns what to say now, if
   * anything; it counts as said once [markSaid] is called with it. [at]: the driver's latitude and longitude.
   */
  fun onProgress(
    report: TruckReport, alongM: Double, speedMps: Double?, distanceFactor: Double = 1.0, at: Pair<Double, Double>? = null,
  ): TruckWarning? {
    if (report !== this.report) {
      this.report = report
      done.clear()
      // A new route from the middle of a restricted road: its limit begins where the route does.
      val before = underAt
      val isSameRoad = at == null || before == null || WatchedZone.meters(before.first, before.second, at.first, at.second) <= SAME_ROAD_M
      if (isSameRoad) for (s in report.limits) if (s.limit in under && s.startM <= alongM + TOGETHER_M && s.endM > alongM) done.add(s)
    }
    // On the way back it is news again.
    for (s in report.limits) if (alongM - s.endM > FORGOTTEN_M && done.add(s)) said.remove(s.key())
    under = report.limits.filter { it.startM <= alongM && alongM <= it.endM && (it in done || it.key() in said) }.mapTo(HashSet()) { it.limit }
    underAt = at
    val speed = speedMps ?: 0.0
    val early = (speed * EARLY_S).coerceIn(EARLY_MIN_M, EARLY_MAX_M) * distanceFactor
    val late = (speed * LATE_S).coerceIn(LATE_MIN_M, LATE_MAX_M)
    // A long restricted road is shown where it begins, not all along it. What lies just behind the
    // first limit is told with it.
    val near = report.limits.filter { s ->
      s.startM - alongM <= early + TOGETHER_M && s !in done && (alongM <= s.startM + PASSED_M || (alongM < s.endM && s.key() !in said))
    }
    current = if (near.any { it.startM - alongM <= early }) warning(near, alongM) else null
    fun stage(s: TruckSpot) = if (s.startM - alongM <= late) 2 else 1
    fun isLeftToSay(s: TruckSpot, stage: Int) = (said[s.key()] ?: 0).let { it == 0 || (it < stage && alongM < s.startM) }
    val first = near.filter { it.startM - alongM <= early && isLeftToSay(it, stage(it)) }.minByOrNull { it.startM } ?: return null
    return warning(near.filter { it.startM >= first.startM && isLeftToSay(it, stage(first)) }, alongM)
  }

  fun markSaid(warning: TruckWarning, speedMps: Double?) {
    val late = ((speedMps ?: 0.0) * LATE_S).coerceIn(LATE_MIN_M, LATE_MAX_M)
    val stage = if (warning.distanceM <= late) 2 else 1
    for (s in warning.spots) said[s.key()] = maxOf(stage, said[s.key()] ?: 0)
  }

  /** [warning] was cut off: it is to be said again if it still lies ahead. */
  fun markUnsaid(warning: TruckWarning) {
    for (s in warning.spots) said.remove(s.key())
  }

  /** The first spot and those met at about the same place: one message. */
  private fun warning(spots: List<TruckSpot>, alongM: Double): TruckWarning? {
    val first = spots.minByOrNull { it.startM } ?: return null
    val together = spots.filter { maxOf(it.startM, alongM) - maxOf(first.startM, alongM) <= TOGETHER_M }.take(MAX_TOGETHER)
    return TruckWarning(together, maxOf(0.0, first.startM - alongM).roundToInt())
  }

  private companion object {
    const val EARLY_S = 45.0
    const val EARLY_MIN_M = 600.0
    const val EARLY_MAX_M = 1_500.0
    const val LATE_S = 12.0
    const val LATE_MIN_M = 150.0
    const val LATE_MAX_M = 400.0
    const val PASSED_M = 30.0
    const val TOGETHER_M = 100.0
    const val MAX_TOGETHER = 3
    const val FORGOTTEN_M = 1_000.0
    const val SAME_ROAD_M = 300.0
  }
}

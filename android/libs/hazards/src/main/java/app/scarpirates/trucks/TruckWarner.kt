package app.scarpirates.trucks

import kotlin.math.roundToInt

/** Limits this truck exceeds that lie just ahead (or began here). [distanceM]: metres to the first, 0 = here. */
data class TruckWarning(val spots: List<TruckSpot>, val distanceM: Int)

/**
 * Decides from the driver's place on the route which limits to show and when to say them: once
 * early, while there is time to choose another road, and once shortly before. Bridges without a
 * recorded height are never announced. Not thread-safe.
 */
internal class TruckWarner {
  /** What was said, by limit and place: a new route over the same road does not repeat it. */
  private val said = HashMap<List<Any>, Int>()

  /** The warning to show now, if any. */
  var current: TruckWarning? = null
    private set

  fun reset() {
    said.clear()
    current = null
  }

  /** The driver has left the route or his place on it is not known. */
  fun hide() {
    current = null
  }

  /**
   * Updates [current] for a driver [alongM] metres along the route. Returns what to say now, if
   * anything; it counts as said once [markSaid] is called with it.
   */
  fun onProgress(report: TruckReport, alongM: Double, speedMps: Double?, distanceFactor: Double = 1.0): TruckWarning? {
    val speed = speedMps ?: 0.0
    val early = (speed * EARLY_S).coerceIn(EARLY_MIN_M, EARLY_MAX_M) * distanceFactor
    val late = (speed * LATE_S).coerceIn(LATE_MIN_M, LATE_MAX_M)
    // A long restricted road is shown where it begins, not all along it. What lies just behind the
    // first limit is told with it.
    val near = report.limits.filter { s ->
      s.startM - alongM <= early + TOGETHER_M && (alongM <= s.startM + PASSED_M || (alongM < s.endM && s.key() !in said))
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

  /** The first spot and those met at about the same place: one message. */
  private fun warning(spots: List<TruckSpot>, alongM: Double): TruckWarning? {
    val first = spots.minByOrNull { it.startM } ?: return null
    val together = spots.filter { maxOf(it.startM, alongM) - maxOf(first.startM, alongM) <= TOGETHER_M }.take(MAX_TOGETHER)
    return TruckWarning(together, maxOf(0.0, first.startM - alongM).roundToInt())
  }

  /** About 100 m: the same limit found on another route starts at the same point or near it. */
  private fun TruckSpot.key(): List<Any> = listOf(limit, (lat * 1_000).roundToInt(), (lon * 1_000).roundToInt())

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
  }
}

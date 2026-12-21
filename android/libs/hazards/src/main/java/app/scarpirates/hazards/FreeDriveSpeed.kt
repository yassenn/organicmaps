package app.scarpirates.hazards

/**
 * Free-drive speedometer and overspeed warning (no active route; navigation has its own).
 *
 * Feed it every location fix. The panel appears once the car moves faster than [showKmh] and
 * stays down to [hideKmh], so it does not flicker at traffic lights. Overspeed means more than
 * [toleranceKmh] over a known limit. [State.warnNow] is true once per episode: an episode ends
 * when the speed comes back down to the limit, or when the limit changes.
 */
class FreeDriveSpeed @JvmOverloads constructor(
  private val toleranceKmh: Double = 5.0,
  private val showKmh: Double = 10.0,
  private val hideKmh: Double = 5.0,
) {
  data class State(
    val showPanel: Boolean,
    /** The known limit in m/s, or null when unknown or the road has none. */
    val limitMps: Double?,
    val overspeed: Boolean,
    /** Play the warning sound now. */
    val warnNow: Boolean,
  )

  private var shown = false
  private var warnedLimitMps: Double? = null

  /**
   * @param speedMps GPS speed.
   * @param limitMps road limit: positive m/s, 0 when the road has none, negative when unknown.
   */
  fun update(speedMps: Double, limitMps: Double, navigating: Boolean): State {
    val speedKmh = speedMps * MPS_TO_KMH
    shown = !navigating && if (shown) speedKmh >= hideKmh else speedKmh >= showKmh
    val limit = limitMps.takeIf { it > 0 }
    if (!shown || limit == null) {
      warnedLimitMps = null
      return State(shown, if (shown) limit else null, overspeed = false, warnNow = false)
    }

    val limitKmh = limit * MPS_TO_KMH
    if (speedKmh <= limitKmh || warnedLimitMps != limit) warnedLimitMps = null
    val overspeed = speedKmh > limitKmh + toleranceKmh
    val warnNow = overspeed && warnedLimitMps == null
    if (warnNow) warnedLimitMps = limit
    return State(showPanel = true, limitMps = limit, overspeed = overspeed, warnNow = warnNow)
  }

  private companion object {
    const val MPS_TO_KMH = 3.6
  }
}

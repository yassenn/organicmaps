package app.scarpirates.fuel

/** What is known about the tank right now. Any value may be missing. */
data class FuelReading(
  /** 0..100, fuel or (for an electric car) battery. */
  val percent: Double? = null,
  val rangeKm: Double? = null,
  /** The car's own low-energy flag. */
  val lowFlag: Boolean? = null,
  /** True when worked out from the manual tank settings instead of sent by the car. */
  val estimated: Boolean = false,
) {
  val hasData: Boolean get() = percent != null || rangeKm != null || lowFlag != null
}

enum class FuelLevel { OK, LOW, CRITICAL }

/** Warning limits. The critical level is half of each limit; re-arming needs a clear margin. */
class LowFuelLimits(val warnPercent: Double = DEFAULT_PERCENT, val warnRangeKm: Double = DEFAULT_RANGE_KM) {
  val criticalPercent: Double get() = warnPercent / 2
  val criticalRangeKm: Double get() = warnRangeKm / 2
  val clearPercent: Double get() = warnPercent + CLEAR_PERCENT_MARGIN
  val clearRangeKm: Double get() = warnRangeKm + CLEAR_RANGE_MARGIN_KM

  companion object {
    const val DEFAULT_PERCENT = 20.0
    const val DEFAULT_RANGE_KM = 80.0
    const val CLEAR_PERCENT_MARGIN = 5.0
    const val CLEAR_RANGE_MARGIN_KM = 20.0
  }
}

/**
 * Decides when to warn: once when the fuel drops to the warning limit, once more at the critical
 * level, and not again until the tank has clearly been refilled (hysteresis), so a gauge that
 * wobbles around 20 % does not nag.
 *
 * Low means: the car's low flag is on, or percent at or below the limit, or range at or below
 * the limit. Missing values are simply not used; with no value at all nothing changes.
 */
class LowFuelMonitor(initial: FuelLevel = FuelLevel.OK) {
  var level: FuelLevel = initial
    private set

  /** Returns the level to announce now, or null when there is nothing new to say. */
  fun update(reading: FuelReading, limits: LowFuelLimits): FuelLevel? {
    val percent = reading.percent?.takeIf { it.isFinite() && it >= 0.0 && it <= 100.0 }
    val range = reading.rangeKm?.takeIf { it.isFinite() && it >= 0.0 }
    val flag = reading.lowFlag
    if (percent == null && range == null && flag == null) return null

    val critical = (percent != null && percent <= limits.criticalPercent) ||
      (range != null && range <= limits.criticalRangeKm)
    val low = critical || flag == true ||
      (percent != null && percent <= limits.warnPercent) || (range != null && range <= limits.warnRangeKm)
    // Clear only on positive evidence: every value we have must be comfortably above its limit.
    val clear = flag != true &&
      (percent == null || percent >= limits.clearPercent) && (range == null || range >= limits.clearRangeKm) &&
      (percent != null || range != null || flag == false)

    return when (level) {
      FuelLevel.OK -> when {
        critical -> announce(FuelLevel.CRITICAL)
        low -> announce(FuelLevel.LOW)
        else -> null
      }
      FuelLevel.LOW -> when {
        critical -> announce(FuelLevel.CRITICAL)
        clear -> rearm()
        else -> null
      }
      FuelLevel.CRITICAL -> if (clear) rearm() else null
    }
  }

  fun reset() {
    level = FuelLevel.OK
  }

  private fun announce(next: FuelLevel): FuelLevel {
    level = next
    return next
  }

  private fun rearm(): FuelLevel? {
    level = FuelLevel.OK
    return null
  }
}

/**
 * Manual tank for cars that send no fuel level: the driver gives tank size, consumption and the
 * level (or taps "Filled up"); the app subtracts what the distance driven since then has burnt.
 * It is an estimate and every screen labels it so.
 */
class ManualTank(
  val tankLitres: Double,
  val consumptionLPer100: Double,
  /** Litres in the tank when the level was last set. */
  val levelLitres: Double,
  /** Distance driven since the level was set. */
  val kmSinceSet: Double,
) {
  val isValid: Boolean
    get() = tankLitres.isFinite() && tankLitres > 0.0 && consumptionLPer100.isFinite() && consumptionLPer100 > 0.0 &&
      levelLitres.isFinite() && levelLitres >= 0.0 && kmSinceSet.isFinite() && kmSinceSet >= 0.0

  fun litresLeft(): Double =
    (Math.min(levelLitres, tankLitres) - kmSinceSet * consumptionLPer100 / 100.0).coerceAtLeast(0.0)

  /** Null when the settings make no sense: no estimate is better than a wrong one. */
  fun estimate(): FuelReading? {
    if (!isValid) return null
    val litres = litresLeft()
    return FuelReading(
      percent = (litres / tankLitres * 100.0).coerceIn(0.0, 100.0),
      rangeKm = litres / consumptionLPer100 * 100.0,
      lowFlag = null,
      estimated = true,
    )
  }
}

/**
 * Distance driven, from location fixes. GPS jitter while parked is ignored (a fix must move
 * [STEP_M] away from the last counted point); a jump no car can make is dropped; after a long gap
 * the straight line is counted, which can only under-count.
 */
class TripMeter {
  private var hasAnchor = false
  private var anchorLat = 0.0
  private var anchorLon = 0.0
  private var anchorTimeMs = 0L

  /** Returns the kilometres to add for this fix (often 0). */
  fun onFix(lat: Double, lon: Double, timeMs: Long, accuracyM: Float? = null): Double {
    if (!lat.isFinite() || !lon.isFinite()) return 0.0
    if (accuracyM != null && accuracyM > MAX_ACCURACY_M) return 0.0
    if (!hasAnchor) {
      setAnchor(lat, lon, timeMs)
      return 0.0
    }
    val metres = FuelGeo.distanceM(anchorLat, anchorLon, lat, lon)
    if (metres < STEP_M) return 0.0
    val seconds = (timeMs - anchorTimeMs) / 1000.0
    setAnchor(lat, lon, timeMs)
    // Faster than any car (or time going backwards): a bad fix or a ferry, do not count it.
    if (seconds <= 0.0 || metres / seconds > MAX_SPEED_MPS) return 0.0
    return metres / 1000.0
  }

  fun reset() {
    hasAnchor = false
  }

  private fun setAnchor(lat: Double, lon: Double, timeMs: Long) {
    hasAnchor = true
    anchorLat = lat
    anchorLon = lon
    anchorTimeMs = timeMs
  }

  companion object {
    const val STEP_M = 25.0
    const val MAX_ACCURACY_M = 100f
    const val MAX_SPEED_MPS = 70.0 // 252 km/h
  }
}

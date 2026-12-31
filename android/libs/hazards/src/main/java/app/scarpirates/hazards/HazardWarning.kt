package app.scarpirates.hazards

/** What a screen shows about the warning that applies now. Equal values look the same on screen. */
data class HazardWarning @JvmOverloads constructor(
  val type: HazardType,
  /** Rounded, so the text does not change on every fix; 0 for a zone, which shows [zoneKm] instead. */
  val distanceM: Int,
  /** Kilometres of zone still to drive; null when this is not a zone. */
  val zoneKm: Int?,
  /** Limit of the road being driven, m/s; null when it is unknown or there is none. */
  val speedLimitMps: Double?,
  /** A zone whose own place is a best estimate only ([Hazard.approxM]). */
  val isApproximate: Boolean = false,
  /** Which country's sign to show. */
  val isMoroccan: Boolean = false,
  /** [Hazard.isOnMotorway]. */
  val isOnMotorway: Boolean = false,
) {
  companion object {
    private const val STEP_M = 50
    /** More than half a step, so a car standing between two steps does not flip the text. */
    private const val KEEP_M = 35.0
    private const val KEEP_KM = 0.6

    /** [shown] is what the screen shows now. */
    fun of(alert: HazardAlert, speedLimitMps: Double?, shown: HazardWarning? = null): HazardWarning {
      val leftKm = (alert.zoneLengthM ?: 0.0) / 1000
      val shownKm = shown?.zoneKm
      val zoneKm = if (alert.zoneKm != null && shownKm != null && Math.abs(leftKm - shownKm) < KEEP_KM) shownKm else alert.zoneKm
      val distanceM = when {
        zoneKm != null -> 0
        shown != null && shown.zoneKm == null && Math.abs(alert.distanceM - shown.distanceM) < KEEP_M -> shown.distanceM
        else -> maxOf(1, Math.round(alert.distanceM / STEP_M).toInt()) * STEP_M
      }
      return HazardWarning(
        WatchedZone.shownType(alert.hazard),
        distanceM,
        zoneKm,
        speedLimitMps,
        alert.hazard.isApproximate,
        HazardSigns.isMoroccan(alert.hazard.lat, alert.hazard.lon),
        alert.hazard.isOnMotorway,
      )
    }
  }
}

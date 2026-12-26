package app.scarpirates.hazards

/** What a screen shows about the warning that applies now. Equal values look the same on screen. */
data class HazardWarning(
  val type: HazardType,
  /** Rounded, so the text does not change on every fix; 0 for a zone, which shows [zoneKm] instead. */
  val distanceM: Int,
  /** Kilometres of zone still to drive; null when this is not a zone. */
  val zoneKm: Int?,
  /** Limit of the road being driven, m/s; null when it is unknown or there is none. */
  val speedLimitMps: Double?,
) {
  companion object {
    private const val STEP_M = 50

    fun of(alert: HazardAlert, speedLimitMps: Double?): HazardWarning {
      val zoneKm = alert.zoneKm
      val steps = maxOf(1, Math.round(alert.distanceM / STEP_M).toInt())
      return HazardWarning(alert.hazard.type, if (zoneKm != null) 0 else steps * STEP_M, zoneKm, speedLimitMps)
    }
  }
}

package app.scarpirates.hazards

import androidx.annotation.DrawableRes

/**
 * The real road sign for each hazard type, the same picture on the map, the cards, the lists and the car
 * screen. The drawings come from tools/python/scar_road_signs.py. Exhaustive `when`: a new HazardType does
 * not compile until it has its sign.
 */
object HazardSigns {
  @JvmStatic
  @DrawableRes
  fun of(type: HazardType, isMoroccan: Boolean): Int = when (type) {
    HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA ->
      if (isMoroccan) R.drawable.scar_sign_radar_ma else R.drawable.scar_sign_radar_es
    HazardType.POSSIBLE_RADAR ->
      if (isMoroccan) R.drawable.scar_sign_possible_radar_ma else R.drawable.scar_sign_possible_radar_es
    HazardType.RED_LIGHT_CAMERA -> R.drawable.scar_sign_red_light_camera
    HazardType.POLICE -> R.drawable.scar_sign_police
    HazardType.ACCIDENT -> R.drawable.scar_sign_accident
    HazardType.HAZARD -> R.drawable.scar_sign_hazard
    HazardType.TRAFFIC_JAM -> R.drawable.scar_sign_traffic_jam
    HazardType.ROADWORKS -> R.drawable.scar_sign_roadworks
    HazardType.CLOSURE -> R.drawable.scar_sign_closure
    HazardType.WEATHER -> R.drawable.scar_sign_weather
    HazardType.OBSTACLE -> R.drawable.scar_sign_obstacle
    HazardType.DANGER_ZONE -> R.drawable.scar_sign_danger_zone
    HazardType.SURVEILLANCE_CAMERA -> R.drawable.scar_sign_surveillance
  }

  /** The sign for [hazard] as the map shows it. */
  @JvmStatic
  @DrawableRes
  fun of(hazard: Hazard): Int {
    val type = if (isWatchedStretch(hazard)) HazardType.POSSIBLE_RADAR else WatchedZone.shownType(hazard)
    return of(type, isMoroccan(hazard.lat, hazard.lon), hazard.isOnMotorway)
  }

  /** The sign for [warning]. */
  @JvmStatic
  @DrawableRes
  fun of(warning: HazardWarning): Int {
    val isStretch = warning.type == HazardType.MOBILE_CAMERA && warning.zoneKm != null
    return of(if (isStretch) HazardType.POSSIBLE_RADAR else warning.type, warning.isMoroccan, warning.isOnMotorway)
  }

  private fun of(type: HazardType, isMoroccan: Boolean, isOnMotorway: Boolean): Int =
    if (isOnMotorway && type == HazardType.FIXED_CAMERA && !isMoroccan) R.drawable.scar_sign_radar_es_motorway
    else of(type, isMoroccan)

  /** A stretch watched by mobile radar, helicopter or drone has the orange sign, not the one of a radar at a known place. */
  @JvmStatic
  fun isWatchedStretch(hazard: Hazard): Boolean = hazard.type == HazardType.MOBILE_CAMERA && WatchedZone.isZone(hazard)

  /**
   * Whether the signs there are Moroccan. Rough borders are enough to choose a picture: Ceuta, Melilla and
   * the Canary Islands are Spain. The same borders are in libs/map/road_sign_country.hpp for the map.
   */
  @JvmStatic
  fun isMoroccan(lat: Double, lon: Double): Boolean {
    if (lat < 20.7 || lat > 35.93 || lon < -17.2 || lon > (if (lat > 33.0) -1.7 else -1.0)) return false
    val isCeuta = lat > 35.86 && lon > -5.39 && lon < -5.27
    val isMelilla = lat > 35.26 && lat < 35.33 && lon > -2.98 && lon < -2.92
    val isCanaries = lat > 27.55 && lon < -13.35
    return !isCeuta && !isMelilla && !isCanaries
  }
}

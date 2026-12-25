package app.organicmaps.hazards

import androidx.annotation.DrawableRes
import app.organicmaps.R
import app.scarpirates.hazards.HazardType

/**
 * The picture for each hazard type, in one place for the report sheet and the legend. Red-light
 * cameras use the camera glyph until they get a glyph of their own (never the traffic-jam one).
 * Exhaustive `when`: a new HazardType does not compile until it has its icons.
 */
object HazardIcons {
  /** Plain glyph used in the report sheet rows. */
  @JvmStatic
  @DrawableRes
  fun report(type: HazardType): Int = when (type) {
    HazardType.FIXED_CAMERA -> R.drawable.ic_scar_type_fixed_camera
    HazardType.MOBILE_CAMERA -> R.drawable.ic_scar_type_mobile_camera
    HazardType.POLICE -> R.drawable.ic_scar_type_police
    HazardType.ACCIDENT -> R.drawable.ic_scar_type_accident
    HazardType.HAZARD -> R.drawable.ic_scar_type_hazard
    HazardType.TRAFFIC_JAM -> R.drawable.ic_scar_type_traffic_jam
    HazardType.RED_LIGHT_CAMERA -> R.drawable.ic_scar_type_fixed_camera
    HazardType.ROADWORKS -> R.drawable.ic_scar_type_roadworks
    HazardType.CLOSURE -> R.drawable.ic_scar_type_closure
    HazardType.WEATHER -> R.drawable.ic_scar_type_hazard
    HazardType.OBSTACLE -> R.drawable.ic_scar_type_hazard
    HazardType.DANGER_ZONE -> R.drawable.ic_scar_type_hazard
    HazardType.SURVEILLANCE_CAMERA -> R.drawable.ic_scar_type_fixed_camera
    HazardType.POSSIBLE_RADAR -> R.drawable.ic_scar_type_possible_radar
  }

  /** Glyph on its coloured plate, used in the "What the map shows" legend. */
  @JvmStatic
  @DrawableRes
  fun legend(type: HazardType): Int = when (type) {
    HazardType.FIXED_CAMERA -> R.drawable.scar_hazard_fixed_camera
    HazardType.MOBILE_CAMERA -> R.drawable.scar_hazard_mobile_camera
    HazardType.POLICE -> R.drawable.scar_hazard_police
    HazardType.ACCIDENT -> R.drawable.scar_hazard_accident
    HazardType.HAZARD -> R.drawable.scar_hazard_hazard
    HazardType.TRAFFIC_JAM -> R.drawable.scar_hazard_traffic_jam
    HazardType.RED_LIGHT_CAMERA -> R.drawable.scar_hazard_fixed_camera
    HazardType.ROADWORKS -> R.drawable.scar_hazard_roadworks
    HazardType.CLOSURE -> R.drawable.scar_hazard_closure
    HazardType.WEATHER -> R.drawable.scar_hazard_weather
    HazardType.OBSTACLE -> R.drawable.scar_hazard_obstacle
    HazardType.DANGER_ZONE -> R.drawable.scar_hazard_danger_zone
    HazardType.SURVEILLANCE_CAMERA -> R.drawable.scar_hazard_surveillance
    HazardType.POSSIBLE_RADAR -> R.drawable.scar_hazard_possible_radar
  }
}

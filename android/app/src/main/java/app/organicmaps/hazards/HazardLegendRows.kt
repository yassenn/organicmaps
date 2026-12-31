package app.organicmaps.hazards

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import app.organicmaps.R
import app.scarpirates.hazards.HazardType

/** One line of the "What the map shows" legend. No Android views here, so the list can be unit tested. */
sealed interface HazardLegendRow {
  /** A hazard type: icon, name, meaning and the words the voice says. */
  data class Type(val type: HazardType) : HazardLegendRow

  /** Something drawn on the map that is not a type of its own (no spoken phrase). */
  data class Extra(
    val look: Look,
    @StringRes val name: Int,
    @StringRes val meaning: Int,
  ) : HazardLegendRow {
    enum class Look {
      CAMERA,

      /** The camera's sign on the green tile. */
      CAMERA_OTHER_SIDE,

      /** The blue Spanish sign. */
      MOTORWAY_CAMERA,

      /** The orange Spanish sign. */
      WATCHED_STRETCH,
    }
  }

  /** Title of a block of rows. */
  data class Header(@StringRes val title: Int) : HazardLegendRow

  /** A colour a stretch of the route can take. */
  data class RouteColour(
    @ColorRes val colour: Int,
    @StringRes val name: Int,
    @StringRes val meaning: Int,
  ) : HazardLegendRow

  /** A plain line of text. */
  data class Note(@StringRes val text: Int) : HazardLegendRow
}

/**
 * The content of the legend: one row per [HazardType], three extra camera rows right after the fixed
 * camera and one after the mobile camera, then the colours a route can take and the closing notes.
 *
 * The `when` expressions are exhaustive: a new HazardType does not compile until it has a name, a
 * meaning and a spoken phrase. The spoken examples follow HazardAlertService.speech() and the
 * distances of HazardAlertThresholds.
 */
object HazardLegendRows {
  /** Rows about cameras that are drawn differently from their type's own row. */
  @JvmField
  val CAMERA_EXTRAS: List<HazardLegendRow.Extra> = listOf(
    HazardLegendRow.Extra(
      HazardLegendRow.Extra.Look.MOTORWAY_CAMERA,
      R.string.hazard_legend_name_motorway_camera,
      R.string.hazard_legend_meaning_motorway_camera,
    ),
    HazardLegendRow.Extra(
      HazardLegendRow.Extra.Look.CAMERA,
      R.string.hazard_legend_name_average_speed_section,
      R.string.hazard_legend_meaning_average_speed_section,
    ),
    HazardLegendRow.Extra(
      HazardLegendRow.Extra.Look.CAMERA_OTHER_SIDE,
      R.string.hazard_legend_name_camera_other_side,
      R.string.hazard_legend_meaning_camera_other_side,
    ),
  )

  /** Spain's stretches watched by mobile radar, a kind of mobile camera with its own sign. */
  @JvmField
  val WATCHED_STRETCH = HazardLegendRow.Extra(
    HazardLegendRow.Extra.Look.WATCHED_STRETCH,
    R.string.hazard_legend_name_watched_stretch,
    R.string.hazard_legend_meaning_watched_stretch,
  )

  /** Route colours, strongest first except the plain route: red, orange, yellow, purple. */
  @JvmField
  val ROUTE_COLOURS: List<HazardLegendRow.RouteColour> = listOf(
    HazardLegendRow.RouteColour(
      R.color.scar_legend_route_normal,
      R.string.hazard_legend_route_blue,
      R.string.hazard_legend_route_blue_meaning,
    ),
    HazardLegendRow.RouteColour(
      R.color.scar_legend_route_red,
      R.string.hazard_legend_route_red,
      R.string.hazard_legend_route_red_section_meaning,
    ),
    HazardLegendRow.RouteColour(
      R.color.scar_legend_route_red,
      R.string.hazard_legend_route_red,
      R.string.hazard_legend_route_red_jam_meaning,
    ),
    HazardLegendRow.RouteColour(
      R.color.scar_legend_route_orange,
      R.string.hazard_legend_route_orange,
      R.string.hazard_legend_route_orange_meaning,
    ),
    HazardLegendRow.RouteColour(
      R.color.scar_legend_route_yellow,
      R.string.hazard_legend_route_yellow,
      R.string.hazard_legend_route_yellow_meaning,
    ),
    HazardLegendRow.RouteColour(
      // The marker's own colour, so the swatch follows any later change of the purple.
      R.color.scar_marker_possible_radar,
      R.string.hazard_legend_route_purple,
      R.string.hazard_legend_route_purple_meaning,
    ),
  )

  /** Every row of the legend, top to bottom. */
  @JvmStatic
  fun all(types: List<HazardType> = HazardType.entries): List<HazardLegendRow> {
    val rows = ArrayList<HazardLegendRow>()
    for (type in types) {
      rows.add(HazardLegendRow.Type(type))
      if (type == HazardType.FIXED_CAMERA) rows.addAll(CAMERA_EXTRAS)
      if (type == HazardType.MOBILE_CAMERA) rows.add(WATCHED_STRETCH)
    }
    rows.add(HazardLegendRow.Note(R.string.hazard_legend_footer))
    rows.add(HazardLegendRow.Header(R.string.hazard_legend_route_title))
    rows.addAll(ROUTE_COLOURS)
    rows.add(HazardLegendRow.Note(R.string.hazard_legend_route_footer))
    return rows
  }

  @JvmStatic
  @StringRes
  fun nameOf(type: HazardType): Int = when (type) {
    HazardType.FIXED_CAMERA -> R.string.pref_hazards_fixed_camera
    HazardType.MOBILE_CAMERA -> R.string.pref_hazards_mobile_camera
    HazardType.POLICE -> R.string.pref_hazards_police
    HazardType.ACCIDENT -> R.string.pref_hazards_accident
    HazardType.HAZARD -> R.string.pref_hazards_hazard
    HazardType.TRAFFIC_JAM -> R.string.pref_hazards_traffic_jam
    HazardType.RED_LIGHT_CAMERA -> R.string.pref_hazards_red_light_camera
    HazardType.ROADWORKS -> R.string.pref_hazards_roadworks
    HazardType.CLOSURE -> R.string.pref_hazards_closure
    HazardType.WEATHER -> R.string.pref_hazards_weather
    HazardType.OBSTACLE -> R.string.pref_hazards_obstacle
    HazardType.DANGER_ZONE -> R.string.pref_hazards_danger_zone
    HazardType.SURVEILLANCE_CAMERA -> R.string.pref_hazards_surveillance_camera
    HazardType.POSSIBLE_RADAR -> R.string.hazard_possible_radar
  }

  @JvmStatic
  @StringRes
  fun meaningOf(type: HazardType): Int = when (type) {
    HazardType.FIXED_CAMERA -> R.string.hazard_legend_meaning_fixed_camera
    HazardType.MOBILE_CAMERA -> R.string.hazard_legend_meaning_mobile_camera
    HazardType.POLICE -> R.string.hazard_legend_meaning_police
    HazardType.ACCIDENT -> R.string.hazard_legend_meaning_accident
    HazardType.HAZARD -> R.string.hazard_legend_meaning_hazard
    HazardType.TRAFFIC_JAM -> R.string.hazard_legend_meaning_traffic_jam
    HazardType.RED_LIGHT_CAMERA -> R.string.hazard_legend_meaning_red_light_camera
    HazardType.ROADWORKS -> R.string.hazard_legend_meaning_roadworks
    HazardType.CLOSURE -> R.string.hazard_legend_meaning_closure
    HazardType.WEATHER -> R.string.hazard_legend_meaning_weather
    HazardType.OBSTACLE -> R.string.hazard_legend_meaning_obstacle
    HazardType.DANGER_ZONE -> R.string.hazard_legend_meaning_danger_zone
    HazardType.SURVEILLANCE_CAMERA -> R.string.hazard_legend_meaning_surveillance_camera
    HazardType.POSSIBLE_RADAR -> R.string.hazard_legend_meaning_possible_radar
  }

  @JvmStatic
  @StringRes
  fun saysOf(type: HazardType): Int = when (type) {
    HazardType.FIXED_CAMERA -> R.string.hazard_legend_says_fixed_camera
    HazardType.MOBILE_CAMERA -> R.string.hazard_legend_says_mobile_camera
    HazardType.POLICE -> R.string.hazard_legend_says_police
    HazardType.ACCIDENT -> R.string.hazard_legend_says_accident
    HazardType.HAZARD -> R.string.hazard_legend_says_hazard
    HazardType.TRAFFIC_JAM -> R.string.hazard_legend_says_traffic_jam
    HazardType.RED_LIGHT_CAMERA -> R.string.hazard_legend_says_red_light_camera
    HazardType.ROADWORKS -> R.string.hazard_legend_says_roadworks
    HazardType.CLOSURE -> R.string.hazard_legend_says_closure
    HazardType.WEATHER -> R.string.hazard_legend_says_weather
    HazardType.OBSTACLE -> R.string.hazard_legend_says_obstacle
    HazardType.DANGER_ZONE -> R.string.hazard_legend_says_danger_zone
    HazardType.SURVEILLANCE_CAMERA -> R.string.hazard_legend_says_surveillance_camera
    HazardType.POSSIBLE_RADAR -> R.string.hazard_legend_says_possible_radar
  }
}

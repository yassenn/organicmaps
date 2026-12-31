package app.organicmaps.hazards

import app.organicmaps.R
import app.scarpirates.hazards.HazardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardLegendRowsTest {
  private val rows = HazardLegendRows.all()

  @Test
  fun everyHazardTypeHasOneRowInEnumOrder() {
    val types = rows.filterIsInstance<HazardLegendRow.Type>().map { it.type }
    assertEquals(HazardType.entries.toList(), types)
    assertEquals(14, types.size)
  }

  @Test
  fun threeExtraCameraRowsFollowTheFixedCamera() {
    val at = rows.indexOf(HazardLegendRow.Type(HazardType.FIXED_CAMERA))
    val motorway = rows[at + 1] as HazardLegendRow.Extra
    assertEquals(R.string.hazard_legend_name_motorway_camera, motorway.name)
    assertEquals(HazardLegendRow.Extra.Look.MOTORWAY_CAMERA, motorway.look)
    val section = rows[at + 2] as HazardLegendRow.Extra
    val otherSide = rows[at + 3] as HazardLegendRow.Extra
    assertEquals(R.string.hazard_legend_name_average_speed_section, section.name)
    assertEquals(HazardLegendRow.Extra.Look.CAMERA, section.look)
    assertEquals(R.string.hazard_legend_name_camera_other_side, otherSide.name)
    assertEquals(HazardLegendRow.Extra.Look.CAMERA_OTHER_SIDE, otherSide.look)
    assertEquals(4, rows.count { it is HazardLegendRow.Extra })
    assertEquals(HazardLegendRows.WATCHED_STRETCH, rows[rows.indexOf(HazardLegendRow.Type(HazardType.MOBILE_CAMERA)) + 1])
  }

  @Test
  fun routeColoursComeAfterEveryIconRowUnderTheirTitle() {
    val header = rows.indexOf(HazardLegendRow.Header(R.string.hazard_legend_route_title))
    assertTrue(header > 0)
    assertEquals(1, rows.count { it is HazardLegendRow.Header })
    for ((i, row) in rows.withIndex()) {
      when (row) {
        is HazardLegendRow.Type, is HazardLegendRow.Extra -> assertTrue("row $i", i < header)
        is HazardLegendRow.RouteColour -> assertTrue("row $i", i > header)
        else -> Unit
      }
    }
  }

  @Test
  fun routeColoursAreBlueRedRedOrangeYellowPurple() {
    val colours = rows.filterIsInstance<HazardLegendRow.RouteColour>()
    assertEquals(
      listOf(
        R.color.scar_legend_route_normal,
        R.color.scar_legend_route_red,
        R.color.scar_legend_route_red,
        R.color.scar_legend_route_orange,
        R.color.scar_legend_route_yellow,
        R.color.scar_marker_possible_radar,
      ),
      colours.map { it.colour },
    )
    assertEquals(
      listOf(
        R.string.hazard_legend_route_blue_meaning,
        R.string.hazard_legend_route_red_section_meaning,
        R.string.hazard_legend_route_red_jam_meaning,
        R.string.hazard_legend_route_orange_meaning,
        R.string.hazard_legend_route_yellow_meaning,
        R.string.hazard_legend_route_purple_meaning,
      ),
      colours.map { it.meaning },
    )
  }

  @Test
  fun purpleRowUsesThePossibleRadarMarkerColour() {
    val purple = rows.filterIsInstance<HazardLegendRow.RouteColour>()
      .single { it.name == R.string.hazard_legend_route_purple }
    assertEquals(R.color.scar_marker_possible_radar, purple.colour)
  }

  @Test
  fun bothNotesAreRowsSoTheyScrollWithTheList() {
    val notes = rows.filterIsInstance<HazardLegendRow.Note>().map { it.text }
    assertEquals(listOf(R.string.hazard_legend_footer, R.string.hazard_legend_route_footer), notes)
    assertEquals(HazardLegendRow.Note(R.string.hazard_legend_route_footer), rows.last())
  }

  @Test
  fun rowCountIsTypesPlusExtrasPlusRouteBlock() {
    // 14 types + 4 camera extras + note + title + 6 colours + closing note.
    assertEquals(14 + 4 + 1 + 1 + 6 + 1, rows.size)
  }

  @Test
  fun everyTypeHasItsOwnMeaningAndSpokenPhrase() {
    val types = HazardType.entries
    assertEquals(types.size, types.map { HazardLegendRows.meaningOf(it) }.toSet().size)
    assertEquals(types.size, types.map { HazardLegendRows.saysOf(it) }.toSet().size)
    assertEquals(types.size, types.map { HazardLegendRows.nameOf(it) }.toSet().size)
  }
}

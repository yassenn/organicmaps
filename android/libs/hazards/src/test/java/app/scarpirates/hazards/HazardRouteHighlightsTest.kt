package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HazardRouteHighlightsTest {
  private fun hazard(
    id: String,
    type: HazardType,
    line: List<List<Double>>? = null,
    severity: String? = null,
  ) = Hazard(
    id = id, type = type, lat = 41.5, lon = 2.5, createdAt = "2026-01-01T00:00:00Z", line = line,
    severity = severity,
  )

  private val stretch = listOf(listOf(41.0, 2.0), listOf(41.1, 2.1))

  @Test
  fun mapsSectionsAndJamsToKinds() {
    val r = HazardRouteHighlights.build(
      listOf(
        hazard("d-moderate", HazardType.TRAFFIC_JAM, stretch, "moderate"),
        hazard("a-tramo", HazardType.FIXED_CAMERA, stretch),
        hazard("c-point-jam", HazardType.TRAFFIC_JAM),
        hazard("b-heavy", HazardType.TRAFFIC_JAM, stretch, "heavy"),
      )
    )
    // Sorted by id; a point jam is sent as from == to.
    assertArrayEquals(
      intArrayOf(
        HazardRouteHighlights.KIND_SECTION_CAMERA, HazardRouteHighlights.KIND_HEAVY_JAM,
        HazardRouteHighlights.KIND_MODERATE_JAM, HazardRouteHighlights.KIND_MODERATE_JAM,
      ),
      r.kinds,
    )
    assertArrayEquals(doubleArrayOf(41.0, 2.0, 41.1, 2.1), r.latlons.copyOfRange(0, 4), 0.0)
    assertArrayEquals(doubleArrayOf(41.5, 2.5, 41.5, 2.5), r.latlons.copyOfRange(8, 12), 0.0)
  }

  @Test
  fun skipsPointCamerasAndOtherTypes() {
    val r = HazardRouteHighlights.build(
      listOf(
        hazard("cam", HazardType.FIXED_CAMERA),
        hazard("police", HazardType.POLICE),
      )
    )
    assertEquals(0, r.kinds.size)
    assertEquals(0, r.latlons.size)
  }

  @Test
  fun roadworksPaintTheirStretchOrAroundTheirPoint() {
    val r = HazardRouteHighlights.build(
      listOf(hazard("a-works-line", HazardType.ROADWORKS, stretch), hazard("b-works-point", HazardType.ROADWORKS))
    )
    assertArrayEquals(
      intArrayOf(HazardRouteHighlights.KIND_ROADWORKS, HazardRouteHighlights.KIND_ROADWORKS),
      r.kinds,
    )
    assertArrayEquals(doubleArrayOf(41.0, 2.0, 41.1, 2.1, 41.5, 2.5, 41.5, 2.5), r.latlons, 0.0)
  }
}

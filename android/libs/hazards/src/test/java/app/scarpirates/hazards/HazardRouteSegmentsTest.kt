package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardRouteSegmentsTest {
  private fun directional(type: HazardType, heading: Int?) =
    Hazard(id = "d", type = type, lat = 41.0, lon = 2.0, heading = heading, createdAt = "2026-01-01T00:00:00Z")

  @Test
  fun arrowPointsAlongHeading() {
    // Heading 0 (north): shaft tip is north of the camera; shaft + 3-point head.
    val r = HazardRouteSegments.buildArrows(listOf(directional(HazardType.FIXED_CAMERA, 0)))
    assertEquals(listOf(2, 3), r.linePointCounts.toList())
    assertTrue(r.latlons[2] > 41.0)
    assertEquals(2.0, r.latlons[3], 1e-9)
  }

  @Test
  fun noArrowForNonCameraOrNoHeading() {
    assertEquals(0, HazardRouteSegments.buildArrows(listOf(directional(HazardType.POLICE, 0))).linePointCounts.size)
    assertEquals(0, HazardRouteSegments.buildArrows(listOf(directional(HazardType.FIXED_CAMERA, null))).linePointCounts.size)
  }
}

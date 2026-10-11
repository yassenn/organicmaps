package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardTypeTest {
  @Test
  fun wireNamesMatchApiContract() {
    // Exact wire values from hazard-service/API.md v2.
    assertEquals("fixed_camera", HazardType.FIXED_CAMERA.wireName)
    assertEquals("mobile_camera", HazardType.MOBILE_CAMERA.wireName)
    assertEquals("police", HazardType.POLICE.wireName)
    assertEquals("accident", HazardType.ACCIDENT.wireName)
    assertEquals("hazard", HazardType.HAZARD.wireName)
    assertEquals("traffic_jam", HazardType.TRAFFIC_JAM.wireName)
  }

  @Test
  fun fromWireRoundTrips() {
    HazardType.entries.forEach { assertEquals(it, HazardType.fromWire(it.wireName)) }
  }

  @Test
  fun unknownTypeFallsBackToHazard() {
    // Forward-compat: a future server type must not crash parsing.
    assertEquals(HazardType.HAZARD, HazardType.fromWire("road_works_2099"))
  }

  @Test
  fun onlyFixedCameraIsNonExpiring() {
    assertTrue(HazardType.entries.none { it.isUserReport && it == HazardType.FIXED_CAMERA })
  }
}

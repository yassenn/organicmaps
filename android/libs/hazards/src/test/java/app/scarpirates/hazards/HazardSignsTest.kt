package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardSignsTest {
  @Test
  fun onlyTheTwoRadarTypesDifferBetweenTheCountries() {
    val radars = setOf(HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA, HazardType.POSSIBLE_RADAR)
    for (type in HazardType.entries) {
      if (type in radars) assertNotEquals(type.name, HazardSigns.of(type, false), HazardSigns.of(type, true))
      else assertEquals(type.name, HazardSigns.of(type, false), HazardSigns.of(type, true))
    }
  }

  @Test
  fun everyTypeHasItsOwnSignExceptTheTwoSpeedCameras() {
    for (isMoroccan in listOf(false, true))
      assertEquals(HazardType.entries.size - 1, HazardType.entries.map { HazardSigns.of(it, isMoroccan) }.toSet().size)
  }

  /** The same places as in RoadSignCountry_MoroccoWithoutTheSpanishTowns of hazard_mark_tests.cpp. */
  @Test
  fun moroccoWithoutTheSpanishTownsAndIslands() {
    val moroccan = listOf(34.02 to -6.84, 35.77 to -5.80, 35.57 to -5.37, 35.17 to -2.93, 34.68 to -1.91, 27.15 to -13.20)
    for ((lat, lon) in moroccan) assertTrue("$lat $lon", HazardSigns.isMoroccan(lat, lon))

    val spanish = listOf(35.89 to -5.31, 35.29 to -2.94, 36.13 to -5.45, 36.01 to -5.60, 28.12 to -15.43, 41.39 to 2.17)
    for ((lat, lon) in spanish) assertFalse("$lat $lon", HazardSigns.isMoroccan(lat, lon))
  }

  @Test
  fun theHazardsPlaceChoosesTheSign() {
    fun radar(lat: Double, lon: Double) =
      Hazard(id = "r", type = HazardType.FIXED_CAMERA, lat = lat, lon = lon, createdAt = "2026-12-22T00:00:00Z")
    assertEquals(R.drawable.scar_sign_radar_ma, HazardSigns.of(radar(34.02, -6.84)))
    assertEquals(R.drawable.scar_sign_radar_es, HazardSigns.of(radar(41.39, 2.17)))
    val warning = HazardWarning.of(HazardAlert(radar(34.02, -6.84), 500.0), null, null)
    assertTrue(warning.isMoroccan)
  }
}

package app.scarpirates.hazards

import app.scarpirates.trucks.LimitKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    val moroccan = listOf(
      34.02 to -6.84, 35.77 to -5.80, 35.85 to -5.36, 35.17 to -2.93, 34.68 to -1.91, 27.94 to -12.92, 27.15 to -13.20,
      23.70 to -15.93, 32.11 to -1.23,
    )
    for ((lat, lon) in moroccan) assertTrue("$lat $lon", HazardSigns.isMoroccan(lat, lon))

    val spanish = listOf(
      36.01 to -5.60, 35.89 to -5.31, 35.29 to -2.94, 28.50 to -13.86, 28.12 to -15.43, 41.39 to 2.17, 35.70 to -0.63,
    )
    for ((lat, lon) in spanish) assertFalse("$lat $lon", HazardSigns.isMoroccan(lat, lon))
  }

  @Test
  fun aWatchedStretchHasTheOrangeSignOnTheMapTheListAndTheCard() {
    val point = Hazard(id = "m", type = HazardType.MOBILE_CAMERA, lat = 41.0, lon = 1.0, createdAt = "2026-12-22T00:00:00Z")
    val stretch = point.copy(line = listOf(listOf(41.0, 1.0), listOf(41.05, 1.0)))
    assertFalse(HazardSigns.isWatchedStretch(point))
    assertTrue(HazardSigns.isWatchedStretch(stretch))
    assertEquals(R.drawable.scar_sign_radar_es, HazardSigns.of(point))
    assertEquals(R.drawable.scar_sign_possible_radar_es, HazardSigns.of(stretch))
    assertEquals(R.drawable.scar_sign_radar_es, HazardSigns.of(HazardWarning(HazardType.MOBILE_CAMERA, 500, null, null)))
    assertEquals(R.drawable.scar_sign_possible_radar_es, HazardSigns.of(HazardWarning(HazardType.MOBILE_CAMERA, 0, 5, null)))
  }

  /** The order of HazardMark::Type, checked on the other side by HazardMark_PossibleRadarIsType13. */
  @Test
  fun everyTruckLimitHasItsNumberForTheMap() {
    val order = listOf(LimitKind.BAN, LimitKind.UNKNOWN_HEIGHT, LimitKind.HEIGHT, LimitKind.WEIGHT, LimitKind.AXLE,
      LimitKind.LENGTH, LimitKind.WIDTH, LimitKind.UNSUITABLE)
    assertEquals((14..21).toList(), order.map { HazardLayerController.truckOrdinalFor(it) })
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

  /** The number is checked on the other side by HazardMark_PossibleRadarIsType13. */
  @Test
  fun aCameraOnASpanishMotorwayHasTheBlueSignEverywhere() {
    val list = MotorwayCameras.parse("# id lat lon\nblue 41.0 1.0\nmoroccan 34.02 -6.84\n".reader())
    fun camera(id: String, lat: Double, lon: Double, type: HazardType = HazardType.FIXED_CAMERA) =
      list.applyTo(Hazard(id = id, type = type, lat = lat, lon = lon, createdAt = "2026-12-22T00:00:00Z"))
    fun ordinals(vararg hazards: Hazard) = hazards.map { HazardLayerController.ordinalFor(it) }

    val blue = camera("blue", 41.0001, 1.0)
    assertEquals(R.drawable.scar_sign_radar_es_motorway, HazardSigns.of(blue))
    assertEquals(R.drawable.scar_sign_radar_es_motorway, HazardSigns.of(HazardWarning.of(HazardAlert(blue, 500.0), null, null)))

    val unknown = camera("other", 41.0, 1.0)
    val moved = camera("blue", 41.001, 1.0)
    val mobile = camera("blue", 41.0, 1.0, HazardType.MOBILE_CAMERA)
    for (h in listOf(unknown, moved, mobile)) assertEquals(R.drawable.scar_sign_radar_es, HazardSigns.of(h))
    assertEquals(R.drawable.scar_sign_radar_ma, HazardSigns.of(camera("moroccan", 34.02, -6.84)))
    assertEquals(listOf(23, 0, 0, 1), ordinals(blue, unknown, moved, mobile))
  }

  /** After a new pack, run tools/python/scar_motorway_cameras.py again. */
  @Test
  fun bothPacksKnowTheirMotorwayCameras() {
    for (set in listOf("radarsOwn", "radarsSellable")) {
      val folder = File("../../app/src/$set/assets/hazards")
      val list = File(folder, "motorway-cameras.txt").bufferedReader().use(MotorwayCameras::parse)
      val listed = File(folder, "motorway-cameras.txt").readLines().count { !it.startsWith("#") }
      // The older list is in every app beside the pack.
      val rows = listOf(File("../../app/src/main/assets/hazards/spain.hazards"), File(folder, "trip-es-ma.hazards"))
        .flatMap { file -> file.inputStream().use { TripPack.read(it) }!!.rows }.associateBy { it.id }.values.map(list::applyTo)
      assertTrue("$set $listed", listed > 500)
      assertEquals(set, listed, rows.count { HazardSigns.of(it) == R.drawable.scar_sign_radar_es_motorway })
    }
  }
}

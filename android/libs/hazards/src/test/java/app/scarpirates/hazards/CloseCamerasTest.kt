package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the driver gets today when the data holds one camera twice. The engine knows hazards only by id
 * and gives one warning per fix, the nearest first, so two rows are two warnings on two fixes in a row
 * (one second apart), however close they stand. These tests record that; they do not say it is wanted.
 *
 * Real cases, trip pack of 2026-12-25: three red-light junctions in Málaga mapped twice in
 * OpenStreetMap (a camera node and a relation on the traffic light, 30 to 47 m apart), and 19 pairs of
 * DGT cabins at one and the same point.
 */
class CloseCamerasTest {
  private val t0 = 1_798_200_000_000L

  private fun cam(id: String, type: HazardType, lat: Double, lon: Double, heading: Int? = null) =
    Hazard(id, type, lat, lon, heading, "2026-12-25T00:00:00Z", null)

  /** Drives north along lon at 14 m/s, one fix a second, from 700 m before [lat] to 150 m past it. */
  private fun drive(rows: List<Hazard>, lat: Double, lon: Double): List<Pair<Int, HazardAlert>> {
    val engine = HazardAlertEngine(HazardAlertThresholds())
    val out = ArrayList<Pair<Int, HazardAlert>>()
    var second = 0
    var m = -700.0
    while (m <= 150.0) {
      engine.onLocation(HazardFix(lat + m / 111_195.0, lon, 0.0, 14.0), t0 + second * 1000L, rows)?.let { out.add(second to it) }
      m += 14.0
      second++
    }
    return out
  }

  @Test
  fun twoRedLightRowsOfOneJunctionAreTwoWarningsOneSecondApart() {
    // osm-n14130760510 (the camera, heading 70 in the data; none here so nothing but distance decides)
    // and osm-r19670352 (the traffic light), 30 m further on the same approach.
    val node = cam("osm-n14130760510", HazardType.RED_LIGHT_CAMERA, 36.737461, -4.4271987)
    val relation = cam("osm-r19670352", HazardType.RED_LIGHT_CAMERA, 36.737461 + 30.0 / 111_195.0, -4.4271987)
    val alerts = drive(listOf(node, relation), 36.737461, -4.4271987)
    assertEquals(listOf("osm-n14130760510", "osm-r19670352"), alerts.map { it.second.hazard.id })
    // The second one comes as soon as it is in range: 30 m later is two or three fixes at 14 m/s.
    assertEquals(true, alerts[1].first - alerts[0].first in 1..3)
  }

  @Test
  fun twoSpeedCamerasAtTheSamePointAreTwoWarningsOnTwoFixesInARow() {
    // dgt-guid_cabinacinemometro_120091 and _120336: two cabins, one point, no heading.
    val a = cam("dgt-guid_cabinacinemometro_120091", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val b = cam("dgt-guid_cabinacinemometro_120336", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val alerts = drive(listOf(a, b), 40.0, -3.7)
    assertEquals(2, alerts.size)
    assertEquals(1, alerts[1].first - alerts[0].first)
    assertEquals(setOf(a.id, b.id), alerts.map { it.second.hazard.id }.toSet())
  }

  @Test
  fun twoCabinsOfOppositeDirectionsAtOnePointAreOneWarning() {
    // Same point, headings 0 and 180: only the one for the driver's direction speaks.
    val a = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 0)
    val b = cam("dgt-b", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 180)
    assertEquals(listOf("dgt-a"), drive(listOf(a, b), 40.0, -3.7).map { it.second.hazard.id })
  }
}

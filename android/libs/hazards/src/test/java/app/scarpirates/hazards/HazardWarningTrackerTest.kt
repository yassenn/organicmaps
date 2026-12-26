package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HazardWarningTrackerTest {
  private val tracker = HazardWarningTracker()

  /** A place in metres north and east of a fixed point. */
  private fun lat(north: Double) = 40.0 + north / 111_132.0
  private fun lon(east: Double) = -3.0 + east / (111_320.0 * Math.cos(Math.toRadians(40.0)))

  private fun camera(id: String, north: Double, type: HazardType = HazardType.FIXED_CAMERA) =
    Hazard(id = id, type = type, lat = lat(north), lon = lon(0.0), createdAt = "2026-12-22T00:00:00Z")

  private fun zone(vararg northEast: Pair<Double, Double>) = Hazard(
    id = "zone", type = HazardType.POSSIBLE_RADAR, lat = lat(0.0), lon = lon(0.0), createdAt = "2026-12-22T00:00:00Z",
    line = northEast.map { listOf(lat(it.first), lon(it.second)) },
  )

  private fun at(north: Double, east: Double = 0.0, heading: Double? = 0.0) =
    HazardFix(lat(north), lon(east), heading, 25.0)

  private fun fix(fix: HazardFix, alert: HazardAlert? = null, applies: (Hazard) -> Boolean = { true }): String? {
    tracker.onFix(fix, alert, applies)
    return tracker.current?.hazard?.id
  }

  @Test
  fun distanceFollowsTheCarAndThePassedCameraGoesAway() {
    val camera = camera("a", 500.0)
    assertEquals("a", fix(at(0.0), HazardAlert(camera, 500.0)))
    assertEquals("a", fix(at(200.0)))
    assertEquals(300.0, tracker.current!!.distanceM, 2.0)
    assertEquals("a", fix(at(495.0)))
    assertNull(fix(at(510.0)))
    // Nothing brings it back but a new alert.
    assertNull(fix(at(400.0)))
  }

  @Test
  fun aFastCarThatSkipsTheCameraBetweenFixesClearsItSoon() {
    fix(at(0.0), HazardAlert(camera("a", 500.0), 500.0))
    fix(at(440.0))
    assertEquals("a", fix(at(560.0)))
    assertNull(fix(at(680.0)))
  }

  @Test
  fun turningOffTheRoadClearsButABendDoesNot() {
    fix(at(0.0), HazardAlert(camera("a", 500.0), 500.0))
    assertEquals("a", fix(at(100.0)))
    // A hairpin: 60 m back south, then on north.
    assertEquals("a", fix(at(40.0, 20.0, heading = 180.0)))
    assertEquals("a", fix(at(150.0, 40.0)))
    // Turned around for good.
    assertEquals("a", fix(at(100.0, 40.0, heading = 180.0)))
    assertNull(fix(at(30.0, 40.0, heading = 180.0)))
  }

  @Test
  fun withoutAGpsBearingTheWayBetweenFixesDecides() {
    fix(at(400.0, heading = null), HazardAlert(camera("a", 500.0), 100.0))
    assertEquals("a", fix(at(480.0, heading = null)))
    // Standing still keeps the bearing.
    assertEquals("a", fix(at(480.0, heading = null)))
    assertNull(fix(at(520.0, heading = null)))
  }

  @Test
  fun aNewerNearerWarningReplacesTheFirstWhichComesBackAfterwards() {
    fix(at(0.0), HazardAlert(camera("police", 800.0, HazardType.POLICE), 800.0))
    assertEquals("camera", fix(at(100.0), HazardAlert(camera("camera", 600.0), 500.0)))
    assertEquals("camera", fix(at(590.0)))
    assertEquals("police", fix(at(610.0)))
    assertEquals(190.0, tracker.current!!.distanceM, 2.0)
    assertNull(fix(at(810.0)))
  }

  @Test
  fun aWarningThatNoLongerAppliesOrIsDismissedGoesAway() {
    val alert = HazardAlert(camera("a", 500.0), 500.0)
    fix(at(0.0), alert)
    assertNull(fix(at(50.0)) { false })
    assertNull(fix(at(60.0)))

    fix(at(70.0), alert)
    tracker.remove("a")
    assertNull(fix(at(80.0)))

    // Not even shown when it does not apply from the start.
    assertNull(fix(at(90.0), alert) { false })
  }

  @Test
  fun aZoneCountsDownAndEndsAtItsExit() {
    val zone = zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0)
    fix(at(-700.0), HazardAlert(zone, 700.0, zoneLengthM = 10_000.0))
    assertEquals(10, tracker.current!!.zoneKm)
    fix(at(4_000.0))
    assertEquals(6, tracker.current!!.zoneKm)
    assertEquals("zone", fix(at(9_900.0)))
    assertEquals(1, tracker.current!!.zoneKm)
    assertNull(fix(at(9_980.0)))
  }

  @Test
  fun aZoneDrivenBackwardsCountsDownToItsFirstPoint() {
    val zone = zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0)
    fix(at(10_500.0, heading = 180.0), HazardAlert(zone, 500.0, zoneLengthM = 10_000.0, zoneForward = false))
    fix(at(3_000.0, heading = 180.0))
    assertEquals(3, tracker.current!!.zoneKm)
    assertNull(fix(at(10.0, heading = 180.0)))
  }

  @Test
  fun leavingAZoneOrNeverEnteringItClears() {
    val zone = zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0)
    fix(at(4_000.0), HazardAlert(zone, 0.0, zoneLengthM = 6_000.0))
    assertEquals("zone", fix(at(4_100.0, 100.0, heading = 90.0)))
    assertNull(fix(at(4_100.0, 250.0, heading = 90.0)))

    fix(at(-700.0), HazardAlert(zone, 700.0, zoneLengthM = 10_000.0))
    assertEquals("zone", fix(at(-500.0)))
    assertNull(fix(at(-650.0, heading = 180.0)))
  }

  @Test
  fun aZoneKnownByItsTwoEndsLastsWhileTheRoadBends() {
    val zone = zone(0.0 to 0.0, 10_000.0 to 0.0)
    fix(at(-500.0), HazardAlert(zone, 500.0, zoneLengthM = 10_000.0))
    assertEquals("zone", fix(at(3_000.0, 2_000.0, heading = 60.0)))
    assertEquals("zone", fix(at(7_000.0, 1_500.0, heading = 300.0)))
    assertNull(fix(at(9_990.0)))
  }

  @Test
  fun anExactPlaceIsShownBeforeTheZoneAroundIt() {
    val zone = zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0)
    fix(at(1_000.0), HazardAlert(zone, 0.0, zoneLengthM = 9_000.0))
    assertEquals("police", fix(at(1_100.0), HazardAlert(camera("police", 1_500.0, HazardType.POLICE), 400.0)))
    assertEquals("zone", fix(at(1_510.0)))
  }

  @Test
  fun theShownTextChangesInSteps() {
    val alert = HazardAlert(camera("a", 500.0), 500.0)
    val shown = HazardWarning.of(alert, 25.0)
    assertEquals(500, shown.distanceM)
    assertNull(shown.zoneKm)
    assertEquals(shown, HazardWarning.of(alert.copy(distanceM = 480.0), 25.0))
    assertEquals(450, HazardWarning.of(alert.copy(distanceM = 470.0), 25.0).distanceM)
    assertEquals(50, HazardWarning.of(alert.copy(distanceM = 3.0), 25.0).distanceM)

    val zone = HazardWarning.of(alert.copy(distanceM = 300.0, zoneLengthM = 6_900.0), null)
    assertNotNull(zone.zoneKm)
    assertEquals(zone, HazardWarning.of(alert.copy(distanceM = 0.0, zoneLengthM = 6_800.0), null))
  }
}

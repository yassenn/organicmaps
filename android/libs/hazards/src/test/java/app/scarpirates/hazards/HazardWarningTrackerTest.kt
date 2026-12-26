package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardWarningTrackerTest {
  private val tracker = HazardWarningTracker()
  private var clock = 1_766_400_000_000L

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
    clock += 3_000
    tracker.onFix(fix, alert, clock, applies)
    return tracker.current?.hazard?.id
  }

  @Test
  fun distanceFollowsTheCarAndThePassedCameraGoesAway() {
    val camera = camera("a", 500.0)
    assertEquals("a", fix(at(0.0), HazardAlert(camera, 500.0)))
    assertEquals("a", fix(at(200.0)))
    assertEquals(300.0, tracker.current!!.distanceM, 2.0)
    assertEquals("a", fix(at(495.0)))
    assertNull(fix(at(520.0)))
    // Nothing brings it back but a new alert.
    assertNull(fix(at(400.0)))
  }

  @Test
  fun aFastCarThatSkipsTheCameraBetweenFixesClearsItSoon() {
    fix(at(0.0), HazardAlert(camera("a", 500.0), 500.0))
    fix(at(440.0))
    assertNull(fix(at(560.0)))
  }

  @Test
  fun driftWhileStandingNearTheCameraKeepsTheWarning() {
    fix(at(400.0), HazardAlert(camera("a", 500.0), 100.0))
    assertEquals("a", fix(at(470.0)))
    for (north in listOf(468.0, 464.0, 460.0, 455.0, 450.0))
      assertEquals("a", fix(at(north, heading = null).copy(speedMps = 0.3)))
    assertNull(fix(at(520.0)))
  }

  @Test
  fun aRoundaboutBeforeTheCameraKeepsTheWarning() {
    fix(at(300.0), HazardAlert(camera("a", 500.0), 200.0))
    assertEquals("a", fix(at(455.0, 5.0, heading = 90.0)))
    assertEquals("a", fix(at(450.0, 15.0, heading = 180.0)))
    assertEquals("a", fix(at(445.0, 5.0, heading = 270.0)))
    assertEquals("a", fix(at(455.0, 0.0)))
    assertNull(fix(at(520.0)))
  }

  @Test
  fun aCameraBesideTheRoadGoesAwaySoonAfterItIsPassed() {
    fix(at(0.0, 60.0), HazardAlert(camera("a", 500.0), 504.0))
    assertEquals("a", fix(at(495.0, 60.0)))
    assertNull(fix(at(620.0, 60.0)))
  }

  @Test
  fun theWayBeforeTheWarningDoesNotCount() {
    fix(at(5_000.0), HazardAlert(camera("old", 5_100.0), 100.0))
    assertNull(fix(at(5_200.0)))
    // Crawling 2 km further south, no GPS bearing, when a new report arrives.
    assertEquals("new", fix(at(3_000.0, heading = null), HazardAlert(camera("new", 3_040.0), 40.0)))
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
    assertEquals("police", fix(at(620.0)))
    assertEquals(180.0, tracker.current!!.distanceM, 2.0)
    assertNull(fix(at(820.0)))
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
    // One bad position, then off the road for good.
    assertEquals("zone", fix(at(4_100.0, 900.0, heading = 90.0)))
    assertEquals("zone", fix(at(4_100.0, 150.0, heading = 90.0)))
    assertEquals("zone", fix(at(4_100.0, 250.0, heading = 90.0)))
    assertNull(fix(at(4_100.0, 300.0, heading = 90.0)))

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

  /** Drives a straight way in 75 m steps; metres driven when the warning went away, null when it did not. */
  private fun clearedAfter(north: Double, east: Double, heading: Double, metres: Int): Int? {
    val rad = Math.toRadians(heading)
    for (d in 0..metres step 75)
      if (fix(at(north + d * Math.cos(rad), east + d * Math.sin(rad), heading)) == null) return d
    return null
  }

  @Test
  fun turningOffOrCrossingATwoPointZoneClears() {
    val zone = zone(0.0 to 0.0, 13_200.0 to 0.0)
    for (heading in listOf(60.0, 75.0, 90.0)) {
      tracker.clear()
      fix(at(-500.0), HazardAlert(zone, 500.0, zoneLengthM = 13_200.0))
      assertNull(clearedAfter(-500.0, 0.0, 0.0, 6_000))
      val after = clearedAfter(5_500.0, 0.0, heading, 6_000)
      assertNotNull("heading $heading", after)
      if (heading > 70) assertEquals("heading $heading", 1_500.0, after!!.toDouble(), 600.0)

      // A road that only touches the zone's end.
      tracker.clear()
      fix(at(0.0, -300.0, heading = 90.0), HazardAlert(zone, 300.0, zoneLengthM = 13_200.0))
      val crossed = clearedAfter(0.0, 0.0, heading, 6_000)
      assertNotNull("crossing at $heading", crossed)
      if (heading > 70) assertEquals("crossing at $heading", 1_500.0, crossed!!.toDouble(), 1_200.0)
    }
  }

  @Test
  fun aRoadThatStartsAcrossTheLineOfTheZoneKeepsTheWarning() {
    fix(at(-500.0), HazardAlert(zone(0.0 to 0.0, 10_000.0 to 0.0), 500.0, zoneLengthM = 10_000.0))
    assertNull(clearedAfter(-500.0, 0.0, 0.0, 500))
    assertNull(clearedAfter(0.0, 0.0, 90.0, 250))
    assertNull(clearedAfter(0.0, 250.0, 10.0, 4_000))
    assertEquals(6, tracker.current!!.zoneKm)
  }

  @Test
  fun turningRoundInAZoneCountsDownToTheOtherEnd() {
    for (zone in listOf(zone(0.0 to 0.0, 10_000.0 to 0.0), zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0))) {
      tracker.clear()
      fix(at(-500.0), HazardAlert(zone, 500.0, zoneLengthM = 10_000.0))
      assertNull(clearedAfter(-500.0, 0.0, 0.0, 4_500))
      assertNull(clearedAfter(4_000.0, 0.0, 180.0, 2_025))
      assertEquals(2, tracker.current!!.zoneKm)
      assertNotNull(clearedAfter(1_975.0, 0.0, 180.0, 2_000))
    }
  }

  /** Drives through the places (metres north, east) in 25 m steps; whether the warning was shown at each step. */
  private fun driveThrough(vararg places: Pair<Double, Double>): List<Boolean> {
    val shown = ArrayList<Boolean>()
    for ((from, to) in places.toList().zipWithNext()) {
      val north = to.first - from.first
      val east = to.second - from.second
      val length = Math.hypot(north, east)
      val heading = (Math.toDegrees(Math.atan2(east, north)) + 360) % 360
      for (d in 0 until length.toInt() step 25)
        shown.add(fix(at(from.first + north * d / length, from.second + east * d / length, heading)) != null)
    }
    return shown
  }

  @Test
  fun aDetourOffAZoneDoesNotEndIt() {
    val detour = arrayOf(-500.0 to 0.0, 5_000.0 to 0.0, 5_000.0 to 1_200.0, 5_000.0 to 0.0, 7_000.0 to 0.0)
    for (zone in listOf(zone(0.0 to 0.0, 13_200.0 to 0.0), zone(0.0 to 0.0, 5_000.0 to 0.0, 13_200.0 to 0.0))) {
      tracker.clear()
      fix(at(-500.0), HazardAlert(zone, 500.0, zoneLengthM = 13_200.0))
      driveThrough(*detour)
      assertEquals(6, tracker.current!!.zoneKm)
    }
  }

  @Test
  fun turningRoundThroughAJunctionKeepsTheZone() {
    fix(at(-500.0), HazardAlert(zone(0.0 to 0.0, 13_200.0 to 0.0), 500.0, zoneLengthM = 13_200.0))
    driveThrough(-500.0 to 0.0, 5_000.0 to 0.0, 5_000.0 to 600.0, 5_000.0 to 0.0, 3_000.0 to 0.0)
    assertEquals(3, tracker.current!!.zoneKm)
  }

  /** Two DGT zones known by their ends, with cameras of the same road between them (lat, lon). */
  @Test
  fun bendyRealZonesKeepTheirWarning() {
    val cl629 = listOf(43.14099 to -3.26387, 43.0976 to -3.276, 43.0958 to -3.4064, 43.07897 to -3.45926)
    val n433 = listOf(37.64125 to -6.15569, 37.628506 to -6.1778893, 37.65788 to -6.22833, 37.75173 to -6.37067)
    for ((road, share) in listOf(cl629 to 0.95, cl629.reversed() to 0.95, n433 to 0.85, n433.reversed() to 0.85)) {
      tracker.clear()
      val (lat0, lon0) = road.first()
      val (lat1, lon1) = road.last()
      val zone = Hazard(id = "zone", type = HazardType.MOBILE_CAMERA, lat = lat0, lon = lon0,
        createdAt = "2026-12-22T00:00:00Z", line = listOf(listOf(lat0, lon0), listOf(lat1, lon1)))
      val metresEast = 111_320.0 * Math.cos(Math.toRadians(40.0))
      val places = road.map { (it.first - 40.0) * 111_132.0 to (it.second + 3.0) * metresEast }.toTypedArray()
      fix(at(places[0].first, places[0].second, null), HazardAlert(zone, 10.0, zoneLengthM = WatchedZone.lengthM(zone)))
      val shown = driveThrough(*places)
      val actual = shown.count { it } / shown.size.toDouble()
      assertTrue("$road: $actual", actual >= share)
    }
  }

  @Test
  fun hairpinsBeforeACameraKeepItsWarning() {
    for (leg in listOf(150.0, 200.0, 300.0, 400.0)) {
      tracker.clear()
      // Legs 50 m apart going up to the camera at the end of the last one.
      val road = ArrayList<Pair<Double, Double>>()
      for (k in 0..6) {
        val there = k * 50.0 to 0.0
        val back = k * 50.0 to leg
        road += if (k % 2 == 0) listOf(there, back) else listOf(back, there)
      }
      val end = road.last()
      val camera = camera("a", 0.0).copy(lat = lat(end.first), lon = lon(end.second))
      fix(at(0.0, 0.0, 90.0), HazardAlert(camera, Math.hypot(end.first, end.second)))
      val shown = driveThrough(*road.toTypedArray())
      assertTrue("$leg: on the last leg", shown.takeLast(3).all { it })
      driveThrough(end, end.first to end.second + 100.0)
      assertNull(tracker.current)
    }
  }

  @Test
  fun aJumpOfOnePositionDoesNotHideATwoPointZone() {
    fix(at(-500.0), HazardAlert(zone(0.0 to 0.0, 10_000.0 to 0.0), 500.0, zoneLengthM = 10_000.0))
    driveThrough(-500.0 to 0.0, 5_000.0 to 0.0)
    fix(at(5_000.0, 700.0))
    assertTrue(driveThrough(5_025.0 to 0.0, 7_000.0 to 0.0).all { it })
  }

  @Test
  fun aWarningFromAnEarlierTripIsForgotten() {
    fix(at(0.0), HazardAlert(camera("a", 500.0), 500.0))
    clock += 3 * 3_600_000
    assertNull(fix(at(0.0)))
  }

  @Test
  fun anExactPlaceIsShownBeforeTheZoneAroundIt() {
    val zone = zone(0.0 to 0.0, 5_000.0 to 0.0, 10_000.0 to 0.0)
    fix(at(1_000.0), HazardAlert(zone, 0.0, zoneLengthM = 9_000.0))
    assertEquals("police", fix(at(1_100.0), HazardAlert(camera("police", 1_500.0, HazardType.POLICE), 400.0)))
    assertEquals("zone", fix(at(1_520.0)))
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

    // Standing between two steps.
    val near = alert.copy(distanceM = 470.0)
    assertEquals(500, HazardWarning.of(near, 25.0, shown).distanceM)
    assertEquals(450, HazardWarning.of(near.copy(distanceM = 460.0), 25.0, shown).distanceM)

    // The same at half a kilometre of a zone.
    val sevenKm = HazardWarning.of(alert.copy(zoneLengthM = 6_510.0), null)
    assertEquals(7, sevenKm.zoneKm)
    assertEquals(sevenKm, HazardWarning.of(alert.copy(zoneLengthM = 6_490.0), null, sevenKm))
    assertEquals(6, HazardWarning.of(alert.copy(zoneLengthM = 6_390.0), null, sevenKm).zoneKm)

    val zone = HazardWarning.of(alert.copy(distanceM = 300.0, zoneLengthM = 6_900.0), null)
    assertNotNull(zone.zoneKm)
    assertEquals(zone, HazardWarning.of(alert.copy(distanceM = 0.0, zoneLengthM = 6_800.0), null))
  }
}

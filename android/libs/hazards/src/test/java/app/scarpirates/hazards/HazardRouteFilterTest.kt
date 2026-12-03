package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route-corridor behaviour of [HazardRouteFilter] (on-route vs no-route views + direction). */
class HazardRouteFilterTest {

  private fun hazard(id: String, lat: Double, lon: Double, heading: Int? = null) =
    Hazard(id = id, type = HazardType.FIXED_CAMERA, lat = lat, lon = lon, heading = heading,
           createdAt = "2026-01-01T00:00:00Z")

  // A ~2 km west->east route at lat 41.0 from lon 2.000 to 2.020 (travel bearing ~090).
  private val route = doubleArrayOf(41.0, 2.000, 41.0, 2.010, 41.0, 2.020)

  @Test
  fun emptyRouteKeepsEverything() {
    val all = listOf(hazard("a", 41.0, 2.005), hazard("b", 41.5, 2.9))
    assertEquals(2, HazardRouteFilter.filter(all, doubleArrayOf()).size)
    // A single point is not a route either.
    assertEquals(2, HazardRouteFilter.filter(all, doubleArrayOf(41.0, 2.0)).size)
  }

  @Test
  fun onRouteHazardIsKept() {
    val onRoute = hazard("a", 41.0, 2.005)
    val kept = HazardRouteFilter.filter(listOf(onRoute), route)
    assertEquals(listOf(onRoute), kept)
  }

  @Test
  fun farHazardIsDropped() {
    // ~1.1 km north of the route -> outside the 200 m corridor.
    val far = hazard("b", 41.010, 2.005)
    assertTrue(HazardRouteFilter.filter(listOf(far), route).isEmpty())
  }

  @Test
  fun distanceIsAboutRight() {
    // 0.001 deg of latitude ~ 111 m; within the corridor.
    val d = HazardRouteFilter.distanceMetersToPolyline(41.001, 2.005, route)
    assertTrue("expected ~111 m, got $d", d in 100.0..125.0)
    // Well off to the side (0.08 deg lon at 41 N ~ 6.7 km).
    val d2 = HazardRouteFilter.distanceMetersToPolyline(41.0, 2.100, route)
    assertTrue("expected >= 6 km, got $d2", d2 > 6_000.0)
  }

  @Test
  fun routeBearingAtNearestSegmentIsEastward() {
    val seg = HazardRouteFilter.nearestSegment(41.0, 2.005, route)!!
    assertTrue("expected ~090, got ${seg.bearingDeg}", seg.bearingDeg in 88.0..92.0)
    assertTrue(seg.distanceM < 5.0)
    // On the return leg of a 2-point out-and-back the bearing flips to ~270.
    val back = HazardRouteFilter.nearestSegment(41.0, 2.005, doubleArrayOf(41.0, 2.010, 41.0, 2.000))!!
    assertTrue("expected ~270, got ${back.bearingDeg}", back.bearingDeg in 268.0..272.0)
  }

  @Test
  fun sameDirectionCameraKept() {
    // Camera monitors eastbound traffic (heading 090) on an eastbound route: our side.
    val ours = hazard("a", 41.0, 2.005, heading = 90)
    assertEquals(listOf(ours), HazardRouteFilter.filter(listOf(ours), route))
  }

  @Test
  fun oppositeCarriagewayCameraDropped() {
    // Monitors westbound (heading 270) on an eastbound route: the other side of the road.
    val theirs = hazard("b", 41.0, 2.005, heading = 270)
    assertTrue(HazardRouteFilter.filter(listOf(theirs), route).isEmpty())
  }

  @Test
  fun unknownDirectionCameraKept() {
    // No heading -> side unknown -> cannot be proven opposite -> kept.
    val unknown = hazard("c", 41.0, 2.005, heading = null)
    assertEquals(listOf(unknown), HazardRouteFilter.filter(listOf(unknown), route))
  }

  @Test
  fun unknownDirectionCameraIsNeverDropped() {
    // No heading, either side of the road: kept (a missed radar costs a fine).
    val left = hazard("l", 41.00027, 2.005, heading = null)
    val right = hazard("r", 40.99973, 2.005, heading = null)
    assertEquals(listOf(left, right), HazardRouteFilter.filter(listOf(left, right), route))
  }

  @Test
  fun otherSideAnswerKeepsCameraButFlagsItGreen() {
    val cam = hazard("o", 41.00027, 2.005, heading = null)
    val answers = mapOf("o" to UserDirection.OPPOSITE)
    assertEquals(listOf(cam), HazardRouteFilter.filter(listOf(cam), route, overrides = answers))
    assertTrue(HazardRouteFilter.isOtherSide(cam, answers))
    assertFalse(HazardRouteFilter.isOtherSide(cam, emptyMap()))
  }

  @Test
  fun directionQuestionAskedUntilMySide() {
    val cam = hazard("q", 41.0, 2.005, heading = null)
    assertTrue(HazardRouteFilter.needsDirectionAnswer(cam, emptyMap()))
    assertTrue(HazardRouteFilter.needsDirectionAnswer(cam, mapOf("q" to UserDirection.UNSURE)))
    assertTrue(HazardRouteFilter.needsDirectionAnswer(cam, mapOf("q" to UserDirection.OPPOSITE)))
    assertFalse(HazardRouteFilter.needsDirectionAnswer(cam, mapOf("q" to UserDirection.OURS)))
    // Known heading: the data already says -> never asked.
    assertFalse(HazardRouteFilter.needsDirectionAnswer(hazard("h", 41.0, 2.005, heading = 90), emptyMap()))
  }

  @Test
  fun lateralSignIsLeftPositive() {
    assertTrue(HazardRouteFilter.nearestSegment(41.00027, 2.005, route)!!.lateralM > 25.0)
    assertTrue(HazardRouteFilter.nearestSegment(40.99973, 2.005, route)!!.lateralM < -25.0)
  }

  @Test
  fun cameraOnParallelRoadDropped() {
    // ~110 m south (right side) but outside the 60 m camera corridor.
    val parallel = hazard("p2", 40.999, 2.005, heading = 90)
    assertTrue(HazardRouteFilter.filter(listOf(parallel), route).isEmpty())
  }

  @Test
  fun overrideOursKeepsLeftSideCamera() {
    val left = hazard("l2", 41.00027, 2.005, heading = null)
    assertEquals(listOf(left), HazardRouteFilter.filter(listOf(left), route,
      overrides = mapOf("l2" to UserDirection.OURS)))
  }

  @Test
  fun perpendicularIsTheCutoff() {
    val seg = HazardRouteFilter.nearestSegment(41.0, 2.005, route)!!
    // 90 deg off the route bearing sits exactly on the cutoff -> kept.
    val edge = hazard("e", 41.0, 2.005, heading = ((seg.bearingDeg + 90.0) % 360.0).toInt())
    assertFalse(HazardRouteFilter.filter(listOf(edge), route).isEmpty())
    // Just past perpendicular -> dropped.
    val past = hazard("p", 41.0, 2.005, heading = ((seg.bearingDeg + 100.0) % 360.0).toInt())
    assertTrue(HazardRouteFilter.filter(listOf(past), route).isEmpty())
  }

  @Test
  fun headingDeltaWrapsAroundNorth() {
    assertEquals(20.0, HazardRouteFilter.headingDeltaDeg(350.0, 10.0), 1e-9)
    assertEquals(180.0, HazardRouteFilter.headingDeltaDeg(0.0, 180.0), 1e-9)
  }
}

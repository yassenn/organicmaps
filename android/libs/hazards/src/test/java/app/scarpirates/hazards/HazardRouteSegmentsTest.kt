package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardRouteSegmentsTest {
  private fun hazard(type: HazardType, lat: Double, lon: Double) =
    Hazard(id = "h", type = type, lat = lat, lon = lon, createdAt = "2026-01-01T00:00:00Z")

  // A ~840 m west→east route at 41°N: 0.01° of longitude.
  private val route = doubleArrayOf(41.0, 2.000, 41.0, 2.010)

  private fun metresBetween(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val mx = 111_320.0 * Math.cos(Math.toRadians(41.0))
    return Math.hypot((bLon - aLon) * mx, (bLat - aLat) * 111_320.0)
  }

  @Test
  fun emptyRouteYieldsNothing() {
    val r = HazardRouteSegments.build(listOf(hazard(HazardType.FIXED_CAMERA, 41.0, 2.005)), DoubleArray(0))
    assertEquals(0, r.linePointCounts.size)
    assertEquals(0, r.latlons.size)
  }

  @Test
  fun cameraOnRouteProducesBandOfCoverageLength() {
    val r = HazardRouteSegments.build(listOf(hazard(HazardType.FIXED_CAMERA, 41.0, 2.005)), route)
    assertEquals(1, r.linePointCounts.size)
    assertEquals(2, r.linePointCounts[0])
    // Band ends at the camera and spans `coverageFor(FIXED_CAMERA)` metres back (80 m).
    val len = metresBetween(r.latlons[0], r.latlons[1], r.latlons[2], r.latlons[3])
    assertTrue("band length was $len m", Math.abs(len - 80.0) < 2.0)
    // Ends at the camera longitude (points are [lat, lon], so lon of point 2 is index 3).
    assertEquals(2.005, r.latlons[3], 1e-4)
  }

  @Test
  fun cameraOffRouteProducesNoBand() {
    // 0.002° of latitude ≈ 222 m from the route: outside the 75 m corridor.
    val r = HazardRouteSegments.build(listOf(hazard(HazardType.FIXED_CAMERA, 41.002, 2.005)), route)
    assertEquals(0, r.linePointCounts.size)
  }

  @Test
  fun nonCameraHazardProducesNoBand() {
    val r = HazardRouteSegments.build(listOf(hazard(HazardType.POLICE, 41.0, 2.005)), route)
    assertEquals(0, r.linePointCounts.size)
  }
}
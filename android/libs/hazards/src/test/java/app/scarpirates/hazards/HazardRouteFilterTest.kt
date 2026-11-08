package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route-corridor behaviour of [HazardRouteFilter] (on-route vs no-route views). */
class HazardRouteFilterTest {

  private fun hazard(id: String, lat: Double, lon: Double) =
    Hazard(id = id, type = HazardType.FIXED_CAMERA, lat = lat, lon = lon, createdAt = "2026-01-01T00:00:00Z")

  // A ~2 km west->east route at lat 41.0 from lon 2.000 to 2.020.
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
}

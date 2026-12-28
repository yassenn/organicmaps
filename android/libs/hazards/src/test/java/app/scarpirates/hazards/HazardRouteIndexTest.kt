package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * The indexed corridor filter must keep exactly the hazards the full scan keeps, on routes the
 * size of a real Madrid -> Valencia drive, and do it faster.
 */
class HazardRouteIndexTest {
  /** A winding ~[km] km route from Madrid heading south-east, one point every ~25 m. */
  private fun windingRoute(km: Int, seed: Int): DoubleArray {
    val rnd = Random(seed)
    val points = km * 40
    val out = DoubleArray(points * 2)
    var lat = 40.4168
    var lon = -3.7038
    var bearing = 135.0
    for (p in 0 until points) {
      out[2 * p] = lat
      out[2 * p + 1] = lon
      bearing += rnd.nextDouble(-6.0, 6.0)
      val rad = Math.toRadians(bearing)
      lat += 25.0 * cos(rad) / 111_132.0
      lon += 25.0 * sin(rad) / (111_320.0 * cos(Math.toRadians(lat)))
    }
    return out
  }

  private fun hazardsAround(route: DoubleArray, count: Int, seed: Int): List<Hazard> {
    val rnd = Random(seed)
    val types = HazardType.entries
    return List(count) { n ->
      // Half right next to the route (on it, at the corridor edge, just outside), half anywhere.
      val p = rnd.nextInt(route.size / 2)
      val spread = if (n % 2 == 0) rnd.nextDouble(0.0, 0.004) else rnd.nextDouble(0.0, 0.4)
      Hazard(
        id = "h$n",
        type = types[n % types.size],
        lat = route[2 * p] + rnd.nextDouble(-spread, spread),
        lon = route[2 * p + 1] + rnd.nextDouble(-spread, spread),
        heading = if (n % 3 == 0) null else rnd.nextInt(360),
        createdAt = "2026-01-01T00:00:00Z",
      )
    }
  }

  private fun fullScan(hazards: List<Hazard>, route: DoubleArray): List<Hazard> {
    // No index: scans the whole route for every hazard.
    return hazards.filter { h ->
      val seg = HazardRouteFilter.nearestSegment(h.lat, h.lon, route) ?: return@filter true
      val limit = if (HazardRouteFilter.isCamera(h.type)) {
        minOf(HazardRouteFilter.DEFAULT_CORRIDOR_METERS, HazardRouteFilter.CAMERA_CORRIDOR_METERS)
      } else {
        HazardRouteFilter.DEFAULT_CORRIDOR_METERS
      }
      if (seg.distanceM > limit) return@filter false
      val heading = h.heading?.toDouble() ?: return@filter true
      val fits = { bearing: Double ->
        HazardRouteFilter.headingDeltaDeg(heading, bearing) <= HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG
      }
      // Turned down by the nearest segment: the route may cross or come back here the other way.
      fits(seg.bearingDeg) || (0..route.size - 4 step 2).any { i ->
        val one = HazardRouteFilter.nearestSegment(h.lat, h.lon, route.copyOfRange(i, i + 4))!!
        one.distanceM <= limit && HazardRouteFilter.headingDeltaDeg(one.bearingDeg, seg.bearingDeg) > 120.0 &&
          fits(one.bearingDeg)
      }
    }
  }

  @Test
  fun indexedFilterKeepsExactlyWhatTheFullScanKeeps() {
    for (seed in 1..4) {
      val route = windingRoute(60, seed)
      val hazards = hazardsAround(route, 1500, seed)
      val expected = fullScan(hazards, route)
      val actual = HazardRouteFilter.filter(hazards, route)
      assertEquals(expected.map { it.id }, actual.map { it.id })
      assertTrue(actual.isNotEmpty())
    }
  }

  @Test
  fun indexedNearestMatchesTheFullScanInsideTheRadius() {
    val route = windingRoute(30, 7)
    val index = HazardRouteFilter.RouteIndex(route)
    for (h in hazardsAround(route, 3000, 7)) {
      val full = HazardRouteFilter.nearestSegment(h.lat, h.lon, route)!!
      val near = index.nearestWithin(h.lat, h.lon, 200.0)
      if (full.distanceM <= 200.0) {
        assertEquals(full.distanceM, near!!.distanceM, 0.0)
        assertEquals(full.bearingDeg, near.bearingDeg, 0.0)
        assertEquals(full.lateralM, near.lateralM, 0.0)
      } else {
        assertEquals(null, near)
      }
    }
  }

  /** Timing for the route-speed report (printed, not asserted: CI machines vary). */
  @Test
  fun longRouteTiming() {
    val route = windingRoute(350, 11) // ~Madrid -> Valencia, 14k points
    val hazards = hazardsAround(route, 4000, 11)
    repeat(2) {
      fullScan(hazards, route)
      HazardRouteFilter.filter(hazards, route)
    }
    val t0 = System.nanoTime()
    val expected = fullScan(hazards, route)
    val t1 = System.nanoTime()
    val actual = HazardRouteFilter.filter(hazards, route)
    val t2 = System.nanoTime()
    assertEquals(expected.map { it.id }, actual.map { it.id })
    println("ScarPerf route filter, 350 km route, 4000 hazards: full scan ${(t1 - t0) / 1_000_000} ms, indexed ${(t2 - t1) / 1_000_000} ms")
  }
}

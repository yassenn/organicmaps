package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** F3 — active road closures are handed to the router as points to block. */
class RoadClosuresTest {
  private fun hazard(id: String, type: HazardType, lat: Double, lon: Double, line: List<List<Double>>? = null) =
    Hazard(id = id, type = type, lat = lat, lon = lon, createdAt = "2026-12-21T00:00:00Z", line = line)

  @Test
  fun onlyClosuresBecomeRouterBlocks() {
    val hazards = listOf(
      hazard("a", HazardType.CLOSURE, 40.1, -3.1),
      hazard("b", HazardType.ROADWORKS, 40.2, -3.2),
      hazard("c", HazardType.TRAFFIC_JAM, 40.3, -3.3),
      hazard("local-d", HazardType.CLOSURE, 40.4, -3.4),
    )
    val closures = RoadClosures.of(hazards, enabled = true)
    assertArrayEquals(doubleArrayOf(40.1, -3.1, 40.1, -3.1, 40.4, -3.4, 40.4, -3.4), closures.latLons, 0.0)
    assertArrayEquals(arrayOf("", ""), closures.roads)
  }

  @Test
  fun switchedOffClosuresBlockNothing() {
    val hazards = listOf(hazard("a", HazardType.CLOSURE, 40.1, -3.1))
    assertEquals(0, RoadClosures.of(hazards, enabled = false).latLons.size)
    assertEquals(0, RoadClosures.of(hazards, enabled = false).roads.size)
  }

  private val stretch = hazard("dgt-1", HazardType.CLOSURE, 40.1, -3.0, listOf(listOf(40.0, -3.0), listOf(40.2, -3.0)))
    .copy(road = "A-7")

  @Test
  fun aClosedStretchIsHandedOverWithItsEndsRoadAndDirection() {
    val closures = RoadClosures.of(listOf(stretch.copy(isBothWays = false), stretch.copy(isBothWays = true),
      stretch.copy(road = null)), enabled = true)
    val ends = doubleArrayOf(40.0, -3.0, 40.2, -3.0)
    assertArrayEquals(ends + ends + ends, closures.latLons, 0.0)
    assertArrayEquals(arrayOf("A-7", "A-7", ""), closures.roads)
    assertArrayEquals(intArrayOf(RoadClosures.ONE_WAY, RoadClosures.BOTH_WAYS, RoadClosures.UNKNOWN), closures.directions)
  }

  @Test
  fun endsAgainstTheDirectionOfTravelLeaveTheDirectionOpen() {
    val directions = RoadClosures.of(listOf(45, 180).flatMap { heading ->
      listOf(false, true).map { stretch.copy(heading = heading, isBothWays = it) }
    }, enabled = true).directions
    assertArrayEquals(intArrayOf(RoadClosures.ONE_WAY, RoadClosures.BOTH_WAYS, RoadClosures.UNKNOWN, RoadClosures.BOTH_WAYS), directions)
  }

  @Test
  fun theNearestClosureComesFirst() {
    val far = hazard("a", HazardType.CLOSURE, 42.0, -3.0)
    val near = hazard("b", HazardType.CLOSURE, 40.0, -3.0)
    assertEquals(40.0, RoadClosures.of(listOf(far, near), true, doubleArrayOf(39.9, -3.0)).latLons[0], 0.0)
    assertEquals(42.0, RoadClosures.of(listOf(far, near), true).latLons[0], 0.0)
  }
}

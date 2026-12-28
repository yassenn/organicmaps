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
    assertArrayEquals(doubleArrayOf(40.1, -3.1, 40.4, -3.4), RoadClosures.latLons(hazards, enabled = true), 0.0)
  }

  @Test
  fun switchedOffClosuresBlockNothing() {
    val hazards = listOf(hazard("a", HazardType.CLOSURE, 40.1, -3.1))
    assertEquals(0, RoadClosures.latLons(hazards, enabled = false).size)
  }

  @Test
  fun aClosedStretchBlocksItsEnds() {
    val hazards = listOf(hazard("dgt-1", HazardType.CLOSURE, 40.1, -3.1, listOf(listOf(40.0, -3.0), listOf(40.2, -3.2))))
    assertArrayEquals(
      doubleArrayOf(40.0, -3.0, 40.2, -3.2),
      RoadClosures.latLons(hazards, enabled = true),
      0.0,
    )
  }

  @Test
  fun aClosedStretchIsBlockedBetweenItsEndsWhereItsRoadRuns() {
    val closed = hazard("dgt-1", HazardType.CLOSURE, 40.01, -3.0, listOf(listOf(40.0, -3.0), listOf(40.02, -3.0))).copy(road = "N-340")
    // The road bends away in the second half: another road runs there.
    val asked = ArrayList<Double>()
    val points = RoadClosures.latLons(listOf(closed), enabled = true) { lat, _, bearing ->
      asked += bearing
      if (lat < 40.011) "N-340" else "CM-10"
    }
    assertArrayEquals(doubleArrayOf(40.0, -3.0, 40.02, -3.0, 40.004, -3.0, 40.008, -3.0), points, 1e-9)
    assertEquals(List(4) { 0.0 }, asked)
  }

  @Test
  fun withoutItsNumberAClosedStretchBlocksItsEndsOnly() {
    val closed = hazard("dgt-1", HazardType.CLOSURE, 40.01, -3.0, listOf(listOf(40.0, -3.0), listOf(40.02, -3.0)))
    assertEquals(4, RoadClosures.latLons(listOf(closed), enabled = true) { _, _, _ -> "N-340" }.size)
    assertEquals(4, RoadClosures.latLons(listOf(closed.copy(road = "N-340")), enabled = true) { _, _, _ -> "" }.size)
  }
}

package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for the 2026-12-17 audit. */
class BugAudit20261217Test {
  private fun hazard(
    id: String,
    type: HazardType,
    lat: Double,
    lon: Double,
    line: List<List<Double>>? = null,
    heading: Int? = null,
  ) = Hazard(
    id = id, type = type, lat = lat, lon = lon, heading = heading, createdAt = "2026-01-01T00:00:00Z",
    line = line,
  )

  // Route bending 90 degrees: north along lon 2.0 to 41.01, then east along lat 41.01.
  private val bendRoute = doubleArrayOf(41.000, 2.000, 41.010, 2.000, 41.010, 2.013)

  @Test
  fun bug1_tramoOnBendIsHighlightedEvenWhenItsMidpointIsOffTheRoute() {
    // Entry on the northbound leg, exit on the eastbound leg: the stored midpoint sits ~390 m
    // inside the bend, far outside the 60 m camera corridor.
    val entry = listOf(41.005, 2.000)
    val exit = listOf(41.010, 2.0066)
    val tramo = hazard(
      "dgt-x-mid", HazardType.FIXED_CAMERA, lat = (entry[0] + exit[0]) / 2, lon = (entry[1] + exit[1]) / 2,
      line = listOf(entry, exit),
    )
    val inView = listOf(tramo)
    val shown = HazardRouteFilter.filter(inView, bendRoute)
    assertTrue("midpoint is off the route, so the mark is filtered", shown.isEmpty())

    val r = HazardRouteHighlights.forRoute(inView, shown)
    assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_SECTION_CAMERA), r.kinds)
    assertArrayEquals(doubleArrayOf(41.005, 2.000, 41.010, 2.0066), r.latlons, 0.0)
  }

  @Test
  fun bug1_routeHighlightsHaveNoDuplicatesAndKeepPointJamsFromTheFilteredList() {
    val tramo = hazard("t", HazardType.FIXED_CAMERA, 41.005, 2.0, line = listOf(listOf(41.004, 2.0), listOf(41.006, 2.0)))
    val pointJam = hazard("j", HazardType.TRAFFIC_JAM, 41.008, 2.0)
    val farPointJam = hazard("k", HazardType.TRAFFIC_JAM, 41.5, 2.5)
    val r = HazardRouteHighlights.forRoute(listOf(tramo, pointJam, farPointJam), listOf(tramo, pointJam))
    assertArrayEquals(
      intArrayOf(HazardRouteHighlights.KIND_MODERATE_JAM, HazardRouteHighlights.KIND_SECTION_CAMERA),
      r.kinds,
    )
  }

  @Test
  fun bug2_roadClosedManagementTypeWinsOverCause() {
    val xml = javaClass.classLoader!!.getResourceAsStream("dgt/dgt_situation_sample.xml")!!.readBytes()
    val rows = DgtLiveFeed.parse(xml, DgtLiveFeed.SOURCE_DGT, "2026-11-17T10:00:00Z").associateBy { it.id }
    // cause roadMaintenance / infrastructureDamageObstruction, management type roadClosed.
    assertEquals(HazardType.CLOSURE, rows["dgt-live-5684393"]!!.type)
    assertEquals(HazardType.CLOSURE, rows["dgt-live-16676270"]!!.type)
    // Lane closures only narrow the road.
    assertEquals(HazardType.ROADWORKS, rows["dgt-live-21045344"]!!.type)
    assertEquals("closure", DgtLiveFeed.classify(null, "roadMaintenance", null, "carriagewayClosures"))
    assertEquals("roadworks", DgtLiveFeed.classify(null, "roadMaintenance", null, "laneClosures"))
  }
}

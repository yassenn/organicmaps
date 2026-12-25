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

    val r = HazardRouteHighlights.forRoute(inView, shown, bendRoute)
    assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_SECTION_CAMERA), r.kinds)
    assertArrayEquals(doubleArrayOf(41.005, 2.000, 41.010, 2.0066), r.latlons, 0.0)
  }

  @Test
  fun bug1_routeHighlightsHaveNoDuplicatesAndKeepPointJamsFromTheFilteredList() {
    val tramo = hazard("t", HazardType.FIXED_CAMERA, 41.005, 2.0, line = listOf(listOf(41.004, 2.0), listOf(41.006, 2.0)))
    val pointJam = hazard("j", HazardType.TRAFFIC_JAM, 41.008, 2.0)
    val farPointJam = hazard("k", HazardType.TRAFFIC_JAM, 41.5, 2.5)
    val r = HazardRouteHighlights.forRoute(listOf(tramo, pointJam, farPointJam), listOf(tramo, pointJam), bendRoute)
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

  private fun section(guid: String, road: String, from: List<Double>, to: List<Double>) = """
    <_0:predefinedLocation id="$guid"><_0:predefinedLocation xsi:type="_0:Linear"><_0:tpeglinearLocation>
      <_0:to><_0:pointCoordinates><_0:latitude>${to[0]}</_0:latitude><_0:longitude>${to[1]}</_0:longitude></_0:pointCoordinates></_0:to>
      <_0:from><_0:pointCoordinates><_0:latitude>${from[0]}</_0:latitude><_0:longitude>${from[1]}</_0:longitude></_0:pointCoordinates></_0:from>
    </_0:tpeglinearLocation><_0:referencePoint><_0:roadName><_0:value lang="es">$road</_0:value></_0:roadName></_0:referencePoint>
    </_0:predefinedLocation></_0:predefinedLocation>"""

  private fun feed(vararg sections: String) = (
    """<?xml version="1.0" encoding="UTF-8"?><d2LogicalModel xmlns="http://datex2.eu/schema/1_0/1_0" """ +
      """xmlns:_0="http://datex2.eu/schema/1_0/1_0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">""" +
      """<payloadPublication xsi:type="_0:PredefinedLocationsPublication"><_0:predefinedLocationSet id="S1">""" +
      sections.joinToString("") + "</_0:predefinedLocationSet></payloadPublication></d2LogicalModel>" +
      "<!-- pointCoordinates referencePoint -->"
    ).toByteArray()

  private fun lines(xml: ByteArray) =
    DgtCameraFeed.parse(xml, "2026-12-17T00:00:00Z").associate { it.id to it.line }

  // The two TF-5 sections exactly as DGT lists them: both north-east -> south-west, ~50 m apart.
  private val tf5aFrom = listOf(28.47246, -16.42673)
  private val tf5aTo = listOf(28.46436, -16.4397)
  private val tf5bFrom = listOf(28.47274, -16.42682)
  private val tf5bTo = listOf(28.46483, -16.43921)

  @Test
  fun bug3_tf5TwinOnTheLeftOfTravelIsReversed() {
    val a = section("GUID_CVM_165315", "TF-5", tf5aFrom, tf5aTo)
    val b = section("GUID_CVM_165308", "TF-5", tf5bFrom, tf5bTo)
    for (xml in listOf(feed(a, b), feed(b, a))) {
      val l = lines(xml)
      // Right-hand traffic: B (north-west) is the south-west-bound carriageway, A is on its left.
      assertEquals(listOf(tf5bFrom, tf5bTo), l["dgt-guid_cvm_165308-mid"])
      assertEquals(listOf(tf5aTo, tf5aFrom), l["dgt-guid_cvm_165315-mid"])
    }
  }

  @Test
  fun bug3_oppositeFarOrOtherRoadSectionsUntouched() {
    val a = section("GUID_A", "TF-5", tf5aFrom, tf5aTo)
    val twins = mapOf(
      "GUID_O" to section("GUID_O", "TF-5", tf5bTo, tf5bFrom),
      "GUID_R" to section("GUID_R", "TF-1", tf5bFrom, tf5bTo),
      "GUID_F" to section("GUID_F", "TF-5", listOf(28.57274, -16.42682), listOf(28.56483, -16.43921)),
    )
    for ((guid, twin) in twins) {
      val l = lines(feed(a, twin))
      assertEquals(guid, listOf(tf5aFrom, tf5aTo), l["dgt-guid_a-mid"])
    }
    assertEquals(listOf(tf5bTo, tf5bFrom), lines(feed(a, twins.getValue("GUID_O")))["dgt-guid_o-mid"])
  }

  @Test
  fun bug4_routeFilterUsesTheAlertHeadingTolerance() {
    // West -> east route (bearing ~090); cameras on it, monitoring 120 / 135 / 150 deg off.
    val route = doubleArrayOf(41.0, 2.000, 41.0, 2.010, 41.0, 2.020)
    val bearing = HazardRouteFilter.nearestSegment(41.0, 2.005, route)!!.bearingDeg
    fun cam(id: String, off: Double) =
      hazard(id, HazardType.FIXED_CAMERA, 41.0, 2.005, heading = Math.round((bearing + off) % 360.0).toInt())
    val kept = HazardRouteFilter.filter(listOf(cam("a", 120.0), cam("b", 134.0), cam("c", 150.0)), route)
    // The alert engine still warns up to 135 deg off, so the map must still show those cameras.
    assertEquals(listOf("a", "b"), kept.map { it.id })
    assertEquals(135.0, HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG, 0.0)
  }
}

package app.scarpirates.hazards

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests from the 2026-12-17 bug audit (dist/bug-audit-2026-12-17.md). Each test
 * reproduces a bug the user still reports; they are expected to FAIL until the fix lands.
 */
class BugAudit20261217Test {
  private val mPerDegLat = 111_132.0

  /** A gentle curve (3 km radius, 40 deg of arc, ~2.1 km): a typical tramo on a motorway bend. */
  private fun curvedRoute(): DoubleArray {
    val lat0 = 28.47
    val lon0 = -16.43
    val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat0))
    val r = 3000.0
    val out = ArrayList<Double>()
    for (i in 0..40) {
      val a = Math.toRadians(-20.0 + i)
      // Circle centred r metres south of (lat0, lon0): the arc bulges north.
      val east = r * sin(a)
      val north = r * cos(a) - r
      out.add(lat0 + north / mPerDegLat)
      out.add(lon0 + east / mPerDegLon)
    }
    return out.toDoubleArray()
  }

  /**
   * Bug 1 (Dec 6): tramo sections are never painted red. The section row sits at the CHORD
   * midpoint of its entry/exit (DgtCameraFeed / import_dgt.py), which on any bend is far off the
   * road, so the 60 m camera corridor in HazardRouteFilter drops it before
   * HazardRouteHighlights.build() ever sees it (HazardLayerController.pushToNative).
   */
  @Test
  fun tramoSectionOnABendSurvivesTheRouteFilterAndIsHighlighted() {
    val route = curvedRoute()
    val n = route.size
    val entry = listOf(route[0], route[1])
    val exit = listOf(route[n - 2], route[n - 1])
    val tramo = Hazard(
      id = "dgt-guid_cvm_test-mid",
      type = HazardType.FIXED_CAMERA,
      lat = (entry[0] + exit[0]) / 2,
      lon = (entry[1] + exit[1]) / 2,
      createdAt = "2026-10-11T15:58:25Z",
      road = "TF-5",
      line = listOf(entry, exit),
    )
    val shown = HazardRouteFilter.filter(
      listOf(tramo), route, HazardRouteFilter.DEFAULT_CORRIDOR_METERS,
      HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG, emptyMap(),
    )
    val highlights = HazardRouteHighlights.build(shown)
    assertEquals("tramo section must reach the route highlights", 1, highlights.kinds.size)
  }

  /**
   * Bug 5 (Nov 9): cameras with an approximate heading vanish (no red, no warning) on bends.
   * HazardAlertEngine already tolerates up to 135 deg (WRONG_WAY_DEG) but the route filter that
   * gates both the map and the alerts still cuts at 90 deg.
   */
  @Test
  fun routeFilterUsesTheSameWrongWayToleranceAsTheAlertEngine() {
    // West -> east route (bearing ~090); camera heading 200 = 110 deg off: a curve, not the
    // opposite carriageway.
    val route = doubleArrayOf(41.0, 2.000, 41.0, 2.010, 41.0, 2.020)
    val camera = Hazard(
      id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 41.0002, lon = 2.005, heading = 200,
      createdAt = "2026-01-01T00:00:00Z",
    )
    assertEquals(listOf(camera), HazardRouteFilter.filter(listOf(camera), route))
  }

  /**
   * Bug 2 (Dec 6): road closures never show. DGT v3 sends closures as
   * RoadOrCarriagewayOrLaneManagement records with roadOrCarriagewayOrLaneManagementType=roadClosed
   * and a causeType such as roadMaintenance; classify() returns on the causeType first, so every
   * closure becomes ROADWORKS. The sample feed holds two roadClosed records.
   */
  @Test
  fun dgtRoadClosedRecordsAreClosures() {
    val xml = javaClass.classLoader!!.getResourceAsStream("dgt/dgt_situation_sample.xml")!!.readBytes()
    val rows = DgtLiveFeed.parse(xml, DgtLiveFeed.SOURCE_DGT, "2026-12-17T00:00:00Z")
    assertEquals(2, rows.count { it.type == HazardType.CLOSURE })
  }

  /**
   * Bug 3 (Nov 22): the two TF-5 tramo sections both run NE -> SW in DGT's own list, so the
   * northbound carriageway is never painted (route_highlights drops sections that run against
   * the route). Two sections on the same road a few metres apart must run opposite ways.
   */
  @Test
  fun bundledTramoPairsOnTheSameRoadRunOppositeWays() {
    val asset = File("../../app/src/main/assets/hazards/spain.hazards")
    assertTrue("bundled snapshot not found at ${asset.absolutePath}", asset.isFile)
    val gson = HazardGson.create()
    val sections = GZIPInputStream(asset.inputStream()).bufferedReader().useLines { lines ->
      lines.drop(1).map { gson.fromJson(it, Hazard::class.java) }.filter { it.line != null }.toList()
    }
    fun bearing(h: Hazard): Double {
      val (a, b) = h.line!!.first()
      val (c, d) = h.line!!.last()
      return (Math.toDegrees(atan2((d - b) * cos(Math.toRadians(a)), c - a)) + 360) % 360
    }
    val sameWay = ArrayList<String>()
    for (i in sections.indices) for (j in i + 1 until sections.size) {
      val x = sections[i]
      val y = sections[j]
      if (x.road != y.road) continue
      val apartM = hypot((x.lat - y.lat) * mPerDegLat, (x.lon - y.lon) * mPerDegLat * cos(Math.toRadians(x.lat)))
      if (apartM > 200) continue
      if (HazardRouteFilter.headingDeltaDeg(bearing(x), bearing(y)) < 90) sameWay.add("${x.road}: ${x.id} / ${y.id}")
    }
    assertEquals(emptyList<String>(), sameWay)
  }
}

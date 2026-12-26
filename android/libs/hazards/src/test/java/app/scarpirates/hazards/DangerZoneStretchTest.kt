package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The official Moroccan motorway radar sections: 16 danger-zone rows in the shipped pack, two per
 * section (one per direction, the line reversed). Each is a stretch like the other zones: painted,
 * warned at its entry with its length, once per pass, and only for the carriageway it is for.
 * The routes here are straight lines between the rows' own two ends (the motorway itself is not in
 * the test data), and a line 3 km beside them for the parallel road.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class DangerZoneStretchTest {
  private val rows: List<Hazard> by lazy {
    val asset = File("../../app/src/main/assets/hazards/trip-es-ma.hazards")
    asset.inputStream().use { TripPack.read(it) }!!.rows.filter { it.type == HazardType.DANGER_ZONE && it.id.startsWith("ma-bo7052-") }
  }

  /** The decree names towns only; the number is OpenStreetMap's, where both ends lie on one motorway. */
  @Test
  fun fiveSectionsKnowTheirMotorwayAndTheOthersNone() {
    assertEquals(16, rows.size)
    val refs = rows.associate { it.id.removePrefix("ma-bo7052-") to WatchedZone.moroccanRefsIn(it.road!!).toSet() }
    val known = mapOf(
      "kenitra-moulaybousselham" to "A5", "larache-asilah" to "A5", "sidibouknadel-kenitra" to "A5",
      "skhirat-rabat" to "A1", "tetouan-fnideq" to "A7",
    )
    for ((id, found) in refs) assertEquals(id, setOfNotNull(known[id.dropLast(2)]), found)
    // Its own number proves the road; another motorway's does not (they have been renumbered), the shape decides then.
    val numbered = rows.first { it.id == "ma-bo7052-skhirat-rabat-0" }
    assertEquals(WatchedZone.RoadMatch.SAME, WatchedZone.roadMatch(numbered, "A1"))
    assertEquals(WatchedZone.RoadMatch.UNKNOWN, WatchedZone.roadMatch(numbered, "A5"))
  }

  /** Points every 200 m from [before] metres ahead of [a] to [after] metres past [b], moved [side] metres to the right. */
  private fun line(a: List<Double>, b: List<Double>, before: Double, after: Double, side: Double = 0.0): List<List<Double>> {
    val len = WatchedZone.meters(a[0], a[1], b[0], b[1])
    val perLon = 111_320.0 * Math.cos(Math.toRadians((a[0] + b[0]) / 2))
    val ux = (b[1] - a[1]) * perLon / len
    val uy = (b[0] - a[0]) * 111_132.0 / len
    val out = ArrayList<List<Double>>()
    var m = -before
    while (m <= len + after) {
      val x = ux * m + uy * side
      val y = uy * m - ux * side
      out.add(listOf(a[0] + y / 111_132.0, a[1] + x / perLon))
      m += 200.0
    }
    return out
  }

  private fun route(points: List<List<Double>>) = DoubleArray(points.size * 2) { points[it / 2][it % 2] }

  @Test
  fun theSixteenRowsAreEightSectionsWithOneRowPerDirection() {
    assertEquals(16, rows.size)
    assertTrue(rows.all { WatchedZone.isZone(it) && WatchedZone.isOneWay(it) && WatchedZone.isRadarStretch(it) })
    val pairs = rows.groupBy { it.id.substringBeforeLast("-") }
    assertEquals(8, pairs.size)
    for ((section, two) in pairs) {
      assertEquals(section, 2, two.size)
      assertEquals(section, two[0].line!!.first(), two[1].line!!.last())
      assertEquals(section, two[0].line!!.last(), two[1].line!!.first())
    }
    // A danger zone without a line stays a point.
    val point = rows[0].copy(id = "osm-n1", line = null)
    assertEquals(false, WatchedZone.isZone(point))
    assertEquals(0, HazardRouteHighlights.build(listOf(point)).kinds.size)
  }

  @Test
  fun aRouteAlongASectionPaintsAndKeepsTheRowOfItsDirectionOnly() {
    for (row in rows) {
      val (a, b) = WatchedZone.ends(row)!!
      val twin = rows.first { it.id != row.id && it.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }
      val along = route(line(a, b, 3_000.0, 3_000.0))
      val number = WatchedZone.moroccanRefsIn(row.road).firstOrNull()
      val roads = RouteRoads.parse("${along.size / 2 - 1}\t${number ?: "A5"}\n", along.size / 2 - 1)
      val shown = HazardRouteFilter.filter(listOf(row, twin), along, roads = roads)
      assertEquals(row.id, listOf(row.id), shown.map { it.id })
      val painted = HazardRouteHighlights.forRoute(listOf(row, twin), shown, along, roads)
      if (number == null) {
        // Six rows do not know their motorway's number: kept for the voice, not painted.
        assertEquals(row.id, 0, painted.kinds.size)
      } else {
        assertEquals(row.id, listOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), painted.kinds.toList())
        val paintedM = WatchedZone.meters(painted.latlons[0], painted.latlons[1], painted.latlons[2], painted.latlons[3])
        assertEquals(row.id, WatchedZone.lengthM(row), paintedM, 400.0)
      }
      // The same without the route's road numbers: the right direction's row, and no paint.
      val unknown = HazardRouteFilter.filter(listOf(row, twin), along)
      assertEquals(row.id, listOf(row.id), unknown.map { it.id })
      assertEquals(row.id, 0, HazardRouteHighlights.forRoute(listOf(row, twin), unknown, along).kinds.size)

      // The road 3 km beside it, from well before to well past the section: nothing kept, nothing painted.
      val len = WatchedZone.lengthM(row)
      val beside = route(line(a, b, 0.2 * len + 5_000.0, 0.2 * len + 5_000.0, side = 3_000.0))
      val none = HazardRouteFilter.filter(listOf(row, twin), beside)
      assertEquals(row.id + " beside", emptyList<String>(), none.map { it.id })
      assertEquals(row.id + " beside", 0, HazardRouteHighlights.forRoute(listOf(row, twin), none, beside).kinds.size)
    }
  }

  @Test
  fun aDriveAlongASectionWarnsOnceAtItsEntryForItsDirection() {
    for (row in rows) {
      val (a, b) = WatchedZone.ends(row)!!
      val twin = rows.first { it.id != row.id && it.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }
      val engine = HazardAlertEngine(HazardAlertThresholds())
      val alerts = ArrayList<HazardAlert>()
      val pts = line(a, b, 3_000.0, 3_000.0)
      val perLon = 111_320.0 * Math.cos(Math.toRadians(a[0]))
      val bearing = (Math.toDegrees(Math.atan2((b[1] - a[1]) * perLon, (b[0] - a[0]) * 111_132.0)) + 360.0) % 360.0
      var t = 1_798_200_000_000L
      for (p in pts) {
        engine.onLocation(HazardFix(p[0], p[1], bearing, 30.0), t, listOf(row, twin))?.let { alerts.add(it) }
        t += 6_700L
      }
      assertEquals(row.id + ": " + alerts.map { it.hazard.id }, listOf(row.id), alerts.map { it.hazard.id })
      assertEquals(row.id, WatchedZone.lengthM(row), alerts[0].zoneLengthM!!, 1.0)
      assertTrue(row.id, alerts[0].distanceM > 0)
      assertTrue(row.id, HazardAlertService.speech(alerts[0]).startsWith("Possible radar zone, next "))
    }
  }

  @Test
  fun withoutABearingTheOppositeCarriagewaysRowWaitsAtTheSectionsEnd() {
    for (row in rows) {
      val twin = rows.first { it.id != row.id && it.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }
      val (a, b) = WatchedZone.ends(row)!!
      // First fix of a trip 200 m past the section's far end, where the other direction's row begins.
      val past = line(a, b, 0.0, 400.0).last()
      val engine = HazardAlertEngine(HazardAlertThresholds())
      val first = engine.onLocation(HazardFix(past[0], past[1], null, 0.0), 1_798_200_000_000L, listOf(row, twin))
      assertEquals(row.id, null, first?.hazard?.id)
      // Once it moves on, away from the section: still nothing. Towards it: the row of that direction.
      val on = line(a, b, 0.0, 800.0).last()
      assertEquals(row.id, null, engine.onLocation(HazardFix(on[0], on[1], null, 20.0), 1_798_200_010_000L, listOf(row, twin))?.hazard?.id)
      assertEquals(row.id, twin.id, engine.onLocation(HazardFix(past[0], past[1], null, 20.0), 1_798_200_020_000L, listOf(row, twin))?.hazard?.id)
    }
  }

  @Test
  fun aKnownCameraAheadOnTheRouteSilencesTheSectionLikeAnyOtherRadarZone() {
    val context = org.robolectric.RuntimeEnvironment.getApplication()
    val row = rows.first()
    val (a, b) = WatchedZone.ends(row)!!
    val pts = line(a, b, 3_000.0, 3_000.0)
    val mid = pts[pts.size / 2]
    val camera = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = mid[0], lon = mid[1], createdAt = "2026-12-25T00:00:00Z")
    fun drive(vararg stored: Hazard): List<String> {
      context.deleteDatabase("hazards.db")
      val store = HazardStore(context)
      try { store.upsert(stored.toList()) } finally { store.close() }
      HazardAlertService.applyDistanceFactor(1f)
      var t = 1_798_200_000_000L
      return pts.mapNotNull { p ->
        t += 6_700L
        HazardAlertService.nextAlert(context, HazardFix(p[0], p[1], null, 30.0), route(pts), t)?.hazard?.id
      }
    }
    assertEquals(listOf(row.id), drive(row))
    assertEquals(listOf(camera.id), drive(row, camera))
  }

  @Test
  fun joiningASectionMidwayWarnsWithWhatIsLeftAndLeavingItSaysNothing() {
    val row = rows.first()
    val twin = rows.first { it.id != row.id && it.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }
    val (a, b) = WatchedZone.ends(row)!!
    val len = WatchedZone.lengthM(row)
    val engine = HazardAlertEngine(HazardAlertThresholds())
    val alerts = ArrayList<HazardAlert>()
    val perLon = 111_320.0 * Math.cos(Math.toRadians(a[0]))
    val bearing = (Math.toDegrees(Math.atan2((b[1] - a[1]) * perLon, (b[0] - a[0]) * 111_132.0)) + 360.0) % 360.0
    var t = 1_798_200_000_000L
    // The first fix is 10 km into the section; the drive goes on 3 km past its far end.
    for (p in line(a, b, -10_000.0, 3_000.0)) {
      engine.onLocation(HazardFix(p[0], p[1], bearing, 30.0), t, listOf(row, twin))?.let { alerts.add(it) }
      t += 6_700L
    }
    assertEquals(alerts.map { it.hazard.id }.toString(), listOf(row.id), alerts.map { it.hazard.id })
    assertEquals(len - 10_000.0, alerts[0].zoneLengthM!!, 300.0)
    // Another danger zone that comes as a stretch keeps the words "Danger zone".
    val other = row.copy(id = "osm-w5")
    assertTrue(HazardAlertService.speech(HazardAlert(other, 400.0, zoneLengthM = 5_000.0)).startsWith("Danger zone 400 meters ahead"))
    assertEquals(false, WatchedZone.isRadarStretch(other))
  }

  @Test
  fun aRoadBesideASectionsEndThatIsNoMotorwayIsAnotherRoad() {
    for (row in rows) {
      val (a, b) = WatchedZone.ends(row)!!
      // The national road passes 100 m from the section's start and then runs along it, 300 m to the side.
      val pts = line(a, b, 3_000.0, 0.0, side = 100.0).take(16) + line(a, b, -1_000.0, 3_000.0, side = 300.0)
      val r = route(pts)
      val national = RouteRoads.parse("${pts.size - 1}\tRN1\n", pts.size - 1)
      assertEquals(row.id, emptyList<Hazard>(), HazardRouteFilter.filter(listOf(row), r, roads = national))
      val motorway = RouteRoads.parse("${pts.size - 1}\tRN1;A501\n", pts.size - 1)
      assertEquals(row.id, listOf(row), HazardRouteFilter.filter(listOf(row), r, roads = motorway))
      // Motorways were renumbered: another motorway's number proves nothing, only a road without one does.
      assertEquals(row.id, false, WatchedZone.onOtherRoad(row, "A1"))
      assertEquals(row.id, false, WatchedZone.onOtherRoad(row, "Autoroute Port Tanger Med - Rabat"))
      assertEquals(row.id, true, WatchedZone.onOtherRoad(row, "RN1"))
    }
  }

  @Test
  fun theSectionsAreShownSwitchedAndSpokenAsPossibleRadarZones() {
    for (row in rows) {
      assertEquals(HazardType.POSSIBLE_RADAR, WatchedZone.shownType(row))
      assertEquals("never the driver's own hazard recording", null, HazardPrompts.promptKey(row))
    }
    // France's danger zones stay what they are.
    val french = rows[0].copy(id = "fr-dz-2000-1-2", line = null)
    assertEquals(HazardType.DANGER_ZONE, WatchedZone.shownType(french))
    assertEquals(app.scarpirates.voice.CustomPromptKey.HAZARD, HazardPrompts.promptKey(french))
    val settings = HazardSettings(org.robolectric.RuntimeEnvironment.getApplication())
    settings.setTypeEnabled(HazardType.DANGER_ZONE, false)
    assertEquals(listOf(rows[0]), HazardLayerController.enabledOnly(listOf(rows[0], french), settings))
    settings.setTypeEnabled(HazardType.DANGER_ZONE, true)
    settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, false)
    assertEquals(listOf(french), HazardLayerController.enabledOnly(listOf(rows[0], french), settings))
    settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, true)
  }
}

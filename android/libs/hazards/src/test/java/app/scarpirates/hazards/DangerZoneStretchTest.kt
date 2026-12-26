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
 * 14 rows come with the line of their own carriageway, two with their ends only. Every rule is
 * checked twice: on [chords], the 16 rows cut down to their two ends, along straight lines between
 * them, and on the rows as shipped along their own lines; a line 3 km beside is the parallel road.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class DangerZoneStretchTest {
  private val rows: List<Hazard> by lazy {
    val asset = File("../../app/src/main/assets/hazards/trip-es-ma.hazards")
    asset.inputStream().use { TripPack.read(it) }!!.rows.filter { it.type == HazardType.DANGER_ZONE && it.id.startsWith("ma-bo7052-") }
  }

  private val chords by lazy { rows.map { it.copy(line = listOf(it.line!!.first(), it.line!!.last())) } }

  private fun twinOf(row: Hazard, all: List<Hazard>) =
    all.first { it.id != row.id && it.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }

  /** The decree names towns only; the number is OpenStreetMap's, of both where it changes on the way. */
  @Test
  fun everySectionKnowsItsMotorwayAndTheOneOverTwoKnowsBoth() {
    assertEquals(16, rows.size)
    val refs = rows.associate { it.id.removePrefix("ma-bo7052-") to WatchedZone.moroccanRefsIn(it.road!!).toSet() }
    val known = mapOf(
      "kenitra-moulaybousselham" to "A5", "larache-asilah" to "A5", "sidibouknadel-kenitra" to "A5",
      "skhirat-rabat" to "A1", "tetouan-fnideq" to "A7", "moulaybousselham-larache" to "A5", "tangermed-tanger" to "A5",
    )
    for ((id, found) in refs) assertEquals(id, known[id.dropLast(2)]?.let { setOf(it) } ?: setOf("A5", "A501"), found)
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
      // One begins where the other ends: beside it, on the other carriageway.
      for ((from, to) in listOf(two[0] to two[1], two[1] to two[0])) {
        val (a, b) = from.line!!.first() to to.line!!.last()
        assertTrue(section, WatchedZone.meters(a[0], a[1], b[0], b[1]) <= if (from.line!!.size == 2) 0.0 else 100.0)
      }
      // The two directions keep apart: neither is the other one's line turned round.
      if (two[0].line!!.size > 2) assertTrue(section, two[0].line != two[1].line!!.reversed())
    }
    // A danger zone without a line stays a point.
    val point = rows[0].copy(id = "osm-n1", line = null)
    assertEquals(false, WatchedZone.isZone(point))
    assertEquals(0, HazardRouteHighlights.build(listOf(point)).kinds.size)
  }

  @Test
  fun aRouteAlongASectionPaintsAndKeepsTheRowOfItsDirectionOnly() {
    for (row in chords) {
      val (a, b) = WatchedZone.ends(row)!!
      val twin = twinOf(row, chords)
      val along = route(line(a, b, 3_000.0, 3_000.0))
      val number = WatchedZone.moroccanRefsIn(row.road).firstOrNull()
      val roads = RouteRoads.parse("${along.size / 2 - 1}\t${number ?: "A5"}\n", along.size / 2 - 1)
      val shown = HazardRouteFilter.filter(listOf(row, twin), along, roads = roads)
      assertEquals(row.id, listOf(row.id), shown.map { it.id })
      val painted = HazardRouteHighlights.forRoute(listOf(row, twin), shown, along, roads)
      if (number == null) {
        // Two rows do not know their motorway's number: kept for the voice, not painted.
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
    for (row in chords) {
      val (a, b) = WatchedZone.ends(row)!!
      val twin = twinOf(row, chords)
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

  /** The way along [line], a point every 50 m at least, from 3 km before it to 3 km after, straight on. */
  private fun wayAlong(line: List<List<Double>>, northM: Double = 0.0, eastM: Double = 0.0): List<List<Double>> {
    fun on(from: List<Double>, to: List<Double>, m: Double): List<Double> {
      val t = m / WatchedZone.meters(from[0], from[1], to[0], to[1])
      return listOf(from[0] + t * (to[0] - from[0]), from[1] + t * (to[1] - from[1]))
    }
    val corners = listOf(on(line[1], line[0], WatchedZone.meters(line[0][0], line[0][1], line[1][0], line[1][1]) + 3_000.0)) + line +
      listOf(line[line.size - 2].let { on(it, line.last(), WatchedZone.meters(it[0], it[1], line.last()[0], line.last()[1]) + 3_000.0) })
    val out = ArrayList<List<Double>>()
    for (k in 1 until corners.size) {
      val len = WatchedZone.meters(corners[k - 1][0], corners[k - 1][1], corners[k][0], corners[k][1])
      val steps = maxOf(1, Math.ceil(len / 50.0).toInt())
      for (i in 0 until steps) out.add(on(corners[k - 1], corners[k], len * i / steps))
    }
    out.add(corners.last())
    return out.map { listOf(it[0] + northM / 111_132.0, it[1] + eastM / (111_320.0 * Math.cos(Math.toRadians(it[0])))) }
  }

  private fun bearing(a: List<Double>, b: List<Double>) = WatchedZone.project(a[0], a[1], b[0], b[1], a[0], a[1]).bearingDeg

  @Test
  fun aRouteAlongTheRealCarriagewayPaintsAndKeepsTheRowOfItsDirectionOnly() {
    val traced = rows.filter { it.line!!.size > 2 }
    assertEquals(14, traced.size)
    for (row in traced) {
      val twin = twinOf(row, rows)
      val way = wayAlong(row.line!!)
      val along = route(way)
      val own = WatchedZone.moroccanRefsIn(row.road).single()
      // Its own number, no number at all, another motorway's: the line of the very road tells.
      for (ref in listOf(own, "", "A9")) {
        val roads = RouteRoads.parse("${along.size / 2 - 1}\t$ref\n", along.size / 2 - 1)
        val shown = HazardRouteFilter.filter(listOf(row, twin), along, roads = roads)
        assertEquals("${row.id} '$ref'", listOf(row.id), shown.map { it.id })
        val painted = HazardRouteHighlights.forRoute(listOf(row, twin), shown, along, roads)
        assertEquals("${row.id} '$ref'", listOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), painted.kinds.toList())
        val s = RoutePath(along, roads).passesOver(row).single()
        assertEquals("${row.id} '$ref'", 3_000.0, s.first().startM, 100.0)
        assertEquals("${row.id} '$ref'", WatchedZone.lengthM(row), s.last().endM - s.first().startM, 200.0)
      }
      // The national road on the same ground is another road; so is any road that keeps 3 km away.
      val national = RouteRoads.parse("${along.size / 2 - 1}\tRN1\n", along.size / 2 - 1)
      assertEquals(row.id, emptyList<String>(), HazardRouteFilter.filter(listOf(row, twin), along, roads = national).map { it.id })
      val across = Math.toRadians(bearing(row.line!!.first(), row.line!!.last()) + 90)
      val beside = route(wayAlong(row.line!!, 3_000 * Math.cos(across), 3_000 * Math.sin(across)))
      assertEquals(row.id + " beside", emptyList<String>(), HazardRouteFilter.filter(listOf(row, twin), beside).map { it.id })
    }
  }

  @Test
  fun aDriveAlongTheRealCarriagewayWarnsOnceAtItsEntryForItsDirection() {
    for (row in rows.filter { it.line!!.size > 2 }) {
      val engine = HazardAlertEngine(HazardAlertThresholds())
      val alerts = ArrayList<HazardAlert>()
      val way = wayAlong(row.line!!)
      var t = 1_798_200_000_000L
      for (k in 1 until way.size) {
        t += 1_700L
        engine.onLocation(HazardFix(way[k][0], way[k][1], bearing(way[k - 1], way[k]), 30.0), t, rows)?.let { alerts.add(it) }
      }
      // The next section may begin where this one ends.
      val mine = alerts.filter { it.hazard.id.substringBeforeLast("-") == row.id.substringBeforeLast("-") }
      assertEquals(row.id + ": " + alerts.map { it.hazard.id }, listOf(row.id), mine.map { it.hazard.id })
      assertEquals(row.id, WatchedZone.lengthM(row), mine[0].zoneLengthM!!, 1.0)
      assertTrue(row.id, mine[0].distanceM > 0)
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
    for (row in chords) {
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

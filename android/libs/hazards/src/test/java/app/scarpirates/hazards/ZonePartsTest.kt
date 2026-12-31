package app.scarpirates.hazards

import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a route is told about a zone, part by part: which parts are painted, and when the one warning comes. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ZonePartsTest {
  private val context get() = RuntimeEnvironment.getApplication()

  /** 12 km due north from (40.0, -3.0), known by its two ends only. */
  private val zone = Hazard(
    id = "dgt-invive-2-mid", type = HazardType.MOBILE_CAMERA, lat = 40.054, lon = -3.0, createdAt = "2026-12-25T00:00:00Z",
    road = "N-340", line = listOf(at(0.0), at(12.0)),
  )

  private fun at(northKm: Double, eastKm: Double = 0.0) =
    listOf(40.0 + northKm / 111.132, -3.0 + eastKm / (111.32 * Math.cos(Math.toRadians(40.0))))

  private val packRows by lazy { File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }

  @Before
  fun freshEngine() = HazardAlertService.applyDistanceFactor(1f)

  /** Straight pieces through [corners], a point every 100 m. */
  private fun route(vararg corners: List<Double>): DoubleArray {
    val out = ArrayList<Double>()
    for (k in 0 until corners.size - 1) {
      val a = corners[k]
      val b = corners[k + 1]
      val steps = maxOf(1, Math.round(WatchedZone.meters(a[0], a[1], b[0], b[1]) / 100.0).toInt())
      for (i in 0 until steps) for (c in 0..1) out.add(a[c] + (b[c] - a[c]) * i / steps)
    }
    out.addAll(corners.last())
    return out.toDoubleArray()
  }

  private fun cumulative(route: DoubleArray) = DoubleArray(route.size / 2).also { c ->
    for (i in 1 until c.size) c[i] = c[i - 1] + WatchedZone.meters(route[2 * i - 2], route[2 * i - 1], route[2 * i], route[2 * i + 1]) / 1000.0
  }

  /** Road numbers up to each km from the route's start; the last one runs to its end. */
  private fun roads(route: DoubleArray, vararg upTo: Pair<Double, String>): RouteRoads {
    val c = cumulative(route)
    var last = 0
    val text = StringBuilder()
    for ((k, p) in upTo.withIndex()) {
      val end = if (k == upTo.size - 1) c.size - 1 else c.indexOfFirst { it >= p.first - 0.01 }
      text.append("${end - last}\t${p.second}\n")
      last = end
    }
    return RouteRoads.parse(text.toString(), c.size - 1)!!
  }

  private fun shown(route: DoubleArray, roads: RouteRoads?, z: Hazard) = HazardRouteFilter.filter(listOf(z), route, roads = roads).isNotEmpty()

  /** The painted parts as (from km, to km) along the route. */
  private fun painted(route: DoubleArray, roads: RouteRoads?, z: Hazard = zone): List<Pair<Double, Double>> {
    val r = HazardRouteHighlights.forRoute(listOf(z), HazardRouteFilter.filter(listOf(z), route, roads = roads), route, roads)
    val c = cumulative(route)
    fun km(k: Int) = c[c.indices.minByOrNull { WatchedZone.meters(route[2 * it], route[2 * it + 1], r.latlons[k], r.latlons[k + 1]) }!!]
    return r.kinds.indices.map { minOf(km(4 * it), km(4 * it + 2)) to maxOf(km(4 * it), km(4 * it + 2)) }.sortedBy { it.first }
  }

  private fun assertParts(label: String, want: List<Pair<Double, Double>>, got: List<Pair<Double, Double>>) {
    assertEquals("$label: $got", want.size, got.size)
    for ((w, g) in want.zip(got)) {
      assertEquals("$label: $got", w.first, g.first, 0.15)
      assertEquals("$label: $got", w.second, g.second, 0.15)
    }
  }

  /** Every warning of a drive along [route] from [fromKm], as (km along the route, warning). */
  private fun drive(route: DoubleArray, roads: RouteRoads?, fromKm: Double = 0.0, rows: List<Hazard> = listOf(zone)): List<Pair<Double, HazardAlert>> {
    HazardAlertService.reset()
    context.deleteDatabase("hazards.db")
    val store = HazardStore(context)
    try { store.upsert(rows) } finally { store.close() }
    val c = cumulative(route)
    var t = 1_798_200_000_000L
    return c.indices.filter { c[it] >= fromKm }.mapNotNull { i ->
      t += 4_000L
      HazardAlertService.nextAlert(context, HazardFix(route[2 * i], route[2 * i + 1], null, 25.0), route, t, roads = roads)?.let { c[i] to it }
    }
  }

  // ---- a: nothing to read and no end on the route: only a road close to the zone's line ----

  @Test
  fun anUnnumberedTripInsideTheZonesWideShapeButFarFromItsLineIsSilent() {
    for (east in listOf(0.7, 1.5, 2.5, -2.0)) {
      val trip = route(at(5.0, east), at(7.0, east))
      assertEquals("$east km beside", false, shown(trip, null, zone))
      assertEquals("$east km beside, zone without a number", false, shown(trip, roads(trip, 9.0 to "A-7"), zone.copy(road = null)))
    }
    // Close to the line at first, then away from it: not a road that keeps to the zone.
    assertEquals(false, shown(route(at(4.0, 0.3), at(6.0, 0.3), at(7.0, 1.5)), null, zone))
    val close = route(at(5.0, 0.45), at(7.0, 0.45))
    assertEquals(true, shown(close, null, zone))
    assertEquals(emptyList<Any>(), painted(close, null))
    assertEquals(1, drive(close, null).size)
  }

  @Test
  fun shortUnnumberedTripsThatStartAwayFromEveryZoneAreSeldomAnnounced() {
    val zones = packRows.filter { WatchedZone.isZone(it) }
    val points = packRows.filter { it.line == null }
    val random = Random(20261226L)
    val trips = 3_000
    var announced = 0
    // Many of the pack's cameras stand on a watched road: a trip that starts there may well be on the zone.
    var away = 0
    var announcedAway = 0
    val cases = ArrayList<String>()
    repeat(trips) {
      val p = points[random.nextInt(points.size)]
      val deg = Math.toRadians(random.nextDouble() * 360.0)
      val trip = DoubleArray(42) { i ->
        val m = 100.0 * (i / 2)
        if (i % 2 == 0) p.lat + m * Math.cos(deg) / 111_132.0 else p.lon + m * Math.sin(deg) / (111_320.0 * Math.cos(Math.toRadians(p.lat)))
      }
      val near = zones.filter { z -> LineBounds.of(z)!!.let { b -> p.lat > b[0] - 0.4 && p.lat < b[1] + 0.4 && p.lon > b[2] - 0.5 && p.lon < b[3] + 0.5 } }
      val startsAway = near.none { WatchedZone.distanceM(it, p.lat, p.lon) <= 500.0 }
      if (startsAway) away++
      val said = HazardRouteFilter.filter(near, trip)
      if (said.isEmpty()) return@repeat
      announced++
      if (startsAway) {
        announcedAway++
        cases.add("${p.id} ${Math.round(Math.toDegrees(deg))} deg: ${said.map { it.id }}")
      }
    }
    println("SHARE away from zones $announcedAway of $away; all trips $announced of $trips; cases $cases")
    assertTrue("only $away trips start away from the zones", away > trips / 2)
    assertTrue("$announcedAway of $away: $cases", announcedAway * 100 <= away)
  }

  // ---- b: every part on the zone's road, one warning ----

  @Test
  fun everyPartOnTheZonesRoadIsPaintedAndTheZoneSpeaksOnce() {
    val route = route(at(-2.0), at(16.0))
    val r = roads(route, 6.0 to "N-340", 7.0 to "A-7", 18.0 to "N-340")
    assertParts("4 km, 1 km off, 7 km", listOf(2.0 to 6.0, 7.0 to 14.0), painted(route, r))
    val said = drive(route, r)
    assertEquals(said.map { it.first }.toString(), 1, said.size)
    assertTrue("at the first part: km ${said[0].first}", said[0].first in 1.0..2.0)
    // A long way off between two parts, well clear of the first one: still one pass, one warning.
    val far = roads(route, 3.0 to "N-340", 11.0 to "A-7", 18.0 to "N-340")
    assertParts("1 km, 8 km off, 3 km", listOf(2.0 to 3.0, 11.0 to 14.0), painted(route, far))
    assertEquals(1, drive(route, far).size)
  }

  @Test
  fun aTripThatStartsBetweenTwoPartsIsWarnedAtTheNextOne() {
    val route = route(at(-2.0), at(16.0))
    val r = roads(route, 5.0 to "N-340", 9.0 to "A-7", 18.0 to "N-340")
    val said = drive(route, r, fromKm = 6.0)
    assertEquals(said.map { it.first }.toString(), 1, said.size)
    assertTrue("before the second part: km ${said[0].first}", said[0].first in 8.0..9.1)
    assertEquals(5_000.0, said[0].second.zoneLengthM!!, 200.0)
  }

  // ---- c: what counts is road that really carries the number ----

  @Test
  fun aFewMetresWithTheNumberOnBothSidesOfAGapProveNothing() {
    val route = route(at(-2.0), at(16.0))
    val scraps = roads(route, 4.0 to "", 4.1 to "N-340", 9.0 to "", 9.1 to "N-340", 18.0 to "")
    assertEquals(emptyList<Any>(), painted(route, scraps))
    assertEquals("spoken: nothing says it is another road", 1, drive(route, scraps).size)
    // 100 m after a long gap is not what the gap leads to; a real drive on both sides is.
    assertParts("scrap after", listOf(2.0 to 5.0), painted(route, roads(route, 5.0 to "N-340", 9.0 to "", 9.1 to "N-340", 18.0 to "")))
    assertParts("tunnel", listOf(2.0 to 14.0), painted(route, roads(route, 5.0 to "N-340", 9.0 to "", 18.0 to "N-340")))
  }

  // ---- d: another Moroccan motorway's number ----

  @Test
  fun anotherMotorwaysNumberIsNoGapInAMoroccanSection() {
    val traced = packRows.first { it.id == "ma-bo7052-skhirat-rabat-0" }
    val (a, b) = WatchedZone.ends(traced)!!
    val row = traced.copy(line = listOf(a, b)) // known by its two ends only
    val route = route(a, b)
    val km = cumulative(route).last()
    for (off in listOf(0.3, 5.0)) {
      val r = roads(route, 5.0 to "A1", 5.0 + off to "A5", 99.0 to "A1")
      assertParts("$off km on the A5", listOf(0.0 to 5.0, 5.0 + off to km), painted(route, r, row))
    }
    val other = roads(route, 99.0 to "A5")
    assertEquals(true, shown(route, other, row))
    assertEquals(emptyList<Any>(), painted(route, other, row))
    // With the line of its own road no number is needed, and another motorway's is no gap either.
    val along = route(*traced.line!!.toTypedArray())
    val alongKm = cumulative(along).last()
    for (r in listOf(roads(along, 5.0 to "A1", 10.0 to "A5", 99.0 to "A1"), roads(along, 99.0 to "A5"))) {
      assertParts("along its line", listOf(0.0 to alongKm), painted(along, r, traced))
    }
  }

  // ---- e: a zone with its road's own line ----

  @Test
  fun aZoneWithItsOwnLineIsPaintedOnlyWhereTheRouteFollowsIt() {
    // The road goes 1 km north, swings out 1 km to the east and back, and goes on 1 km north.
    val corners = listOf(at(0.0), at(1.0), at(2.0, 1.0), at(3.0), at(4.0))
    val drawn = Hazard(id = "ma-bo7052-row-1", type = HazardType.POSSIBLE_RADAR, lat = at(2.0)[0], lon = -3.0,
      createdAt = "2026-12-25T00:00:00Z", road = "N8", line = corners)
    val straight = route(at(-1.0), at(5.0))
    assertParts("the short cut", listOf(1.0 to 2.05, 3.95 to 5.0), painted(straight, null, drawn))
    val along = route(at(-1.0), *corners.toTypedArray(), at(5.0))
    val km = cumulative(along).last()
    assertParts("the road itself", listOf(1.0 to km - 1.0), painted(along, null, drawn))
  }

  // ---- f: numbers that name no road ----

  @Test
  fun kilometrePostsAndEuropeanNumbersAreNoProofOfAnotherRoad() {
    for (text in listOf("KM5", "KM-12", "PK-7", "E-15", "E15", "E-5;E-15")) {
      assertEquals(text, emptySet<String>(), WatchedZone.refsIn(text))
      assertEquals(text, false, WatchedZone.onOtherRoad(zone, text))
    }
    assertEquals(setOf("A-7"), WatchedZone.refsIn("A-7;E-15"))
    assertEquals(true, WatchedZone.onOtherRoad(zone, "A-7;E-15"))
  }

  // ---- passes: out and back is two of them, a gap on the way is not ----

  /** From [fromKm] on the zone's axis to 40 km north and back to 2 km south, the way back [apart] km to the east. */
  private fun outAndBack(apart: Double, fromKm: Double = -2.0) = route(at(fromKm), at(40.0), at(40.0, apart), at(-2.0, apart))

  private fun assertPasses(label: String, wantKm: List<Double>, got: List<Pair<Double, HazardAlert>>) {
    val text = "$label: ${got.map { "km ${it.first}: ${it.second.zoneLengthM}" }}"
    assertEquals(text, wantKm.size, got.size)
    for ((w, g) in wantKm.zip(got)) assertEquals(text, w * 1000, g.second.zoneLengthM!!, 300.0)
  }

  @Test
  fun outAndBackOverAZoneIsTwoPassesEachWithItsOwnWarningAndLength() {
    for (apart in listOf(0.02, 0.0)) for (numbered in listOf(true, false)) {
      val trip = outAndBack(apart)
      val r = if (numbered) roads(trip, 999.0 to "N-340") else null
      val label = "$apart km apart, numbered $numbered"
      val said = drive(trip, r)
      assertPasses(label, listOf(12.0, 12.0), said)
      assertTrue(label + said.map { it.first }, said[0].first < 2.0 && said[1].first in 68.0..70.5)
      assertEquals(label, if (numbered) 2 else 0, HazardRouteHighlights.forRoute(listOf(zone), listOf(zone), trip, r).kinds.size)
    }
  }

  @Test
  fun aTripThatStartsInsideAndComesBackIsTwoPasses() {
    for (apart in listOf(0.02, 0.0)) {
      val trip = outAndBack(apart, fromKm = 4.0)
      assertPasses("$apart", listOf(8.0, 12.0), drive(trip, roads(trip, 999.0 to "N-340")))
    }
  }

  @Test
  fun turningBackInsideTheZoneOrAtItsEndStartsANewPass() {
    for (turn in listOf(7.0, 12.0)) for (apart in listOf(0.02, 0.0)) {
      val trip = route(at(-2.0), at(turn), at(turn, apart), at(-2.0, apart))
      val said = drive(trip, roads(trip, 999.0 to "N-340"))
      assertPasses("turn at $turn, $apart", listOf(turn, turn), said)
      assertTrue("turn at $turn, $apart: ${said.map { it.first }}", said[1].first in turn + 1.9..turn + 2.6)
    }
  }

  @Test
  fun aZoneWhoseEndsLieOnDifferentCarriagewaysIsStillTwoShortPasses() {
    val crossed = zone.copy(line = listOf(at(0.0), at(12.0, 0.02)))
    val trip = outAndBack(0.02)
    val r = roads(trip, 999.0 to "N-340")
    assertPasses("crossed", listOf(12.0, 12.0), drive(trip, r, rows = listOf(crossed)))
    assertParts("crossed", listOf(2.0 to 14.0, 70.0 to 82.0), painted(trip, r, crossed))
  }

  @Test
  fun aOneWaySectionSpeaksOnItsOwnCarriagewayOnly() {
    val there = Hazard(id = "ma-bo7052-test-0", type = HazardType.DANGER_ZONE, lat = at(6.0)[0], lon = -3.0,
      createdAt = "2026-12-25T00:00:00Z", road = "A1", line = listOf(at(0.0), at(12.0)))
    val back = there.copy(id = "ma-bo7052-test-1", line = there.line!!.reversed())
    for (apart in listOf(0.02, 0.0)) {
      val trip = outAndBack(apart)
      val said = drive(trip, roads(trip, 999.0 to "A1"), rows = listOf(there, back))
      assertPasses("$apart", listOf(12.0, 12.0), said)
      assertEquals(listOf(there.id, back.id), said.map { it.second.hazard.id })
    }
  }

  @Test
  fun aCameraFarAwayOnTheTripDoesNotSilenceTheZone() {
    val drawn = Hazard(id = "ma-bo7052-row-1", type = HazardType.POSSIBLE_RADAR, lat = at(4.0)[0], lon = -3.0,
      createdAt = "2026-12-25T00:00:00Z", road = "N8", line = listOf(at(0.0), at(4.0), at(8.0)))
    val camera = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = at(30.0)[0], lon = -3.0, createdAt = "2026-12-25T00:00:00Z")
    for (apart in listOf(0.02, 0.0)) {
      val trip = outAndBack(apart)
      val said = drive(trip, null, rows = listOf(drawn, camera)).filter { it.second.hazard.id == drawn.id }
      assertPasses("$apart", listOf(8.0, 8.0), said)
    }
  }

  @Test
  fun aRouteBesideADrawnLineIsSpokenByItsNumberAndNotPainted() {
    val drawn = Hazard(id = "ma-bo7052-row-1", type = HazardType.POSSIBLE_RADAR, lat = at(4.0)[0], lon = -3.0,
      createdAt = "2026-12-25T00:00:00Z", road = "N8", line = listOf(at(0.0), at(4.0), at(8.0)))
    val beside = route(at(-2.0, 0.1), at(10.0, 0.1))
    val r = roads(beside, 99.0 to "RN 8")
    assertPasses("100 m beside", listOf(8.0), drive(beside, r, rows = listOf(drawn)))
    assertEquals(emptyList<Any>(), painted(beside, r, drawn))
    assertEquals("no number", false, shown(beside, null, drawn))
    assertEquals("another number", false, shown(beside, roads(beside, 99.0 to "R408"), drawn))
  }
}

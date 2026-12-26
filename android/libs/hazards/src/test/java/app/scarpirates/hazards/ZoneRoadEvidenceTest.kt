package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The first part of the route on [zone] (most tests here have one part). */
internal fun RoutePath.stretchOn(zone: Hazard): RoutePath.Stretch? = stretchesOn(zone).firstOrNull()

/**
 * A zone known by its two ends only, on a road that bends, and other roads that leave at the same
 * end. Two points cannot tell the one from the other; the road's number can.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ZoneRoadEvidenceTest {
  private val context get() = RuntimeEnvironment.getApplication()

  /** 12 km due north from (40.0, -3.0), as the DGT publishes its watched stretches. */
  private val zone = Hazard(
    id = "dgt-invive-2-mid", type = HazardType.MOBILE_CAMERA, lat = 40.054, lon = -3.0, createdAt = "2026-12-25T00:00:00Z",
    road = "N-340", line = listOf(listOf(40.0, -3.0), listOf(40.0 + 12.0 / 111.195, -3.0)),
  )

  @Before
  fun freshEngine() = HazardAlertService.applyDistanceFactor(1f)

  private fun from(km: Double, deg: Double): List<Double> = move(listOf(40.0, -3.0), km, deg)

  private fun move(p: List<Double>, km: Double, deg: Double): List<Double> {
    val r = Math.toRadians(deg)
    return listOf(p[0] + km * Math.cos(r) / 111.195, p[1] + km * Math.sin(r) / (111.195 * Math.cos(Math.toRadians(40.0))))
  }

  private fun routeThrough(corners: List<List<Double>>): DoubleArray {
    val out = ArrayList<Double>()
    for (k in 0 until corners.size - 1) {
      val a = corners[k]
      val b = corners[k + 1]
      val steps = maxOf(1, Math.round(WatchedZone.meters(a[0], a[1], b[0], b[1]) / 100.0).toInt())
      for (i in 0 until steps) {
        out.add(a[0] + (b[0] - a[0]) * i / steps)
        out.add(a[1] + (b[1] - a[1]) * i / steps)
      }
    }
    out.addAll(corners.last())
    return out.toDoubleArray()
  }

  /** In from 2 km south, along a road that bends [deg] degrees, off it after [km] and 5 km sideways. */
  private fun bendThenOff(deg: Double, km: Double): List<List<Double>> {
    val th = Math.toRadians(Math.abs(deg))
    val out = arrayListOf(from(2.0, 180.0))
    var driven = 0.0
    var last: List<Double>? = null
    var f = 0.0
    while (driven < km) {
      val p = from(12.0 * Math.sin(f * th) / Math.sin(th), deg * (1 - f))
      last?.let { driven += WatchedZone.meters(it[0], it[1], p[0], p[1]) / 1000.0 }
      out.add(p)
      last = p
      f += 0.01
    }
    out.add(move(out.last(), 5.0, if (deg > 0) 90.0 else -90.0))
    return out
  }

  /** In from 2 km south, off at the zone's end at 30 degrees, then parallel to the zone [beside] km away. */
  private fun parallelFork(beside: Double): List<List<Double>> {
    val turn = from(beside / Math.sin(Math.toRadians(30.0)), 30.0)
    return listOf(from(2.0, 180.0), from(0.0, 0.0), turn, move(turn, 14.0, 0.0))
  }

  private fun warnings(route: DoubleArray, road: String?, roads: RouteRoads? = null): List<HazardAlert> {
    HazardAlertService.reset()
    context.deleteDatabase("hazards.db")
    val store = HazardStore(context)
    try { store.upsert(listOf(zone)) } finally { store.close() }
    val out = ArrayList<HazardAlert>()
    var t = 1_798_200_000_000L
    for (i in 0 until route.size / 2 - 1) {
      t += 4_000L
      HazardAlertService.nextAlert(context, HazardFix(route[2 * i], route[2 * i + 1], null, 25.0, road), route, t, roads = roads)?.let { out.add(it) }
    }
    return out
  }

  /** Road numbers for [route]: [ref] up to [km] km from its start, [after] from there on. */
  private fun roads(route: DoubleArray, km: Double, ref: String, after: String): RouteRoads {
    var m = 0.0
    var first = 0
    val n = route.size / 2 - 1
    while (first < n && m < km * 1000 - 1) {
      m += WatchedZone.meters(route[2 * first], route[2 * first + 1], route[2 * first + 2], route[2 * first + 3])
      first++
    }
    return RouteRoads.parse("$first\t$ref\n" + (if (first < n) "${n - first}\t$after\n" else ""), n)!!
  }

  private fun painted(route: DoubleArray, roads: RouteRoads?): Double {
    val shown = HazardRouteFilter.filter(listOf(zone), route, roads = roads)
    val p = HazardRouteHighlights.forRoute(listOf(zone), shown, route, roads)
    if (p.kinds.isEmpty()) return 0.0
    val s = RoutePath(route, roads).stretchOn(zone)!!
    return (s.endM - s.startM) / 1000.0
  }

  @Test
  fun aBendingRoadLeftAtAJunctionIsStillWarnedAbout() {
    for (deg in listOf(20.0, 30.0, 40.0, -30.0)) for (km in listOf(6.0, 8.0, 9.0)) {
      val route = routeThrough(bendThenOff(deg, km))
      val label = "bend of $deg degrees, off after $km km"
      assertEquals(label, listOf(zone), HazardRouteFilter.filter(listOf(zone), route))
      assertEquals(label, listOf(zone.id), warnings(route, null).map { it.hazard.id })
    }
  }

  @Test
  fun aParallelRoadThatLeavesAtTheZonesEndIsNotPainted() {
    for (beside in listOf(0.75, 1.5, 2.0)) {
      val route = routeThrough(parallelFork(beside))
      val shown = HazardRouteFilter.filter(listOf(zone), route)
      assertEquals("$beside km beside", 0, HazardRouteHighlights.forRoute(listOf(zone), shown, route).kinds.size)
    }
  }

  @Test
  fun theRoadNumberKeepsExactlyThePartDrivenInsideTheZone() {
    for (deg in listOf(20.0, 30.0, 40.0, -30.0)) for (km in listOf(6.0, 8.0, 9.0)) {
      val route = routeThrough(bendThenOff(deg, km))
      for (after in listOf("CV-50", "")) {
        val r = roads(route, 2.0 + km, "N-340", after)
        val label = "bend of $deg degrees, off after $km km onto '$after'"
        assertEquals(label, km, painted(route, r), 0.35)
        val said = warnings(route, null, r)
        assertEquals(label, listOf(zone.id), said.map { it.hazard.id })
        assertEquals(label, km * 1000, said[0].zoneLengthM!!, 350.0)
      }
    }
  }

  @Test
  fun aParallelRoadWithAnotherNumberIsNeitherWarnedAboutNorPainted() {
    for (beside in listOf(0.75, 1.5, 2.0)) {
      val route = routeThrough(parallelFork(beside))
      val r = roads(route, 2.0, "N-340", "A-7;E-15")
      assertEquals("$beside km beside", emptyList<Hazard>(), HazardRouteFilter.filter(listOf(zone), route, roads = r))
      assertEquals("$beside km beside", emptyList<String>(), warnings(route, null, r).map { it.hazard.id })
      assertEquals("$beside km beside", 0.0, painted(route, r), 0.0)
      // The other way round: the numbered road is the one that swings out, and it is the zone's.
      val own = roads(route, 100.0, "N-340", "")
      assertEquals("$beside km beside, same number", true, painted(route, own) > 9.0)
    }
  }

  @Test
  fun withoutNumbersAnAmbiguousShapeIsSpokenAndNotPainted() {
    // What nothing can tell apart: the bend left at a junction, and the fork that turns parallel.
    val same = listOf(routeThrough(bendThenOff(30.0, 8.0)), routeThrough(parallelFork(1.5)))
    for (route in same) for (r in listOf(null, roads(route, 2.0, "", ""))) {
      assertEquals(listOf(zone.id), warnings(route, null, r).map { it.hazard.id })
      assertEquals(0.0, painted(route, r), 0.0)
    }
  }

  @Test
  fun aRoadWithTheZonesNumberThatLeadsAwayFromItIsNotTheZone() {
    // In at the zone's end from the east, then south: the same N-340, before the zone begins.
    val route = routeThrough(listOf(move(from(0.0, 0.0), 3.0, 90.0), from(0.0, 0.0), from(6.0, 180.0)))
    val r = RouteRoads.parse("30\tCV-50\n60\tN-340\n", route.size / 2 - 1)!!
    assertEquals(emptyList<Hazard>(), HazardRouteFilter.filter(listOf(zone), route, roads = r))
  }

  @Test
  fun aMotorwayThatTouchesBothEndsOfTheOldRoadsZoneIsAnotherRoad() {
    val route = routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0)))
    // Without a number the two roads look the same: spoken, not painted.
    assertEquals(0.0, painted(route, null), 0.0)
    assertEquals(listOf(zone.id), warnings(route, null).map { it.hazard.id })
    assertEquals(true, painted(route, roads(route, 100.0, "N-340;A-7", "")) > 11.0)
    val r = roads(route, 100.0, "A-7", "")
    assertEquals(emptyList<Hazard>(), HazardRouteFilter.filter(listOf(zone), route, roads = r))
    assertEquals(0, warnings(route, null, r).size)
  }

  @Test
  fun roadNumbersThatDoNotBelongToTheRouteAreIgnored() {
    assertEquals(null, RouteRoads.parse("3\tN-1\n", 4))
    assertEquals(null, RouteRoads.parse("x\tN-1\n", 1))
    assertEquals(null, RouteRoads.parse("-1\tN-1\n2\t\n", 1))
    assertEquals(null, RouteRoads.parse("", 0))
    val r = RouteRoads.parse("2\tN-1\n1\t\n3\tA-7;E-15\n", 6)!!
    assertEquals(listOf(0, 0, 1, 2, 2, 2), (0 until 6).map { r.runOf(it) })
    assertEquals(-1, r.runOf(6))
    val route = routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0)))
    assertEquals(true, RoutePath(route, r).stretchOn(zone) != null)
  }

  // ---- N1: every way a road number is written ----

  private fun packRows(): List<Hazard> =
    java.io.File("../../app/src/main/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows

  @Test
  fun spanishRoadNumbersAreReadInEverySpelling() {
    val pairs = mapOf(
      "N-VI" to "N-6", "N-IV" to "N-4", "N-II" to "N-2", "N-I" to "N-1", "N-III" to "N-3", "N-V" to "N-5", "N-IIa" to "N-IIA",
      "Ma-13" to "MA-13", "Me-1" to "ME-1", "Ma-13A" to "Ma-13-A", "N-121C" to "N-121-C", "NA-132B" to "NA-132-B",
      "A-403R3" to "A-403-R3", "RM-A7" to "RM-A7", "SG-P-2222" to "SGP-2222", "VG-20.1" to "VG-20.1",
    )
    for ((a, b) in pairs) {
      assertEquals(a, 1, WatchedZone.refsIn(a).size)
      assertEquals("$a = $b", WatchedZone.refsIn(a), WatchedZone.refsIn(b))
    }
    // Numbers that only look alike are different roads.
    for ((a, b) in listOf("N-VI" to "A-6", "RM-A7" to "A-7", "EX-A1-R1" to "A-1", "SG-P-2222" to "P-2222", "N-340a" to "N-340",
      "VG-20.1" to "VG-20", "N-121C" to "N-121", "AP-7" to "A-7", "Ma-13A" to "Ma-13")) {
      assertEquals("$a is not $b", emptySet<String>(), WatchedZone.refsIn(a).intersect(WatchedZone.refsIn(b)))
    }
    assertEquals(setOf("A-6"), WatchedZone.refsIn("A-6;E-70"))
    for (street in listOf("Calle Mayor 5", "PASEO DE LA CASTELLANA, 9", "Avenida Carlos V", "Ma Vlast")) {
      assertEquals(street, emptySet<String>(), WatchedZone.refsIn(street))
    }
  }

  @Test
  fun everyShippedZoneHasAReadableNumberExceptThreeMoroccanSections() {
    val zones = packRows().filter { WatchedZone.isZone(it) }
    assertEquals(1_348, zones.size)
    val unread = zones.filter { (if (WatchedZone.isRadarStretch(it)) WatchedZone.moroccanRefsIn(it.road) else WatchedZone.refsIn(it.road)).isEmpty() }
    val sections = listOf("asilah-tanger", "moulaybousselham-larache", "tangermed-tanger").flatMap { listOf("ma-bo7052-$it-0", "ma-bo7052-$it-1") }
    assertEquals(sections, unread.map { it.id }.sorted())
  }

  @Test
  fun everyRoadTextOfThePackThatHoldsANumberIsRead() {
    val texts = packRows().mapNotNull { it.road }.toSortedSet()
    // Whatever looks like letters-digits or N-roman and is not read must be one of the kinds listed here.
    val looks = Regex("""[A-Za-z]-?\d|\bN-[IVX]+\b""")
    val unread = texts.filter { looks.containsMatchIn(it) && WatchedZone.refsIn(it).isEmpty() && WatchedZone.moroccanRefsIn(it).isEmpty() }
    println("UNREAD ${unread.size} of ${texts.size}: $unread")
    assertEquals(emptyList<String>(), unread.filterNot { it.startsWith("ZBE") })
  }

  @Test
  fun theNewMotorwayBesideAnOldRoadWithARomanNumberIsNotPainted() {
    val route = routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0)))
    for ((old, new) in listOf("N-VI" to "A-6", "N-II" to "A-2", "N-121C" to "A-15")) {
      val z = zone.copy(road = old)
      assertEquals("$new beside $old", emptyList<Hazard>(), HazardRouteFilter.filter(listOf(z), route, roads = roads(route, 100.0, new, "")))
      assertEquals("$old itself", true, RoutePath(route, roads(route, 100.0, old, "")).stretchOn(z)!!.sure)
    }
  }

  // ---- N2, N4: nothing to read: spoken, never painted ----

  private fun spokenNotPainted(label: String, route: DoubleArray, km: Double?, r: RouteRoads? = null, z: Hazard = zone) {
    val shown = HazardRouteFilter.filter(listOf(z), route, roads = r)
    assertEquals(label, listOf(z), shown)
    assertEquals(label + " painted", 0, HazardRouteHighlights.forRoute(listOf(z), shown, route, r).kinds.size)
    val said = warnings(route, null, r)
    assertEquals(label, listOf(z.id), said.map { it.hazard.id })
    if (km != null) assertEquals(label, km * 1000, said[0].zoneLengthM!!, 500.0)
  }

  @Test
  fun aBendLeftEarlyIsSpokenWithTheDrivenLengthAndNotPainted() {
    for (deg in listOf(20.0, 30.0, 40.0, -30.0)) for (km in listOf(1.5, 2.0, 3.0, 5.0, 8.0)) {
      spokenNotPainted("bend of $deg degrees, off after $km km", routeThrough(bendThenOff(deg, km)), km)
    }
  }

  @Test
  fun aNarrowForkAndATripBesideTheZoneAreSpokenAndNotPainted() {
    for (deg in listOf(10.0, 12.0, 14.0)) {
      val turn = from(1.0 / Math.sin(Math.toRadians(deg)), deg)
      spokenNotPainted("fork at $deg degrees", routeThrough(listOf(from(2.0, 180.0), from(0.0, 0.0), turn, move(turn, 9.0, 0.0))), null)
    }
    val east = move(from(1.0, 0.0), 0.45, 90.0)
    spokenNotPainted("450 m beside", routeThrough(listOf(east, move(east, 9.0, 0.0))), 9.0)
    spokenNotPainted("both ends on the route", routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0))), 12.0)
  }

  // ---- N3: "some motorway" is no proof ----

  @Test
  fun aSectionKnownByItsTwoEndsIsSpokenOnAnyMotorwayAndOneWithItsRoadsLineIsPaintedToo() {
    val rows = packRows().filter { it.type == HazardType.DANGER_ZONE && WatchedZone.isZone(it) }
    for (row in rows) {
      val route = routeThrough(row.line!!)
      val traced = row.line!!.size > 2
      val own = WatchedZone.moroccanRefsIn(row.road).firstOrNull()
      fun paints(ref: String): Pair<Int, Int> {
        val r = roads(route, 1000.0, ref, "")
        val shown = HazardRouteFilter.filter(listOf(row), route, roads = r)
        return shown.size to HazardRouteHighlights.forRoute(listOf(row), shown, route, r).kinds.size
      }
      // Another motorway number proves nothing; the line of the very road does.
      assertEquals(row.id, 1 to (if (traced) 1 else 0), paints("A9"))
      assertEquals(row.id, 0 to 0, paints("N1"))
      if (own != null) assertEquals(row.id, 1 to 1, paints(own))
    }
  }

  // ---- N5, N6: exactly the part on the zone's road ----

  @Test
  fun onlyThePartOnTheZonesRoadCountsEvenWithBothEndsOnTheRoute() {
    val route = routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0)))
    val r = roads(route, 2.4, "N-340", "A-7")
    assertEquals(0.4, painted(route, r), 0.15)
    assertEquals(400.0, warnings(route, null, r).single().zoneLengthM!!, 150.0)
  }

  @Test
  fun aGapWithoutANumberDoesNotEndTheMatch() {
    val route = routeThrough(bendThenOff(30.0, 9.0))
    val n = route.size / 2 - 1
    /** The last segment before [km] km from the route's start. */
    fun seg(km: Double): Int {
      var m = 0.0
      return (0 until n).first { i ->
        m += WatchedZone.meters(route[2 * i], route[2 * i + 1], route[2 * i + 2], route[2 * i + 3])
        m >= km * 1000
      }
    }
    fun numbers(vararg to: Pair<Double, String>): RouteRoads {
      var last = 0
      return RouteRoads.parse(to.joinToString("") { (km, ref) -> val s = seg(km); "${s - last}\t$ref\n".also { last = s } } + "${n - last}\tCV-50\n", n)!!
    }
    // 2 km in, 4 km of the zone, a 0.7 km (then 2 km) tunnel without a number, the rest of the 9 km, then off.
    for (gap in listOf(0.7, 2.0)) {
      val r = numbers(6.0 to "N-340", 6.0 + gap to "", 11.0 to "N-340")
      assertEquals("gap of $gap km", 9.0, painted(route, r), 0.35)
    }
    // Another road's number does: 4 km, then 2 km on the A-7, then 3 km more are two parts.
    val left = numbers(6.0 to "N-340", 8.0 to "A-7", 11.0 to "N-340")
    assertEquals(listOf(4.0, 3.0), RoutePath(route, left).stretchesOn(zone).map { Math.round(it.lengthM / 500) / 2.0 })
    assertEquals(2, HazardRouteHighlights.forRoute(listOf(zone), listOf(zone), route, left).kinds.size)
  }

  // ---- N7: the numbers are read once per route ----

  @Test
  fun theRoutesNumbersAreReadOncePerRoute() {
    val route = routeThrough(listOf(from(2.0, 180.0), from(14.0, 0.0)))
    val n = route.size / 2 - 1
    val text = "20\tN-340\n${n - 20}\tA-7\n"
    assertEquals(true, RouteRoads.parse(text, n) === RouteRoads.parse(String(text.toCharArray()), n))
  }
}

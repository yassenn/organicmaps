package app.scarpirates.hazards

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Free driving with the number of the road under the car: it keeps quiet about a stretch of another road, and
 * never about one the driver may be on. The map's answers are made up here; what the map itself answers beside
 * a service road, on a junction, a bridge or a slip road (nothing) is tested in road_speed_limit_tests.cpp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class DrivenRoadTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val nativeLookup = HazardAlertService.roadNumberLookup
  private val nativeAround = HazardAlertService.roadNumbersAroundLookup
  private var lookedAround = 0
  private var clock = 1_798_300_000_000L
  private var lookups = 0
  private val packed by lazy { File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }

  private class Said(val north: Double, val east: Double, val alert: HazardAlert)

  @Before
  fun start() {
    HazardAlertService.applyDistanceFactor(1f)
    HazardAlertService.reset()
    RadarHere.reset()
    // The map writes every number the stretches here have, unless a test says otherwise.
    HazardAlertService.roadNumbersAroundLookup = { _, _ -> lookedAround++; "CV-13;CV-14;N-332;N-340;N1;N8;N11;R122;R320;R401;ZA-330" }
  }

  @After
  fun restore() {
    HazardAlertService.roadNumberLookup = nativeLookup
    HazardAlertService.roadNumbersAroundLookup = nativeAround
    HazardAlertService.reset()
  }

  // Metres north and east of a place in Spain.
  private fun at(north: Double, east: Double) = listOf(40.0 + north / 111_132.0, -3.0 + east / (111_320.0 * Math.cos(Math.toRadians(40.0))))

  private fun zone(id: String, road: String?, vararg points: Pair<Double, Double>, type: HazardType = HazardType.MOBILE_CAMERA) =
    points.map { p -> at(p.first, p.second) }.let { line ->
      Hazard(id = id, type = type, lat = line[0][0], lon = line[0][1], createdAt = "2026-12-22T00:00:00Z", road = road, line = line)
    }

  private fun store(rows: List<Hazard>) {
    val store = HazardStore(context)
    try {
      store.upsert(rows)
    } finally {
      store.close()
    }
  }

  /** One position a second at 90 km/h along [path] (metres north, east); [map] is what the map answers there. */
  private fun drive(path: List<Pair<Double, Double>>, accuracyM: Float? = 5f, map: (Double, Double) -> String?): List<Said> {
    val said = ArrayList<Said>()
    var here = 0.0 to 0.0
    HazardAlertService.roadNumberLookup = { lookups++; map(here.first, here.second) }
    for ((p, q) in path.zipWithNext()) {
      val steps = Math.max(1, (Math.hypot(q.first - p.first, q.second - p.second) / 25).toInt())
      val heading = (Math.toDegrees(Math.atan2(q.second - p.second, q.first - p.first)) + 360) % 360
      for (i in 0 until steps) {
        clock += 1_000
        here = p.first + (q.first - p.first) * i / steps to p.second + (q.second - p.second) * i / steps
        val (lat, lon) = at(here.first, here.second)
        val fix = HazardFix(lat, lon, heading, 25.0)
        RadarHere.onFix(fix, 5f, clock)
        HazardAlertService.nextAlert(context, fix, null, clock, accuracyM = accuracyM)?.let { said.add(Said(here.first, here.second, it)) }
      }
    }
    return said
  }

  private fun List<Said>.ids() = map { it.alert.hazard.id }

  private val straightOn = listOf(-3_000.0 to 0.0, 3_000.0 to 0.0)
  private val turnsEast = listOf(-3_000.0 to 0.0, 0.0 to 0.0, 0.0 to 3_000.0)
  /** The CV-13 crosses the N-340 at 0, 0; its stretch begins there and leads east. */
  private val crossing = zone("crossing", "CV-13", 0.0 to 0.0, 0.0 to 5_000.0)
  /** Within 30 m of the junction the map is in doubt. */
  private fun junction(n: Double, e: Double) = when {
    Math.hypot(n, e) < 30 -> ""
    Math.abs(e) < 1 -> "N-340"
    else -> "CV-13"
  }

  @Test
  fun aStretchOfTheRoadThatCrossesStaysSilentOnlyWhenTheNumberIsKnown() {
    store(listOf(crossing))
    assertEquals(emptyList<String>(), drive(straightOn, map = ::junction).ids())
    assertTrue(lookups > 0)
    HazardAlertService.reset()
    val asToday = drive(straightOn) { _, _ -> null }
    assertEquals(listOf("crossing"), asToday.ids())
    assertEquals(-500.0, asToday[0].north, 30.0)
  }

  @Test
  fun turningOntoItsRoadMakesItSpeakAtOnceWithWhatIsLeft() {
    store(listOf(crossing))
    val said = drive(turnsEast, map = ::junction)
    assertEquals(listOf("crossing"), said.ids())
    assertTrue("${said[0].east} m along", said[0].east in 0.0..100.0)
    assertEquals(5_000.0 - said[0].east, said[0].alert.zoneLengthM!! + said[0].alert.distanceM, 60.0)
  }

  /**
   * As from the AC-862 onto the AC-110 (A Coruna, stretch 624): he crosses the straight line between its ends on
   * another road, and joins its own road later, 1 km off that line. It speaks there, with what is left of it.
   */
  @Test
  fun joiningItsRoadFarFromTheLineBetweenItsEndsIsTold() {
    store(listOf(zone("bends", "CV-13", 0.0 to 0.0, 14_000.0 to 0.0)))
    val path = listOf(2_000.0 to 2_500.0, 6_000.0 to -1_000.0, 13_000.0 to -1_000.0)
    val said = drive(path) { n, _ -> if (n < 6_020) "N-340" else "CV-13" }
    assertEquals(listOf("bends"), said.ids())
    assertTrue("${said[0].north} ${said[0].east}", said[0].north in 6_000.0..6_150.0 && said[0].east < -900)
    assertEquals(Math.hypot(14_000.0 - said[0].north, said[0].east), said[0].alert.zoneLengthM!!, 30.0)
  }

  /**
   * As from the CL-527 onto the ZA-330 (Zamora, stretch 1281): he comes along beside the stretch, against its
   * way, and turns back sharply onto it. In the bend nothing of it seems left; all of it lies ahead.
   */
  @Test
  fun aSharpTurnBackOntoItsRoadDoesNotUseItUp() {
    val packed1281 = packed.single { it.id == "dgt-invive-guid_tramo_invive_1281-mid" }
    store(listOf(packed1281))
    val (lat0, lon0) = at(0.0, 0.0)
    val perLon = 111_320.0 * Math.cos(Math.toRadians(40.0))
    fun metres(lat: Double, lon: Double) = Pair((lat - lat0) * 111_132.0, (lon - lon0) * perLon)
    val start = packed1281.line!![0].let { metres(it[0], it[1]) }
    val end = packed1281.line!![1].let { metres(it[0], it[1]) }
    fun from(north: Double, east: Double) = Pair(start.first + north, start.second + east)
    // North-east on the CL-527 to the stretch's first end, round the bend there, then down the ZA-330.
    val path = listOf(from(-1_400.0, -1_600.0), from(-600.0, -450.0), from(-55.0, -30.0), from(-52.0, -5.0), from(-70.0, 11.0), from(-95.0, 0.0), from(-400.0, -80.0), end)
    val said = drive(path) { n, e ->
      val fromStart = Math.hypot(n - start.first, e - start.second)
      if (fromStart < 100 && e - start.second > -40) "" else if (n - start.first < -90 && e - start.second > (n - start.first) * 0.5) "ZA-330" else "CL-527"
    }
    assertEquals(listOf(packed1281.id), said.ids())
    assertTrue("${said[0].alert.zoneLengthM} m", said[0].alert.zoneLengthM!! > 7_500)
  }

  /** Its ends are 6 km apart, its road swings 3 km out of the search around him; he crossed the line between them before. */
  @Test
  fun aStretchHeldBackIsNotForgottenWhereItsRoadSwingsFarOut() {
    store(listOf(zone("swings", "CV-13", 0.0 to 0.0, 0.0 to 6_000.0)))
    // North over the line on the N-340, and 3.2 km on he turns onto the CV-13: to its one end, or to the other.
    for ((east, sign) in listOf(6_000.0 to 1, 0.0 to -1)) {
      HazardAlertService.reset()
      val path = listOf(-3_000.0 to 3_000.0, 3_200.0 to 3_000.0, 3_200.0 to 3_000.0 + sign * 2_000, 0.0 to east)
      val said = drive(path) { n, e -> if (Math.abs(e - 3_000) < 1) "N-340" else "CV-13" }
      assertEquals(listOf("swings"), said.ids())
      assertTrue("${said[0].north} ${said[0].east}", said[0].north > 3_100 && Math.abs(said[0].east - 3_000) <= 100)
      assertTrue("${said[0].alert.zoneLengthM}", said[0].alert.zoneLengthM!! >= 3_000)
      assertEquals(sign > 0, said[0].alert.zoneForward)
    }
  }

  @Test
  fun aStretchHeldBackIsForgottenOnceHeIsWellAwayFromIt() {
    store(listOf(zone("behind", "CV-13", 0.0 to 0.0, 0.0 to 6_000.0)))
    val said = drive(listOf(-3_000.0 to 3_000.0, 25_000.0 to 3_000.0, 25_000.0 to 6_000.0)) { n, _ -> if (n < 24_990) "N-340" else "CV-13" }
    assertEquals(emptyList<String>(), said.ids())
    // Nor is the map asked about it for the rest of the trip.
    val before = lookups
    drive(listOf(25_000.0 to 6_000.0, 25_000.0 to 12_000.0)) { _, _ -> "CV-13" }
    assertEquals(before, lookups)
  }

  /** The road leaves the line between its ends at up to 80 degrees, and he joins it there. */
  @Test
  fun whichWayIsLeftIsToldByTheEndAheadNotByTheLine() {
    store(listOf(zone("steep", "CV-13", 0.0 to 0.0, 0.0 to 6_000.0)))
    for (outM in listOf(1_000.0, 1_400.0, 1_650.0)) for (back in listOf(false, true)) {
      HazardAlertService.reset()
      // Over the line on the N-340, then onto the CV-13 where it climbs away from the line, steeply.
      val x = { e: Double -> if (back) 6_000 - e else e }
      val path = listOf(-2_500.0 to x(700.0), 200.0 to x(700.0), outM to x(700.0 + (outM - 200) * 0.25), outM to x(4_000.0), 0.0 to x(6_000.0))
      val said = drive(path) { n, _ -> if (n < 200) "N-340" else "CV-13" }
      assertEquals("$outM $back", listOf("steep"), said.ids())
      assertTrue("$outM $back: ${said[0].north}", said[0].north <= 300)
      assertEquals(!back, said[0].alert.zoneForward)
      assertTrue(said[0].alert.zoneLengthM!! >= 5_000)
    }
  }

  /** He joins it 200 m before its end, or a little more, and drives out of it. */
  @Test
  fun drivingOutOfItSaysNothing() {
    store(listOf(zone("ends", "CV-13", 0.0 to 0.0, 0.0 to 5_000.0)))
    for (leftM in listOf(120.0, 200.0, 280.0)) for (known in listOf(true, false)) {
      HazardAlertService.reset()
      val path = listOf(-3_000.0 to leftM, 0.0 to leftM, 0.0 to -3_000.0)
      val said = drive(path) { n, _ -> if (n < -30) "N-340" else if (known) "CV-13" else "" }
      assertEquals("$leftM $known", emptyList<String>(), said.ids())
    }
  }

  @Test
  fun aNumberThatIsNotReadWhollySilencesNothing() {
    store(listOf(zone("own", "N-340", 0.0 to 0.0, 5_000.0 to 0.0)))
    for (text in listOf("N 340;A-7", "A-7;N 340", "N-340/A-7", "A-7/N-340", "A-7;N340 vieja", "A-7;Ronda 3", "A-7 (N-340)", "A-7;?")) {
      HazardAlertService.reset()
      val said = drive(straightOn) { _, _ -> text }
      assertEquals(text, listOf("own"), said.ids())
      assertEquals(text, -500.0, said[0].north, 30.0)
    }
    HazardAlertService.reset()
    assertEquals(emptyList<String>(), drive(straightOn) { _, _ -> "A 7;E 15" }.ids())
  }

  /** The map of the place is downloaded, or changed, on the way. */
  @Test
  fun whatTheMapWritesAtTheEndsIsAskedAgain() {
    store(listOf(crossing))
    HazardAlertService.roadNumbersAroundLookup = { _, _ -> "" }
    assertEquals(listOf("crossing"), drive(straightOn, map = ::junction).ids())
    HazardAlertService.roadNumbersAroundLookup = { _, _ -> "CV-13;N-340" }
    // He drives on for a while, and comes by again.
    drive(listOf(3_000.0 to 0.0, 12_000.0 to 0.0), map = ::junction)
    assertEquals(emptyList<String>(), drive(listOf(12_000.0 to 0.0, -3_000.0 to 0.0), map = ::junction).ids())
  }

  @Test
  fun aBridgeOverTheOtherRoadKeepsItSilent() {
    // The zone passes under him, begun 2 km before.
    store(listOf(zone("below", "CV-13", 0.0 to -2_000.0, 0.0 to 5_000.0), zone("belowEnds", "CV-14", 0.0 to 0.0, 0.0 to 5_000.0)))
    assertEquals(emptyList<String>(), drive(straightOn, map = ::junction).ids())
  }

  @Test
  fun aRoadWhoseNumberChangesWhereTheStretchBeginsStillWarns() {
    // Straight on, and with a bend at once that takes him off the straight line between the zone's ends.
    val ends = zone("next", "N-332", 0.0 to 0.0, 4_000.0 to 3_000.0)
    store(listOf(ends))
    for (path in listOf(listOf(-3_000.0 to 0.0, 0.0 to 0.0, 4_000.0 to 3_000.0), listOf(-3_000.0 to 0.0, 0.0 to 0.0, 1_500.0 to -400.0))) {
      HazardAlertService.reset()
      val said = drive(path) { n, _ -> if (n < -30) "N-340" else if (n < 30) "" else "N-332" }
      assertEquals("$path", listOf("next"), said.ids())
      assertTrue("${said[0].north} m", said[0].north < 350)
      assertTrue(said[0].alert.zoneLengthM!! >= 4_600)
    }
  }

  @Test
  fun afterTheChangeTheMapMayHaveNoNumberAtAll() {
    store(listOf(zone("next", "N-332", 0.0 to 0.0, 5_000.0 to 0.0)))
    val said = drive(straightOn) { n, _ -> if (n < 0) "N-340" else "" }
    assertEquals(listOf("next"), said.ids())
    assertTrue("${said[0].north} m", said[0].north <= 350)
  }

  @Test
  fun oneWrongAnswerSilencesNothing() {
    store(listOf(zone("own", "N-340", 0.0 to 0.0, 5_000.0 to 0.0)))
    // Every third answer is another road's.
    var k = 0
    val said = drive(straightOn) { _, _ -> if (k++ % 3 == 0) "CV-99" else "N-340" }
    assertEquals(listOf("own"), said.ids())
    assertEquals(-500.0, said[0].north, 30.0)
    // And in turn with another wrong one.
    HazardAlertService.reset()
    assertEquals(listOf("own"), drive(straightOn) { _, _ -> if (k++ % 2 == 0) "CV-99" else "AP-7" }.ids())
  }

  @Test
  fun whatIsInDoubtSpeaksAsToday() {
    store(listOf(crossing))
    val doubts: Map<String, (Double, Double) -> String?> = mapOf(
      "a service road alongside" to { n, _ -> if (n < -1_200) "N-340" else "" },
      "no number on this road" to { _, _ -> null },
      "only a European number" to { _, _ -> "E-15" },
      "two numbers, one of them the stretch's" to { _, _ -> "N-340;CV-13" },
      "a map that cannot be read" to { _, _ -> throw IllegalStateException() },
    )
    for ((what, map) in doubts) {
      HazardAlertService.reset()
      val said = drive(straightOn, map = map)
      assertEquals(what, listOf("crossing"), said.ids())
      assertEquals(what, -500.0, said[0].north, 30.0)
    }
    // A poor position, or one whose error is not known.
    for (accuracy in listOf(26f, 80f, null)) {
      HazardAlertService.reset()
      lookups = 0
      assertEquals("$accuracy", listOf("crossing"), drive(straightOn, accuracyM = accuracy, map = ::junction).ids())
      assertEquals(0, lookups)
    }
  }

  /** The road was renumbered, or the map writes it another way: its new number must not silence it. */
  @Test
  fun aNumberTheMapDoesNotWriteAtBothEndsSilencesNothing() {
    store(listOf(crossing))
    val answers: List<(Double, Double) -> String?> = listOf(
      { _, _ -> "N-340" }, { _, _ -> null }, { _, _ -> throw IllegalStateException() },
      { _, lon -> if (lon > at(0.0, 2_500.0)[1]) "CV-1300" else "N-340;CV-13" },
    )
    for (around in answers) {
      HazardAlertService.reset()
      HazardAlertService.roadNumbersAroundLookup = around
      val said = drive(straightOn, map = ::junction)
      assertEquals(listOf("crossing"), said.ids())
      assertEquals(-500.0, said[0].north, 30.0)
    }
  }

  @Test
  fun aStretchWithoutANumberOrAShortOneIsNeverSilenced() {
    store(listOf(zone("none", null, 0.0 to 0.0, 0.0 to 5_000.0), zone("short", "CV-13", 0.0 to 20.0, 0.0 to 600.0)))
    assertEquals(setOf("none", "short"), drive(straightOn, map = ::junction).ids().toSet())
  }

  @Test
  fun camerasSectionsMarksAndFrenchZonesDoNotDependOnIt() {
    // Each on a road of its own, 5 km from the next.
    fun point(id: String, type: HazardType, east: Double) =
      at(0.0, east).let { Hazard(id = id, type = type, lat = it[0], lon = it[1], createdAt = "2026-12-22T00:00:00Z", road = "CV-13") }
    val rows = listOf(
      point("dgt-camera", HazardType.FIXED_CAMERA, 0.0), point("mobile", HazardType.MOBILE_CAMERA, 5_000.0),
      zone("dgt-section", "CV-13", 0.0 to 10_000.0, 1_000.0 to 10_000.0, type = HazardType.FIXED_CAMERA),
      point(RadarHere.MARK_PREFIX + "own", HazardType.FIXED_CAMERA, 15_000.0),
      zone("french", "CV-13", 0.0 to 20_000.0, 1_000.0 to 20_000.0, type = HazardType.DANGER_ZONE),
    )
    store(rows)
    for ((i, row) in rows.withIndex()) {
      val east = 5_000.0 * i
      val spoken = listOf<(Double, Double) -> String?>({ _, _ -> null }, { _, _ -> "N-340" }).map { map ->
        HazardAlertService.reset()
        drive(listOf(-3_000.0 to east, 3_000.0 to east), map = map).map { it.alert.hazard.id to it.north }
      }
      assertTrue(row.id, spoken[0].any { it.first == row.id })
      assertEquals(row.id, spoken[0], spoken[1])
    }
  }

  @Test
  fun aMoroccanStretchKnowsItsOldNumberAndItsOwnLine() {
    store(packed.filter { it.id.startsWith("ma-") })
    fun along(row: String, number: String?): List<Said> {
      HazardAlertService.reset()
      val line = packed.single { it.id == row }.line!!
      val (lat0, lon0) = at(0.0, 0.0)
      val perLon = 111_320.0 * Math.cos(Math.toRadians(40.0))
      return drive(line.map { p -> Pair((p[0] - lat0) * 111_132.0, (p[1] - lon0) * perLon) }) { _, _ -> number }
    }
    // The old N1 past Azemmour, today R320; the old N8, today N11; the old P1708, today R122.
    for ((row, numbers) in listOf(374 to listOf("R320", "RR320", "N1", "RN1"), 427 to listOf("N11", "N8", "RN8"), 473 to listOf("R122", "P1708", "RP1708")))
      for (number in numbers + null) assertTrue("$row on $number", "ma-bo7052-row-$row" in along("ma-bo7052-row-$row", number).ids())
    // A number nobody listed: he is on the stretch's own line all the same.
    val renamed = along("ma-bo7052-row-374", "R999")
    assertTrue("${renamed.ids()}", "ma-bo7052-row-374" in renamed.ids())
  }

  /** Each carriageway has its own row. He joins the motorway from the N1, which crosses it, at its end or on the way. */
  @Test
  fun aMotorwayJoinedFromAnotherRoadIsToldOnceAndForHisOwnWay() {
    val rows = packed.filter { it.id.startsWith("ma-") && WatchedZone.isOneWay(it) && WatchedZone.isZone(it) }
    assertEquals(16, rows.size)
    HazardAlertService.roadNumbersAroundLookup = { _, _ -> "A1;A5;A501;A7;N1" }
    val (lat0, lon0) = at(0.0, 0.0)
    val perLon = 111_320.0 * Math.cos(Math.toRadians(40.0))
    val wrong = ArrayList<String>()
    for (row in rows) {
      // Its two rows only: the next section begins where this one ends, and speaks for itself.
      val section = row.id.dropLast(1)
      HazardStore(context).let { s -> try { s.replaceLiveSource("ma-", rows.filter { it.id.dropLast(1) == section }) } finally { s.close() } }
      val number = Regex("A\\d+").find(row.road!!)!!.value
      val line = row.line!!.map { p -> Pair((p[0] - lat0) * 111_132.0, (p[1] - lon0) * perLon) }
      for (joinedAt in listOf(0, line.size / 5, line.size / 2)) {
        HazardAlertService.reset()
        val (p, q) = line[joinedAt] to line[joinedAt + 1]
        val long = Math.hypot(q.first - p.first, q.second - p.second)
        val off = Pair(-(q.second - p.second) / long * 2_000, (q.first - p.first) / long * 2_000)
        val path = listOf(p.first + off.first to p.second + off.second) + line.drop(joinedAt)
        var isOn = false
        val said = drive(path) { n, e ->
          if (Math.hypot(n - p.first, e - p.second) < 30) isOn = true
          if (isOn) number else "N1"
        }
        if (said.ids() != listOf(row.id)) wrong.add("${row.id} from point $joinedAt: ${said.ids()}")
        else if (Math.hypot(said[0].north - p.first, said[0].east - p.second) > 300) wrong.add("${row.id} from point $joinedAt: late")
      }
    }
    assertEquals(emptyList<String>(), wrong)
  }

  @Test
  fun theButtonIsNotOfferedForAStretchOfAnotherRoad() {
    // The zone's road runs 120 m beside his, on a line of three points and one of two.
    for (east in listOf(120.0)) for (beside in listOf(zone("z", "R401", 0.0 to east, 4_000.0 to east, type = HazardType.POSSIBLE_RADAR),
      zone("z", "R401", 0.0 to east, 2_000.0 to east, 4_000.0 to east, type = HazardType.POSSIBLE_RADAR))) {
      store(listOf(beside))
      for ((number, isOffered) in listOf<Pair<String?, Boolean>>(null to true, "R401" to true, "RR401;N6" to true, "N6" to false)) {
        HazardAlertService.reset()
        RadarHere.reset()
        drive(listOf(-1_000.0 to 0.0, 2_000.0 to 0.0)) { _, _ -> number }
        assertEquals("$number", isOffered, RadarHere.isOffered(clock))
      }
    }
  }

  @Test
  fun withARouteTheMapIsNotAsked() {
    store(listOf(crossing))
    val route = (at(-3_000.0, 0.0) + at(0.0, 0.0) + at(0.0, 3_000.0)).toDoubleArray()
    HazardAlertService.roadNumberLookup = { lookups++; "N-340" }
    val warned = (0..110).mapNotNull { i ->
      clock += 1_000
      val (lat, lon) = at(-3_000.0 + 25 * i, 0.0)
      HazardAlertService.nextAlert(context, HazardFix(lat, lon, 0.0, 25.0), route, clock, accuracyM = 5f)
    }
    assertEquals(listOf("crossing"), warned.map { it.hazard.id })
    assertEquals(0, lookups)
  }

  @Test
  fun theMapIsAskedEveryTwoSecondsAtMostAndOnlyNearSuchAStretch() {
    drive(straightOn, map = ::junction)
    assertEquals("nothing around", 0, lookups)
    store(listOf(crossing))
    HazardAlertService.reset()
    drive(listOf(-1_500.0 to 0.0, 1_500.0 to 0.0), map = ::junction)
    assertTrue("$lookups in 120 s", lookups in 50..60)
    assertEquals("both ends, once", 2, lookedAround)
  }

  // What the follower itself says, one position at a time.
  private val road = DrivenRoad()

  private fun ask(north: Double, atS: Int, answer: String?, heading: Double? = 0.0, speed: Double = 25.0, wanted: Boolean = true): String? {
    val (lat, lon) = at(north, 0.0)
    return road.numberAt(HazardFix(lat, lon, heading, speed), 5f, atS * 1_000L, wanted) { answer }
  }

  @Test
  fun aNumberNeedsTwoAnswersAndGoesStale() {
    assertNull(ask(0.0, 0, "N-340"))
    assertEquals("N-340", ask(50.0, 2, "N-340"))
    // In doubt for a while, then too old.
    assertEquals("N-340", ask(150.0, 6, ""))
    assertEquals("N-340", ask(240.0, 9, ""))
    assertNull(ask(270.0, 11, ""))
    // After a doubt that long, twice again.
    assertNull(ask(400.0, 16, "N-340"))
    assertEquals("N-340", ask(450.0, 18, "N-340"))
    // Too far, however fast.
    assertNull(ask(800.0, 20, ""))
  }

  @Test
  fun aNumberIsDroppedWhenHeTurnsAndKeptWhileHeStands() {
    ask(0.0, 0, "N-340")
    assertNotNull(ask(50.0, 2, "N-340"))
    assertNull(ask(60.0, 3, "", heading = 90.0))
    // At a red light, minutes long, with and without a direction.
    ask(100.0, 4, "N-340")
    assertNotNull(ask(150.0, 6, "N-340"))
    assertNotNull(ask(155.0, 200, null, heading = null, speed = 0.0))
    assertNull(ask(160.0, 201, null, heading = 90.0, speed = 0.0))
  }

  @Test
  fun aNumberThatChangesIsNotKnownUntilSeenTwice() {
    ask(0.0, 0, "N-340")
    assertNotNull(ask(50.0, 2, "N-340"))
    assertNull(ask(100.0, 4, "N-332"))
    assertEquals("N-332", ask(150.0, 6, "N-332"))
    // Two numbers, then one of them: both are the road's.
    assertEquals(setOf("A7", "N332"), DrivenRoad.numbersIn(ask(200.0, 8, "A-7;N-332")))
    assertEquals(setOf("A7", "N332"), DrivenRoad.numbersIn(ask(250.0, 10, "A-7")))
    assertEquals(setOf("A7"), DrivenRoad.numbersIn(ask(300.0, 12, "A-7")))
  }

  /** Every zone of the pack, driven with a map that knows nothing: the very same warnings as without asking it. */
  @Test
  fun withAnUnknownNumberThePackIsAsToday() {
    val store = HazardStore(context)
    try {
      TripPack.apply(store, packed)
    } finally {
      store.close()
    }
    val zones = packed.filter { WatchedZone.isZone(it) }.filterIndexed { i, z -> z.id.startsWith("ma-") || i % 8 == 0 }
    assertTrue(zones.size > 200)
    val (lat0, lon0) = at(0.0, 0.0)
    val perLon = 111_320.0 * Math.cos(Math.toRadians(40.0))
    var warnings = 0
    for (z in zones) {
      val line = z.line!!
      val a = (line[0][0] - lat0) * 111_132.0 to (line[0][1] - lon0) * perLon
      val b = (line[1][0] - lat0) * 111_132.0 to (line[1][1] - lon0) * perLon
      val leg = Math.hypot(b.first - a.first, b.second - a.second)
      val on = 1_000 / leg
      val path = listOf(a.first - (b.first - a.first) * on to a.second - (b.second - a.second) * on, a.first + (b.first - a.first) * on to a.second + (b.second - a.second) * on)
      val outputs = listOf<Pair<Float?, String?>>(null to null, 5f to "", 5f to "E-15").map { (accuracy, answer) ->
        HazardAlertService.reset()
        RadarHere.reset()
        val said = drive(path, accuracy) { _, _ -> answer }.map { "${it.alert.hazard.id} ${it.north} ${HazardAlertService.speech(it.alert)}" }
        said + "button ${RadarHere.isOffered(clock)}"
      }
      warnings += outputs[0].size - 1
      assertEquals(z.id, outputs[0], outputs[1])
      assertEquals(z.id, outputs[0], outputs[2])
    }
    assertTrue("$warnings warnings", warnings > 200)
    assertFalse(lookups == 0)
  }
}

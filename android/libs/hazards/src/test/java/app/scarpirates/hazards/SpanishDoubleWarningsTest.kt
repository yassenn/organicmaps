package app.scarpirates.hazards

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Spain's watched stretches (DGT "tramos INVIVE") that begin at one spot of one road. The DGT lists some
 * twice, one inside another, or a few metres of one just before the next. On a drive with the road's number
 * known, both speak, usually a second apart, and the second cuts the first one off. The places, by the DGT's kilometres:
 *
 * LR-131 2.51-3.82 twice; N-521 31.0-41.7, 41.59-41.61, 41.69-42.51 and 41.70-42.51;
 * CM-211 33.8-38.78 and 38.78-38.9; N-211 91.47-108.39 and 108.36-108.45.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SpanishDoubleWarningsTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_798_300_000_000L
  private val rows by lazy { File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }

  /** A drive along [road] through the ends of its stretches: (stretch, 0 = first end of its line, 1 = last). */
  private class Place(val road: String, val stretches: List<Int>, val way: List<Pair<Int, Int>>)

  private val doubles = listOf(
    Place("LR-131", listOf(654, 663), listOf(654 to 0, 654 to 1)),
    Place("N-521", listOf(246, 253, 254, 263), listOf(246 to 0, 246 to 1, 263 to 1)),
    Place("CM-211", listOf(430, 453), listOf(430 to 0, 430 to 1, 453 to 1)),
    Place("N-211", listOf(1155, 1172), listOf(1172 to 0, 1172 to 1, 1155 to 1, 1155 to 0)),
  )

  /** A short stretch and 29 km that follow it: the second begins 590 m after the first, and must be told. */
  private val goesOn = Place("A-230", listOf(1302, 1305), listOf(1302 to 0, 1302 to 1, 1305 to 1))

  private class Said(val atM: Double, val alert: HazardAlert)

  private class Drive(val said: List<Said>, val fixes: List<Pair<Double, List<Double>>>, val turnedAtM: Double)

  @Before
  fun load() {
    HazardAlertService.applyDistanceFactor(1f)
    val store = HazardStore(context)
    try {
      TripPack.apply(store, rows)
    } finally {
      store.close()
    }
  }

  private fun id(n: Int) = "dgt-invive-guid_tramo_invive_$n-mid"

  private fun stretch(n: Int) = rows.single { it.id == id(n) }

  /**
   * One position a second at 90 km/h, from 1.5 km before the first point; what the stretches of [place] say.
   * With [turnM], he goes straight on for that long past the last point, turns round and drives it all back.
   */
  private fun drive(place: Place, back: Boolean, withRoute: Boolean, turnM: Double? = null): Drive {
    HazardAlertService.reset()
    clock += 6 * 3_600_000L
    val way = place.way.map { (n, end) -> stretch(n).line!![end] }.let { if (back) it.reversed() else it }
    val first = WatchedZone.meters(way[0][0], way[0][1], way[1][0], way[1][1])
    // The first leg can be a few metres long: run up along the line to the last point instead.
    val aim = if (first < 100) way.last() else way[1]
    val aimM = WatchedZone.meters(way[0][0], way[0][1], aim[0], aim[1])
    val there = listOf(List(2) { way[0][it] + (way[0][it] - aim[it]) * 1_500 / aimM }) + way
    val path = if (turnM == null) there else {
      val (p, q) = there.takeLast(2)
      val last = WatchedZone.meters(p[0], p[1], q[0], q[1])
      there + listOf(List(2) { q[it] + (q[it] - p[it]) * turnM / last }) + there.reversed()
    }
    val route = if (withRoute) path.flatten().toDoubleArray() else null
    val roads = if (withRoute) RouteRoads.parse("${path.size - 1}\t${place.road}\n", path.size - 1) else null
    val ids = place.stretches.map(::id).toSet()
    val said = ArrayList<Said>()
    val fixes = ArrayList<Pair<Double, List<Double>>>()
    var driven = 0.0
    var turnedAtM = 0.0
    for ((leg, ends) in path.zipWithNext().withIndex()) {
      val (p, q) = ends
      if (leg == there.size) turnedAtM = driven
      val m = WatchedZone.meters(p[0], p[1], q[0], q[1])
      val steps = Math.max(1, Math.ceil(m / 25).toInt())
      val heading = (Math.toDegrees(Math.atan2((q[1] - p[1]) * Math.cos(Math.toRadians(p[0])), q[0] - p[0])) + 360) % 360
      for (i in 0 until steps) {
        clock += 1_000
        val at = List(2) { p[it] + (q[it] - p[it]) * i / steps }
        val alert = HazardAlertService.nextAlert(context, HazardFix(at[0], at[1], heading, 25.0, place.road), route, clock, roads = roads)
        if (alert != null && alert.hazard.id in ids) said.add(Said(driven, alert))
        fixes.add(driven to at)
        driven += m / steps
      }
    }
    return Drive(said, fixes, turnedAtM)
  }

  private fun everyDrive(places: List<Place>, check: (Place, String, Drive) -> Unit) {
    for (place in places) for (back in listOf(false, true)) for (withRoute in listOf(false, true)) {
      check(place, "${place.road}${if (back) " back" else ""}${if (withRoute) " on a route" else ""}", drive(place, back, withRoute))
    }
  }

  @Test
  fun stretchesThatBeginAtOneSpotAreOneWarning() {
    val twice = ArrayList<String>()
    everyDrive(doubles) { _, name, d ->
      for ((a, b) in d.said.zipWithNext()) if (b.atM - a.atM < 300) {
        twice.add("$name: \"${HazardAlertService.speech(a.alert)}\", ${Math.round(b.atM - a.atM)} m later \"${HazardAlertService.speech(b.alert)}\"")
      }
    }
    assertEquals("", twice.joinToString("\n"))
  }

  /** Whatever becomes one warning, the driver is on no stretch that a warning before did not reach. */
  @Test
  fun everyMetreOfEveryStretchIsAnnounced() {
    val untold = ArrayList<String>()
    everyDrive(doubles + goesOn) { place, name, d ->
      val lines = place.stretches.map { stretch(it).line!! }
      val missed = d.fixes.filter { (m, at) ->
        val isOn = lines.any { line ->
          val here = WatchedZone.project(line, at[0], at[1])
          val length = WatchedZone.meters(line[0][0], line[0][1], line[1][0], line[1][1])
          here.distanceM < 30 && here.alongM > 1 && here.alongM < length - 1
        }
        // 150 m: these lengths are straight lines, the drive has corners.
        isOn && d.said.none { it.atM <= m && it.atM + it.alert.distanceM + it.alert.zoneLengthM!! + 150 >= m }
      }
      if (missed.isNotEmpty()) untold.add("$name: ${missed.size} positions, from ${Math.round(missed[0].first)} m")
    }
    assertEquals("", untold.joinToString("\n"))
  }

  // A straight road north along one meridian, places in metres along it.
  private fun lat(m: Double) = 40.0 + m / 111_132.0

  private fun made(id: String, from: Double, to: Double, road: String? = "N-340", type: HazardType = HazardType.MOBILE_CAMERA, approxM: Int? = null) =
    Hazard(
      id = id, type = type, lat = lat((from + to) / 2), lon = 0.0, createdAt = "2026-12-22T00:00:00Z", road = road,
      line = listOf(listOf(lat(from), 0.0), listOf(lat(to), 0.0)), approxM = approxM,
    )

  /** Warnings on the straight road [from] -> [to], one position a second at 90 km/h. */
  private fun straight(engine: HazardAlertEngine, rows: List<Hazard>, from: Double, to: Double, answers: Map<String, UserDirection> = emptyMap(), speed: Double = 25.0): List<Said> {
    val said = ArrayList<Said>()
    val steps = (Math.abs(to - from) / speed).toInt()
    for (i in 0..steps) {
      clock += 1_000
      val m = from + (to - from) * i / steps
      engine.onLocation(HazardFix(lat(m), 0.0, if (to > from) 0.0 else 180.0, speed, null), clock, rows, answers)?.let { said.add(Said(m, it)) }
    }
    return said
  }

  private fun List<Said>.ids() = map { it.alert.hazard.id }

  @Test
  fun aShortStretchAndTheLongOneBehindItAreOneWarningEachWay() {
    val engine = HazardAlertEngine()
    val rows = listOf(made("short", 0.0, 120.0), made("long", 120.0, 5_120.0))
    val out = straight(engine, rows, -3_000.0, 8_000.0)
    assertEquals(listOf("short"), out.ids())
    assertEquals(5_120.0, out[0].alert.zoneLengthM!!, 20.0)
    assertEquals(listOf("long"), out[0].alert.joined.map { it.hazard.id })
    // The way back begins 5 km before the short one: each speaks at its own way in.
    assertEquals(listOf("long", "short"), straight(engine, rows, 8_000.0, -3_000.0).ids())
  }

  @Test
  fun theWarningReachesTheFarthestEndWhicheverStretchComesFirst() {
    for (rows in listOf(listOf(made("a", 0.0, 9_000.0), made("b", 50.0, 90.0)), listOf(made("a", 0.0, 900.0), made("b", 250.0, 2_000.0)))) {
      val farthest = rows.maxOf { maxOf(it.line!![0][0], it.line!![1][0]) }
      for (order in listOf(rows, rows.reversed())) {
        val said = straight(HazardAlertEngine(), order, -3_000.0, 200.0)
        assertEquals(listOf("a"), said.ids())
        assertEquals((farthest - lat(0.0)) * 111_132.0, said[0].alert.zoneLengthM!!, 20.0)
      }
    }
  }

  /** Told from 1,080 m away, farther than a single stretch ever is: its mark must last until he is there. */
  @Test
  fun atHighSpeedTheSecondStretchIsNotToldAgain() {
    val rows = listOf(made("a", 0.0, 3_000.0), made("b", 280.0, 6_000.0))
    for (speed in listOf(35.0, 42.0, 45.0, 55.0)) {
      val engine = HazardAlertEngine()
      assertEquals("at $speed m/s", listOf("a"), straight(engine, rows, -3_000.0, 9_000.0, speed = speed).ids())
      assertEquals("back at $speed m/s", listOf("b", "a"), straight(engine, rows, 9_000.0, -3_000.0, speed = speed).ids())
    }
  }

  /** He passes the stretches of the N-521, turns round a little past the last one, and is told of all of them again. */
  @Test
  fun afterAUTurnTheWayBackIsTold() {
    val n521 = doubles.single { it.road == "N-521" }
    val silent = ArrayList<String>()
    for (turnM in listOf(1_050.0, 1_150.0, 1_250.0)) for (back in listOf(false, true)) {
      val d = drive(n521, back, withRoute = false, turnM = turnM)
      val told = d.said.filter { it.atM >= d.turnedAtM }.flatMap { listOf(it.alert) + it.alert.joined }.map { it.hazard.id }.toSet()
      val missing = n521.stretches.filter { id(it) !in told }
      if (missing.isNotEmpty()) silent.add("${if (back) "back, " else ""}$turnM m past the end: $missing")
    }
    assertEquals("", silent.joinToString("\n"))
  }

  /** Two arms of one road that begin together and lead 60 degrees apart are not one length. */
  @Test
  fun armsOfAForkAreNotAddedUp() {
    val east = 3_000 * Math.sin(Math.toRadians(60.0)) / (111_320.0 * Math.cos(Math.toRadians(40.0)))
    val arm = made("arm", 0.0, 1_500.0).copy(line = listOf(listOf(lat(0.0), 0.0), listOf(lat(1_500.0), east)))
    val said = straight(HazardAlertEngine(), listOf(made("ahead", 0.0, 5_000.0), arm), -3_000.0, 1_000.0)
    assertEquals(setOf("ahead", "arm"), said.ids().toSet())
    assertEquals(emptyList<HazardAlert>(), said.flatMap { it.alert.joined })
  }

  @Test
  fun aStretchThatBeginsLaterSpeaksForItself() {
    val said = straight(HazardAlertEngine(), listOf(made("a", 0.0, 590.0), made("b", 590.0, 9_000.0)), -3_000.0, 2_000.0)
    assertEquals(listOf("a", "b"), said.ids())
    assertEquals(590.0, said[0].alert.zoneLengthM!!, 10.0)
  }

  @Test
  fun whatIsNotTheSameWatchOnTheSameRoadStaysItsOwnWarning() {
    val a = made("a", 0.0, 3_000.0)
    val others = mapOf(
      "another number" to made("b", 10.0, 4_000.0, road = "N-232"),
      "no number" to made("b", 10.0, 4_000.0, road = null),
      "another kind" to made("b", 10.0, 4_000.0, type = HazardType.DANGER_ZONE),
      "a Moroccan zone" to made("b", 10.0, 4_000.0, type = HazardType.POSSIBLE_RADAR),
      "an estimated place" to made("b", 10.0, 4_000.0, approxM = 500),
    )
    for ((what, b) in others) {
      val said = straight(HazardAlertEngine(), listOf(a, b), -3_000.0, 2_000.0)
      assertEquals(what, setOf("a", "b"), said.ids().toSet())
      assertEquals(what, emptyList<HazardAlert>(), said.flatMap { it.alert.joined })
    }
    // The driver said something about one of the two and not the other.
    val said = straight(HazardAlertEngine(), listOf(a, made("b", 10.0, 4_000.0)), -3_000.0, 2_000.0, mapOf("a" to UserDirection.OPPOSITE))
    assertEquals(setOf("a", "b"), said.ids().toSet())
  }

  @Test
  fun aCameraAtTheSameSpotStillWarns() {
    val camera = Hazard(id = "camera", type = HazardType.FIXED_CAMERA, lat = lat(100.0), lon = 0.0, createdAt = "2026-12-22T00:00:00Z", road = "N-340")
    val said = straight(HazardAlertEngine(), listOf(made("a", 0.0, 3_000.0), made("b", 0.0, 3_000.0), camera), -3_000.0, 2_000.0)
    assertEquals(listOf("a", "camera"), said.ids())
  }

  /** The other half of the road, behind the driver who joins where the two meet, adds nothing to the length. */
  @Test
  fun aStretchThatLeadsBackIsNotAddedToTheOneAhead() {
    val rows = listOf(made("ahead", 0.0, 3_000.0), made("behind", 0.0, -8_000.0))
    // From a side road 200 m to the west, going north-east onto the road just where they meet.
    val lon = -200 / (111_320.0 * Math.cos(Math.toRadians(40.0)))
    val alert = HazardAlertEngine().onLocation(HazardFix(lat(-200.0), lon, 45.0, 25.0, null), clock, rows)!!
    assertEquals(emptyList<HazardAlert>(), alert.joined)
    assertEquals("ahead", alert.hazard.id)
    assertEquals(3_000.0, alert.zoneLengthM!!, 10.0)
  }

  @Test
  fun theCardShowsTheWholeStretchUntilItsFarthestEnd() {
    val (short, long) = made("short", 0.0, 120.0) to made("long", 120.0, 5_120.0)
    val engine = HazardAlertEngine()
    val tracker = HazardWarningTracker()
    val left = HashMap<Int, Double?>()
    for (i in 0..260) {
      clock += 1_000
      val m = -1_000.0 + 25 * i
      val fix = HazardFix(lat(m), 0.0, 0.0, 25.0, null)
      tracker.onFix(fix, engine.onLocation(fix, clock, listOf(short, long)), clock) { true }
      left[m.toInt()] = tracker.current?.let { it.distanceM + it.zoneLengthM!! }
    }
    // From the driver to the far end at 5,120 m, before the first stretch, on it and long past it.
    for (m in listOf(-400, -100, 50, 1_000, 4_000)) assertEquals("at $m m", 5_120.0 - m, left.getValue(m)!!, 60.0)
    assertEquals(null, left.getValue(5_400))
  }
}

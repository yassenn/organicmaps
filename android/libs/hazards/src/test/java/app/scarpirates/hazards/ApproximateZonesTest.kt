package app.scarpirates.hazards

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Drives every possible-radar zone of the shipped pack, both ways, with the whole pack in the database. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ApproximateZonesTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_798_300_000_000L
  private val rows by lazy { File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }
  private val zones by lazy { rows.filter { it.type == HazardType.POSSIBLE_RADAR } }

  private class Drive(val warned: List<Hazard>, val offered: Int, val fixes: Int, val atM: List<Double>)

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

  private fun metres(a: List<Double>, b: List<Double>) =
    Math.hypot((a[0] - b[0]) * 111_132.0, (a[1] - b[1]) * 111_320.0 * Math.cos(Math.toRadians(a[0])))

  private fun runUpTo(line: List<List<Double>>): List<Double> {
    val leg = metres(line[0], line[1])
    return listOf(line[0][0] + (line[0][0] - line[1][0]) * 1_500 / leg, line[0][1] + (line[0][1] - line[1][1]) * 1_500 / leg)
  }

  /** [line] without its first [m] metres. */
  private fun startingAt(line: List<List<Double>>, m: Double): List<List<Double>> {
    var left = m
    for (k in 1 until line.size) {
      val leg = metres(line[k - 1], line[k])
      if (leg > left) return listOf(List(2) { line[k - 1][it] + (line[k][it] - line[k - 1][it]) * left / leg }) + line.drop(k)
      left -= leg
    }
    return line
  }

  /** Along [line] in steps of at most 100 m, after 1.5 km in a straight line towards it ([runUp]). */
  private fun drive(line: List<List<Double>>, road: String?, route: Boolean = false, runUp: Boolean = true): Drive {
    HazardAlertService.reset()
    RadarHere.reset()
    clock += 6 * 3_600_000L
    val path = (if (runUp) listOf(runUpTo(line)) else emptyList()) + line
    val along = if (route) path.flatten().toDoubleArray() else null
    val warned = ArrayList<Hazard>()
    val atM = ArrayList<Double>()
    var driven = 0.0
    var offered = 0
    var fixes = 0
    for (k in 1 until path.size) {
      val (p, q) = path[k - 1] to path[k]
      val n = Math.max(1, Math.ceil(metres(p, q) / 100).toInt())
      val heading = (Math.toDegrees(Math.atan2((q[1] - p[1]) * Math.cos(Math.toRadians(p[0])), q[0] - p[0])) + 360) % 360
      for (i in 0 until n) {
        clock += 4_000
        val fix = HazardFix(p[0] + (q[0] - p[0]) * i / n, p[1] + (q[1] - p[1]) * i / n, heading, 25.0, road)
        RadarHere.onFix(fix, 5f, clock)
        HazardAlertService.nextAlert(context, fix, along, clock)?.let {
          warned.add(it.hazard)
          atM.add(driven)
        }
        driven += metres(p, q) / n
        if (k > 1) {
          fixes++
          if (RadarHere.isOffered(clock)) offered++
        }
      }
    }
    return Drive(warned, offered, fixes, atM)
  }

  /** The number the zone's road has today, as the phone's map writes it: RN1, RP3615, RR322. */
  private fun roadOf(zone: Hazard) = "R" + zone.road!!.substringBefore(' ')

  @Test
  fun everyZoneWarnsOnceEachWayAndOffersTheButton() {
    assertEquals(41, zones.size)
    val wrong = ArrayList<String>()
    val noButton = java.util.TreeSet<String>()
    for (z in zones) for ((way, line) in listOf("on" to z.line!!, "back" to z.line!!.reversed())) for (route in listOf(false, true)) for (road in listOf(roadOf(z), null)) {
      val d = drive(line, road, route)
      val own = d.warned.count { it.id == z.id }
      val twice = d.warned.groupBy { it.id }.filter { it.value.size > 1 }.keys
      // One warning at one spot: no camera warning just before or after the zone's own.
      val zoneAt = d.warned.indexOfFirst { it.id == z.id }
      val close = d.warned.indices.filter { it != zoneAt && zoneAt >= 0 && Math.abs(d.atM[it] - d.atM[zoneAt]) < 300 && d.warned[it].type == HazardType.FIXED_CAMERA }
      if (close.isNotEmpty()) wrong.add("${z.id} $way route=$route road=$road: at one spot with ${close.map { d.warned[it].id to Math.round(d.atM[it] - d.atM[zoneAt]) }}")
      if (own != 1 || twice.isNotEmpty()) wrong.add("${z.id} $way route=$route road=$road: own $own, twice $twice, all ${d.warned.map { it.id }}")
      if (d.offered < d.fixes * 0.9) noButton.add("${z.id} $way ${d.offered}/${d.fixes}")
    }
    println("BUTTON $noButton")
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    assertEquals(emptySet<String>(), noButton)
  }

  @Test
  fun zonesThatMeetWarnOnceEachAlongTheWholeRoad() {
    for (chain in listOf(listOf(364, 375, 362, 363, 374, 376), listOf(294, 295), listOf(260, 262))) {
      val ids = chain.map { "ma-bo7052-row-$it" }
      val line = ids.flatMap { id -> zones.single { it.id == id }.line!! }
      for ((want, way) in listOf(ids to line, ids.reversed() to line.reversed())) {
        val got = drive(way, if (chain[0] == 294) "RN6" else "RN1").warned.map { it.id }
        assertEquals(want, got.filter { it.startsWith("ma-bo7052-row-") })
        assertEquals("nothing twice: $got", got.size, got.toSet().size)
      }
    }
  }

  @Test
  fun theOldN1PastAzemmourIsTodaysR320() {
    val moved = listOf(363, 374, 376).map { row -> zones.single { it.id == "ma-bo7052-row-$row" } }
    assertEquals(listOf("N1/P3449/R320", "R320", "R320"), moved.map { it.road!!.substringBefore(" (old N1) ") })
    // Whichever of its numbers the map on the phone has.
    for (z in moved.drop(1)) for (road in listOf("RR320", "R320", "RN1", null)) assertEquals("${z.id} $road", 1, drive(z.line!!, road).warned.count { it.id == z.id })
    // Today's N1, inland (old P3427): nothing there any more.
    val inland = listOf(listOf(33.2737, -8.3467), listOf(33.2504, -8.3552), listOf(33.2205, -8.3686))
    assertEquals(emptyList<String>(), drive(inland, "RN1").warned.map { it.id }.filter { it == moved[1].id || it == moved[2].id })
  }

  @Test
  fun noTwoZonesOfAnyKindSpeakAtOneSpot() {
    val all = rows.filter { WatchedZone.isZone(it) }
    println("KINDS " + all.groupingBy { "${it.type} ${it.id.substringBefore('-')}" }.eachCount())
    val wrong = java.util.TreeSet<String>()
    val silent = ArrayList<String>()
    // Spain's stretches overlap in the DGT's own list, and nothing is asked of them here: they are driven and
    // counted with SCAR_ALL_ZONES=1 only (7 minutes; 2026-12-26: 383 pairs speak within 300 m of each other, 135 with the road known).
    val spainToo = System.getenv("SCAR_ALL_ZONES") == "1"
    // Two can only speak at one spot where their lines come near each other: drive those, and all of Morocco's.
    fun box(z: Hazard) = z.line!!.let { l -> listOf(l.minOf { it[0] }, l.maxOf { it[0] }, l.minOf { it[1] }, l.maxOf { it[1] }) }
    val boxes = all.associate { it.id to box(it) }
    fun near(a: Hazard, b: Hazard): Boolean {
      val (p, q) = boxes.getValue(a.id) to boxes.getValue(b.id)
      if (p[0] > q[1] + 0.02 || q[0] > p[1] + 0.02 || p[2] > q[3] + 0.02 || q[2] > p[3] + 0.02) return false
      return listOf(a to b, b to a).any { (x, y) ->
        x.line!!.zipWithNext().any { (s, e) ->
          val n = Math.max(1, Math.ceil(metres(s, e) / 300).toInt())
          (0..n).any { i -> WatchedZone.project(y.line!!, s[0] + (e[0] - s[0]) * i / n, s[1] + (e[1] - s[1]) * i / n).distanceM < 1_000 }
        }
      }
    }
    val drivenZones = all.filter { z -> z.id.startsWith("ma-") || spainToo && all.any { it.id != z.id && near(z, it) } }
    println("DRIVEN ${drivenZones.size} of ${all.size}")
    for (z in drivenZones) {
      val numbers = WatchedZone.refsFor(z, z.road).joinToString("/")
      val ways = if (WatchedZone.isOneWay(z)) listOf(z.line!!) else listOf(z.line!!, z.line!!.reversed())
      for (line in ways) for (road in listOf(numbers.ifEmpty { null }, null).distinct()) {
        // Where the way in lies in the zone before, the drive begins 100 m into this one: that one was announced
        // long ago. How a drive through both goes: zonesThatMeetWarnOnceEachAlongTheWholeRoad.
        val from = runUpTo(line)
        val inOther = all.any { o ->
          o.id != z.id && near(z, o) && (0..15).any { i ->
            WatchedZone.project(o.line!!, from[0] + (line[0][0] - from[0]) * i / 15, from[1] + (line[0][1] - from[1]) * i / 15).distanceM < 60
          }
        }
        val d = drive(if (inOther) startingAt(line, 100.0) else line, road, runUp = !inOther)
        val spoken = d.warned.indices.filter { WatchedZone.isZone(d.warned[it]) }
        if (spoken.none { d.warned[it].id == z.id }) silent.add("${z.id} $road")
        for ((a, b) in spoken.zipWithNext()) if (d.atM[b] - d.atM[a] < 300)
          wrong.add("${listOf(d.warned[a].id, d.warned[b].id).sorted()} ${if (road == null) "road unknown" else "on $road"}, ${Math.round(d.atM[b] - d.atM[a])} m apart")
      }
    }
    println("SILENT ${silent.size} ${silent.take(20)}")
    println("CLOSE ${wrong.size}\n" + wrong.joinToString("\n"))
    assertEquals(emptyList<String>(), wrong.filter { "ma-bo7052" in it })
  }

  @Test
  fun aKnownCameraSilencesAProvenZoneAndNotAnApproximateOne() {
    // The N1 at Bouknadel: cameras stand where row 208 is estimated to be.
    val z = zones.single { it.id == "ma-bo7052-row-208" }
    val near = drive(z.line!!, "RN1")
    assertTrue(near.warned.map { it.id }.containsAll(listOf(z.id, "osm-n11948911676")))
    assertTrue(near.offered > 0)
    val store = HazardStore(context)
    try {
      store.upsert(listOf(z.copy(approxM = null)))
    } finally {
      store.close()
    }
    assertEquals(0, drive(z.line!!, "RN1").warned.count { it.id == z.id })
  }

  @Test
  fun theDriversOwnMarkSilencesAnApproximateZoneThatWayOnly() {
    for (row in listOf(208, 233)) {
      val z = zones.single { it.id == "ma-bo7052-row-$row" }
      val line = z.line!!
      val k = line.size / 2
      val heading = (Math.toDegrees(Math.atan2((line[k + 1][1] - line[k][1]) * Math.cos(Math.toRadians(line[k][0])), line[k + 1][0] - line[k][0])) + 360) % 360
      val mark = Hazard(id = RadarHere.MARK_PREFIX + row, type = HazardType.FIXED_CAMERA, lat = line[k][0], lon = line[k][1],
        heading = Math.round(heading).toInt() % 360, createdAt = "2026-12-26T00:00:00Z", road = z.road)
      val store = HazardStore(context)
      try {
        store.upsert(listOf(mark))
      } finally {
        store.close()
      }
      val on = drive(line, roadOf(z))
      assertEquals("$row: ${on.warned.map { it.id }}", 0, on.warned.count { it.id == z.id })
      assertEquals("$row: the mark speaks", 1, on.warned.count { it.id == mark.id })
      assertEquals("$row: nothing left to declare", 0, on.offered)
      val back = drive(line.reversed(), roadOf(z))
      assertEquals("$row: the other way the zone speaks", 1, back.warned.count { it.id == z.id })
      assertTrue("$row: and asks", back.offered > 0)
    }
  }

  @Test
  fun onAnotherRoadBesideThemTheyStaySilent() {
    for (z in zones) assertEquals(z.id, 0, drive(z.line!!, "A99").warned.count { it.id == z.id })
  }

  @Test
  fun theFlagIsReadFromTheStoreAndARowWithFieldsNobodyKnowsStillLoads() {
    val store = HazardStore(context)
    try {
      val row = store.activeHazardById("ma-bo7052-row-208", HazardTimes.nowUtc(clock))!!
      assertEquals(149, row.approxM)
      assertTrue(row.isApproximate)
      assertEquals(null, store.activeHazardById("ma-bo7052-row-243", HazardTimes.nowUtc(clock))!!.approxM)
    } finally {
      store.close()
    }
    // What an app without the field does with it: this one with a field it does not know.
    val json = """{"id":"x","type":"possible_radar","lat":34.0,"lon":-5.0,"created_at":"2021-12-30T00:00:00Z","approx_zzz":2000,"line":[[34.0,-5.0],[34.1,-5.0]]}"""
    assertEquals(HazardType.POSSIBLE_RADAR, HazardGson.create().fromJson(json, Hazard::class.java).type)
  }
}

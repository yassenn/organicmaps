package app.scarpirates.hazards

import app.scarpirates.hazards.RadarHere.Result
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

/** The "Radar here" button over the real database and alert path: when it is offered and what a tap leaves behind. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class RadarHereTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_798_300_000_000L

  /** Km north / east of 34 N, 5 W. */
  private fun at(northKm: Double, eastKm: Double = 0.0) = listOf(34.0 + northKm / 111.132, -5.0 + eastKm / 92.29)

  private fun zone(id: String, type: HazardType, line: List<List<Double>>, road: String?) = Hazard(
    id = id, type = type, lat = line[line.size / 2][0], lon = line[line.size / 2][1], createdAt = "2026-12-22T00:00:00Z",
    road = road, line = line,
  )

  private val moroccan = zone("ma-bo7052-r1", HazardType.POSSIBLE_RADAR, (0..10).map { at(it.toDouble()) }, "N1")
  private val motorwayNorth = zone("ma-bo7052-a3-n", HazardType.DANGER_ZONE, listOf(at(0.0), at(10.0)), "A3")
  private val motorwaySouth = zone("ma-bo7052-a3-s", HazardType.DANGER_ZONE, listOf(at(10.0), at(0.0)), "A3")
  private val spanish = zone("dgt-invive-1", HazardType.MOBILE_CAMERA, listOf(at(0.0), at(10.0)), "N-340")

  @Before
  fun fresh() {
    HazardAlertService.applyDistanceFactor(1f)
    HazardAlertService.reset()
    RadarHere.reset()
  }

  private fun <T> store(block: (HazardStore) -> T): T {
    val store = HazardStore(context)
    try {
      return block(store)
    } finally {
      store.close()
    }
  }

  private fun put(vararg rows: Hazard) = store { it.upsert(rows.toList()) }
  private fun marks() = store { it.marks(HazardTimes.nowUtc(clock)) }
  private val offered get() = RadarHere.isOffered(clock)
  private fun tap() = RadarHere.tap(context, clock)

  private fun fix(p: List<Double>, heading: Double?, route: DoubleArray? = null, accuracy: Float? = 5f, speed: Double = 25.0): HazardAlert? {
    clock += 1_000
    val fix = HazardFix(p[0], p[1], heading, speed)
    RadarHere.onFix(fix, accuracy, clock)
    return HazardAlertService.nextAlert(context, fix, route, clock)
  }

  /** Drives north or south in 25 m steps; every warning with the km it came at. */
  private fun drive(fromKm: Double, toKm: Double, eastKm: Double = 0.0, route: DoubleArray? = null): List<Pair<Double, Hazard>> {
    val out = ArrayList<Pair<Double, Hazard>>()
    val steps = Math.round(Math.abs(toKm - fromKm) / 0.025).toInt()
    for (i in 0..steps) {
      val km = fromKm + (toKm - fromKm) * i / steps
      fix(at(km, eastKm), if (toKm > fromKm) 0.0 else 180.0, route)?.let { out.add(km to it.hazard) }
    }
    return out
  }

  private fun later() {
    clock += 3 * 3_600_000L
  }

  private fun routeNorth(fromKm: Double, toKm: Double) = ArrayList<Double>().apply {
    var km = fromKm
    while (km <= toKm) {
      addAll(at(km))
      km += 0.1
    }
  }.toDoubleArray()

  @Test
  fun offeredFromTheEntryToTheExitInEveryKindOfZone() {
    for (rows in listOf(listOf(moroccan), listOf(motorwayNorth, motorwaySouth), listOf(spanish))) {
      for (route in listOf(null, routeNorth(-2.0, 12.0))) {
        fresh()
        put(*rows.toTypedArray())
        val label = "${rows[0].id}, route ${route != null}"
        drive(-1.5, -0.1, route = route)
        assertFalse("$label: before", offered)
        drive(-0.075, 0.05, route = route)
        assertTrue("$label: just in", offered)
        drive(0.075, 9.9, route = route)
        assertTrue("$label: just before the end", offered)
        drive(9.925, 10.1, route = route)
        assertFalse("$label: out", offered)
        store { s -> rows.forEach { s.replaceLiveSource(it.id, emptyList()) } }
      }
    }
  }

  @Test
  fun notOfferedElsewhere() {
    put(moroccan, spanish.copy(id = "dgt-invive-far", line = listOf(at(0.0, 20.0), at(10.0, 20.0)), lat = at(5.0, 20.0)[0], lon = at(5.0, 20.0)[1]))
    drive(2.0, 4.0, eastKm = 1.0) // a road 1 km beside it
    assertFalse(offered)
    fix(at(5.0, 0.05), 90.0) // crossing it
    assertFalse(offered)
  }

  @Test
  fun aRoadThatBendsAwayFromTheZonesTwoEndsIsStillTheZone() {
    put(spanish)
    // Bulges 1.4 km to the east halfway.
    fun road(km: Double) = at(km, 1.4 * Math.sin(Math.PI * km / 10))
    for (i in 1..199) {
      val km = i * 0.05
      val a = road(km - 0.05)
      val b = road(km)
      fix(b, (Math.toDegrees(Math.atan2((b[1] - a[1]) * 92.29, (b[0] - a[0]) * 111.132)) + 360) % 360)
      assertTrue("km $km", offered)
    }
    fix(at(5.0, 4.0), 90.0) // turned off, 4 km away
    assertFalse(offered)
  }

  @Test
  fun hiddenOnAnAverageSpeedSection() {
    put(spanish, Hazard("dgt-tramo-1", HazardType.FIXED_CAMERA, at(4.0)[0], at(4.0)[1], createdAt = "2026-12-22T00:00:00Z",
      road = "N-340", line = listOf(at(3.0), at(5.0))))
    drive(0.0, 2.9)
    assertTrue(offered)
    drive(2.925, 4.0)
    assertFalse(offered)
    drive(4.025, 5.2)
    assertTrue(offered)
    drive(4.9, 4.0) // the other way: that section does not watch it
    assertTrue(offered)
  }

  @Test
  fun twoZonesInARowEachHaveTheirOwnRadar() {
    val next = moroccan.copy(id = "ma-bo7052-r2", line = (10..20).map { at(it.toDouble()) }, lat = at(15.0)[0], lon = at(15.0)[1])
    put(moroccan, next)
    drive(-1.0, 5.0)
    assertEquals(Result.SAVED, tap())
    drive(5.025, 9.9)
    assertFalse("the first one's radar is known", offered)
    drive(9.925, 10.1)
    assertTrue("the second one's is not", offered)
    assertEquals(Result.SAVED, tap())
    drive(10.125, 12.0)
    assertFalse(offered)
    assertEquals(2, marks().size)
  }

  @Test
  fun losingTheGpsSavesNothingWrong() {
    put(moroccan)
    drive(-1.0, 3.0)
    clock += 6_000 // in a tunnel
    assertTrue(offered)
    assertEquals(Result.NO_POSITION, tap())
    clock += RadarHere.LOST_MS
    assertFalse(offered)
    assertEquals(Result.NOT_IN_ZONE, tap())
    fix(at(5.0), 0.0, accuracy = 400f)
    assertEquals("a cell-tower position is no place for a radar", Result.NO_POSITION, tap())
    assertEquals(0, marks().size)
    fix(at(5.0), 0.0)
    assertEquals(Result.SAVED, tap())
  }

  @Test
  fun theWayHeWasGoingHoldsWhileHeStandsAndNoLonger() {
    put(moroccan)
    fix(at(3.0), null, speed = 0.0)
    assertFalse("never moved: which way is not known", offered)
    assertEquals(Result.NOT_IN_ZONE, tap())
    drive(1.0, 3.0)
    fix(at(3.01), null, speed = 0.0)
    assertEquals(Result.SAVED, tap())
    assertEquals(0, marks().single().heading)
    RadarHere.remove(context, marks().single().id)
    drive(3.0, 4.0)
    fix(at(4.0), null, speed = 0.0)
    assertTrue(offered)
    // Taps before the next check, at a place far from where he last moved.
    RadarHere.onFix(HazardFix(at(4.5)[0], at(4.5)[1], null, 0.0), 5f, clock)
    assertEquals(Result.NO_DIRECTION, tap())
    assertEquals(0, marks().size)
  }

  @Test
  fun aMoroccanMarkIsAFixedRadarForThatDirectionAndSilencesTheZone() {
    for (rows in listOf(listOf(moroccan), listOf(motorwayNorth, motorwaySouth))) {
      fresh()
      put(*rows.toTypedArray())
      assertEquals("first trip: the zone", 1, drive(-1.5, 6.0).size)
      assertEquals(Result.SAVED, tap())
      val mark = marks().single()
      assertEquals(HazardType.FIXED_CAMERA, mark.type)
      assertNull(mark.expiresAt)
      assertEquals(at(6.0)[0], mark.lat, 1e-9)
      assertEquals(at(6.0)[1], mark.lon, 1e-9)
      assertEquals(0, mark.heading)
      assertEquals("nothing more on this trip", 0, drive(6.0, 12.0).size)
      later()
      val back = drive(12.0, -2.0)
      assertEquals("the other way the zone still speaks, once", listOf(rows.last().id), back.map { it.second.id })
      later()
      for (route in listOf(null, routeNorth(-2.0, 13.0))) {
        val again = drive(-2.0, 13.0, route = route)
        assertEquals("the radar, not the zone; route ${route != null}", listOf(mark.id), again.map { it.second.id })
        assertEquals(5.5, again[0].first, 0.05)
        later()
      }
      // Joining past the radar: its place is known, so the zone has nothing to say.
      assertEquals(0, drive(7.0, 12.0).size)
      assertFalse(offered)
      store { s -> (rows.map { it.id } + mark.id).forEach { s.replaceLiveSource(it, emptyList()) } }
      later()
    }
  }

  @Test
  fun aSpanishMarkIsASightingThatExpiresAndTheZoneStays() {
    put(spanish)
    drive(-1.5, 6.0)
    assertEquals(Result.SAVED, tap())
    val mark = marks().single()
    assertEquals(HazardType.MOBILE_CAMERA, mark.type)
    assertEquals(HazardTimes.nowUtc(clock + 2 * 3_600_000L), mark.expiresAt)
    assertEquals("not on the spot", 0, drive(6.0, 7.0).size)
    assertTrue("another one may stand further on", offered)
    drive(7.0, 14.0)
    drive(14.0, -5.0, eastKm = 20.0)
    val again = drive(-5.0, 14.0).map { it.second.id }
    assertEquals("both the zone and the sighting", setOf(spanish.id, mark.id), again.toSet())
    later()
    assertEquals(0, marks().size)
    assertEquals(listOf(spanish.id), drive(-5.0, 14.0).map { it.second.id })
  }

  @Test
  fun aDoubleTapIsOneMark() {
    for (z in listOf(moroccan, spanish)) {
      fresh()
      put(z)
      drive(-1.0, 3.0)
      assertEquals(Result.SAVED, tap())
      clock += 300
      assertEquals(Result.ALREADY_MARKED, tap())
      fix(at(3.1), 0.0)
      assertEquals(Result.ALREADY_MARKED, tap())
      assertEquals(1, marks().size)
      if (z === spanish) {
        // An hour later at the same place: the same radar, seen again.
        clock += 3_600_000L
        fix(at(3.05), 0.0)
        assertEquals(Result.ALREADY_MARKED, tap())
        assertEquals(HazardTimes.nowUtc(clock + 2 * 3_600_000L), marks().single().expiresAt)
      }
      store { s -> (marks().map { it.id } + z.id).forEach { s.replaceLiveSource(it, emptyList()) } }
      later()
    }
  }

  @Test
  fun undoTakesItBackForEightSeconds() {
    put(moroccan)
    drive(-1.0, 3.0)
    assertEquals(Result.SAVED, tap())
    val saved = RadarHere.undoable(clock + 7_900)
    assertNotNull(saved)
    assertNull(RadarHere.undoable(clock + 8_000))
    assertTrue(RadarHere.remove(context, saved!!.mark.id))
    assertNull(RadarHere.undoable(clock))
    assertEquals(0, marks().size)
    fix(at(3.1), 0.0)
    assertTrue("the button is back", offered)
    assertEquals("and works at once", Result.SAVED, tap())
  }

  @Test
  fun removingAMarkLaterBringsTheZoneAndTheButtonBack() {
    put(moroccan)
    drive(-1.0, 6.0)
    tap()
    val id = marks().single().id
    later()
    assertEquals("silent", 0, drive(-1.5, 2.0).size)
    assertFalse(offered)
    assertTrue(RadarHere.remove(context, id))
    assertEquals("the zone speaks on this very pass", listOf(moroccan.id), drive(2.025, 5.0).map { it.second.id })
    assertTrue(offered)
    later()
    assertEquals("and on the next", listOf(moroccan.id), drive(-1.5, 9.0).map { it.second.id })
  }

  @Test
  fun onlyMarksCanBeRemoved() {
    val report = HazardReporter(context, HazardStore(context)).report(HazardType.POLICE, 34.0, -5.0)
    put(moroccan)
    assertFalse(RadarHere.remove(context, moroccan.id))
    assertFalse(RadarHere.remove(context, HazardReporter.LOCAL_ID_PREFIX + report.clientId))
    assertFalse(store { it.deleteMark(moroccan.id) })
    assertEquals(2, store { it.activeHazardsInBox(HazardTimes.nowUtc(), 33.0, -6.0, 35.0, -4.0) }.size)
  }

  @Test
  fun marksSurviveAPackUpdateAndARestart() {
    store { it.applyRegionBundle("trip", listOf(moroccan)) }
    drive(-1.0, 6.0)
    tap()
    val mark = marks().single()
    // The new pack renames the zone, cuts it a little differently and brings a camera beside the mark.
    val renamed = moroccan.copy(id = "ma-bo7052-new", line = (0..10).map { at(it * 1.02 - 0.1) })
    val twin = Hazard("osm-1", HazardType.FIXED_CAMERA, at(6.02)[0], at(6.02)[1], createdAt = "2026-12-22T00:00:00Z")
    store { it.applyRegionBundle("trip", listOf(renamed, twin)) }
    HazardAlertService.reset()
    RadarHere.reset()
    assertEquals(listOf(mark), marks())
    later()
    assertEquals("one warning, for one radar", 1, drive(-1.5, 12.0).size)
    assertFalse(offered)
    store { it.applyRegionBundle("trip", listOf(renamed)) }
    later()
    assertEquals(listOf(mark.id), drive(-1.5, 12.0).map { it.second.id })
  }

  @Test
  fun aMarkIsNeverSentAnywhere() {
    for (z in listOf(moroccan, spanish)) {
      fresh()
      put(z)
      drive(-1.0, 6.0)
      assertEquals(Result.SAVED, tap())
      assertEquals(emptyList<QueuedReport>(), store { it.pendingReports() })
      store { s -> s.replaceLiveSource(z.id, emptyList()) }
      later()
    }
    // The home server is switched on afterwards: a police report goes, the marks do not.
    put(spanish)
    drive(-1.0, 6.0)
    tap()
    HazardReporter(context, HazardStore(context)).report(HazardType.POLICE, 34.0, -5.0)
    val before = marks()
    assertTrue(before.isNotEmpty())
    val sent = ArrayList<QueuedReport>()
    val api = object : HazardApi {
      override fun syncRegion(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, since: String?) =
        RegionSyncResult.Failure("not asked")

      override fun uploadReports(reports: List<QueuedReport>): BatchUploadResult {
        sent.addAll(reports)
        return BatchUploadResult.Success(reports.mapTo(HashSet()) { it.clientId }, emptySet())
      }
    }
    val state = object : HazardSyncStateStore {
      override var lastServerTime: String? = null
      override var lastSyncAtMillis = 0L
    }
    store { HazardSync(api, it, state).flushReports() }
    assertEquals(listOf(HazardType.POLICE), sent.map { it.type })
    assertEquals("and an upload never takes a mark with it", before, marks())
  }
}

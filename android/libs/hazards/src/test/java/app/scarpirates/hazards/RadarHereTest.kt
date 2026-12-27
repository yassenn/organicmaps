package app.scarpirates.hazards

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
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
import org.robolectric.Shadows.shadowOf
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

  /** Taps and waits for the answer. */
  private fun tap(anywhere: Boolean = false): Result {
    var result: Result? = null
    RadarHere.tap(context, clock, anywhere) { result = it }
    settle()
    return result!!
  }

  private fun remove(id: String): Boolean {
    var removed: Boolean? = null
    RadarHere.remove(context, id) { removed = it }
    settle()
    return removed!!
  }

  private fun database() = SQLiteDatabase.openDatabase(context.getDatabasePath("hazards.db").path, null, 0)

  private fun settle() {
    RadarHere.awaitWrites()
    shadowOf(Looper.getMainLooper()).idle()
  }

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

  private fun bearing(a: List<Double>, b: List<Double>) =
    (Math.toDegrees(Math.atan2((b[1] - a[1]) * 92.29, (b[0] - a[0]) * 111.132)) + 360) % 360

  /** A mark of an earlier trip, for the way north. */
  private fun mark(northKm: Double, eastKm: Double) = Hazard(
    MARK, HazardType.FIXED_CAMERA, at(northKm, eastKm)[0], at(northKm, eastKm)[1], heading = 0, createdAt = "2026-12-22T00:00:00Z", road = "N1",
  )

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
    remove(marks().single().id)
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
  fun aMarkOffTheRouteOrOnAParallelRoadSilencesNothing() {
    val route = routeNorth(-2.0, 13.0)
    for (rows in listOf(listOf(moroccan), listOf(motorwayNorth, motorwaySouth))) {
      for (eastKm in listOf(0.03, 0.09, 0.14, 0.3, 1.0, 1.5)) {
        for (way in listOf(route, null)) {
          fresh()
          put(*rows.toTypedArray(), mark(5.0, eastKm))
          val label = "${rows[0].id}, mark $eastKm km beside it, route ${way != null}"
          val heard = drive(-2.0, 13.0, route = way).map { it.second.id }
          if (eastKm < 0.06) {
            assertEquals(label, listOf(MARK), heard)
          } else {
            assertTrue("$label: $heard", rows[0].id in heard)
          }
          drive(13.0, 13.1, route = way)
          store { s -> (rows.map { it.id } + MARK).forEach { s.replaceLiveSource(it, emptyList()) } }
          later()
        }
      }
    }
  }

  @Test
  fun aMarkOnThePartOfTheRouteOffTheZoneSilencesNothing() {
    // The route joins the zone at km 6: the mark at km 4 is on the zone, not on this drive.
    val route = doubleArrayOf(*at(6.0, 3.0).toDoubleArray(), *at(6.0).toDoubleArray(), *routeNorth(6.1, 13.0))
    put(moroccan, mark(4.0, 0.0))
    val joining = (30 downTo 1).mapNotNull { fix(at(6.0, it / 10.0), 270.0, route)?.hazard }
    assertEquals(listOf(moroccan.id), (joining + drive(6.05, 12.0, route = route).map { it.second }).map { it.id })
    assertFalse("out", offered)
  }

  @Test
  fun theButtonStaysOnAZoneWhoseRoadSwingsKilometresOffTheLineBetweenItsEnds() {
    // 68 km from end to end, 7 km off the straight line halfway: the A5 from Kénitra to Moulay Bousselham.
    fun road(km: Double) = at(km, 7.1 * Math.sin(Math.PI * km / 68))
    for (forward in listOf(true, false)) {
      fresh()
      val ends = listOf(at(0.0), at(68.0))
      val z = zone("ma-bo7052-long", HazardType.DANGER_ZONE, if (forward) ends else ends.reversed(), "A5")
      put(z)
      for (i in 1..1360) {
        val here = if (forward) i * 0.05 else 68 - i * 0.05
        val a = road(if (forward) here - 0.05 else here + 0.05)
        val b = road(here)
        fix(b, bearing(a, b))
        if (i in 2..1358) assertTrue("forward $forward, km $here", offered)
      }
      val past = if (forward) 68.2 to 180.0 else -0.2 to 0.0
      fix(at(past.first), (past.second + 180) % 360)
      assertFalse("past the other end", offered)
      store { s -> s.replaceLiveSource(z.id, emptyList()) }
      later()
    }
  }

  @Test
  fun theButtonGoesOnceHeHasClearlyLeftOrTurnedBackOut() {
    put(zone("ma-bo7052-long", HazardType.DANGER_ZONE, listOf(at(0.0), at(68.0)), "A5"))
    drive(-0.5, 20.0)
    assertTrue(offered)
    for (km in 1..300) fix(at(20.0, km / 10.0), 90.0)
    assertFalse("30 km away", offered)
    later()
    fresh()
    drive(-0.5, 5.0)
    assertTrue(offered)
    drive(5.0, -0.5)
    assertFalse("out where he came in", offered)
  }

  @Test
  fun aTapWhileTheSavedRadarIsStillShownIsNoSecondOne() {
    for (z in listOf(moroccan, spanish)) {
      fresh()
      put(z)
      drive(-1.0, 3.0)
      assertEquals(Result.SAVED, tap())
      drive(3.0, 3.24) // 9 fixes, 25 m each
      clock -= 4_500
      assertNotNull(RadarHere.undoable(clock))
      assertEquals(z.id, Result.ALREADY_MARKED, tap())
      assertEquals(1, marks().size)
      store { s -> (marks().map { it.id } + z.id).forEach { s.replaceLiveSource(it, emptyList()) } }
      later()
    }
  }

  @Test
  fun afterALongStopNearTheEndTheWayBackWarns() {
    for (rows in listOf(listOf(moroccan), listOf(motorwayNorth, motorwaySouth))) {
      for (gap in listOf(true, false)) {
        fresh()
        put(*rows.toTypedArray())
        assertEquals(1, drive(-1.5, 9.8).size)
        if (gap) later() else repeat(1080) {
          clock += 9_000 // parked with the app on: a fix now and then
          fix(at(9.8, 0.002 * (it % 3)), null, speed = 0.0)
        }
        // Setting off slowly, the GPS gives no heading yet.
        var heard = 0
        for (m in 0..20) fix(at(9.8 - m * 0.001), null, speed = 1.0)?.let { heard++ }
        for (km in 1..90) fix(at(9.78 - km * 0.1), null, speed = 25.0)?.let { heard++ }
        assertEquals("${rows[0].id}, app off $gap", 1, heard)
        store { s -> rows.forEach { s.replaceLiveSource(it.id, emptyList()) } }
        later()
      }
    }
  }

  @Test
  fun parkedPastTheEndOfAZoneItSaysNothingUntilTheCarMoves() {
    for (pastKm in listOf(0.1, 0.2, 0.3)) for (back in listOf(false, true)) for (appOn in listOf(true, false)) {
      fresh()
      put(moroccan)
      val label = "$pastKm km past, back $back, app on $appOn"
      val stop = 10 + pastKm
      assertEquals(label, 1, drive(-1.5, stop).size)
      if (!appOn) later()
      val parked = (0..1_200).mapNotNull {
        clock += 9_000
        fix(at(stop, 0.003 * (it % 3)), null, speed = 0.0)
      }
      assertEquals("$label: parked", 0, parked.size)
      val on = if (back) drive(stop, 5.0) else drive(stop, 14.0)
      assertEquals("$label: driving on", if (back) 1 else 0, on.size)
      store { s -> s.replaceLiveSource(moroccan.id, emptyList()) }
      later()
    }
  }

  /** One fix with neither heading nor, for null, speed: what a phone without satellites sends. */
  private fun bare(p: List<Double>, speed: Double? = null, everyMs: Long = 9_000): HazardAlert? {
    clock += everyMs
    val fix = HazardFix(p[0], p[1], null, speed)
    RadarHere.onFix(fix, 5f, clock)
    return HazardAlertService.nextAlert(context, fix, null, clock)
  }

  @Test
  fun parkedForHoursBeforeAZoneItSaysNothingAndWarnsOnceWhenHeSetsOff() {
    for (speed in listOf(null, 0.0)) for (beforeKm in listOf(0.3, 0.05)) for (errorKm in listOf(0.003, 0.012)) for (arrives in listOf(true, false)) {
      fresh()
      clock += 24 * 3_600_000L
      put(moroccan)
      val label = "speed $speed, $beforeKm km before, GPS error $errorKm km, drove there $arrives"
      if (arrives) assertEquals(label, 1, drive(-3.0, -beforeKm).size)
      // Three hours, all of them past the two after which a trip is a new one.
      val parked = (0..2_000).mapNotNull { bare(at(-beforeKm + errorKm * (it % 2), errorKm * (it % 3 - 1)), speed) }
      assertEquals("$label: parked", 0, parked.size)
      // Off, 20 m a fix, the phone still telling no heading.
      val off = (1..300).mapNotNull { bare(at(-beforeKm + it * 0.02), speed?.let { 20.0 }, 1_000) }
      assertEquals("$label: driving", 1, off.size)
    }
  }

  @Test
  fun gpsDriftWhileParkedIsNoSettingOff() {
    // Out to the peak and back, 10 m a fix, along the road and across it; without a speed: jumps of two fixes.
    for (speed in listOf(0.0, 0.3, null)) for (across in listOf(false, true)) for (way in listOf(1, -1)) for (hours in listOf(1, 3)) {
      fresh()
      clock += 24 * 3_600_000L
      put(moroccan)
      val label = "speed $speed, across $across, way $way, $hours h"
      val parked = (0 until hours * 400).mapNotNull { i ->
        val drift = way * if (speed == null) (if (i % 20 in 10..11) 0.07 else 0.0) else (if (i % 20 <= 9) i % 20 else 19 - i % 20) * 0.01
        bare(if (across) at(-0.3, drift) else at(-0.3 + drift), speed)
      }
      assertEquals("$label: parked", 0, parked.size)
      val off = (1..60).mapNotNull { bare(at(-0.3 + it * 0.02), speed?.let { 20.0 }, 1_000) }
      assertEquals("$label: driving", 1, off.size)
    }
  }

  @Test
  fun afterAChangeOfSettingsAPhoneWithoutSpeedStillWarns() {
    put(moroccan)
    (0..20).forEach { bare(at(-2.0 + it * 0.02), null, 1_000) }
    HazardAlertService.reset()
    assertEquals(1, (0..100).mapNotNull { bare(at(-1.5 + it * 0.02), null, 1_000) }.size)
  }

  @Test
  fun aPhoneThatAlwaysSaysSpeedZeroStillWarns() {
    put(moroccan)
    assertEquals(1, (0..100).mapNotNull { bare(at(-1.0 + it * 0.02), 0.0, 1_000) }.size)
  }

  @Test
  fun parkedTwiceForHoursIsTwoNewTrips() {
    put(moroccan)
    assertEquals(1, drive(-3.0, -0.3).size)
    repeat(2) {
      assertEquals(0, (0..1_000).mapNotNull { bare(at(-0.3)) }.size)
      assertEquals(1, (1..40).mapNotNull { bare(at(-0.3 + it * 0.02), 20.0, 1_000) }.size)
      assertEquals(0, (1..40).mapNotNull { bare(at(0.5 - it * 0.02), 20.0, 1_000) }.size)
    }
  }

  @Test
  fun startedInAQueueJustBeforeAZoneItWarnsBeforeTheZoneBegins() {
    for (speed in listOf(1.5, null)) {
      fresh()
      clock += 24 * 3_600_000L
      put(moroccan)
      val at = (0..400).mapNotNull { i -> bare(at(-0.1 + i * 0.0015), speed, 1_000)?.let { -0.1 + i * 0.0015 } }
      assertEquals("speed $speed", 1, at.size)
      assertTrue("speed $speed: at ${at[0]} km", at[0] < 0.0)
    }
  }

  @Test
  fun hoursOfCreepingThroughAZoneAreOnePass() {
    put(moroccan)
    assertEquals(1, drive(-1.5, 0.8).size)
    val creeping = (1..4_600).mapNotNull {
      clock += 1_000 // 2 m every 2 s
      fix(at(0.8 + it * 0.002), null, speed = 1.0)
    }
    assertEquals("in the queue, over 2.5 hours", 0, creeping.size)
    assertEquals("and out", 0, drive(10.0, 13.0).size)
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
  fun aTapNeverWaitsForTheDatabaseAndSaysWhatBecameOfIt() {
    put(moroccan)
    drive(-1.0, 3.0)
    val answers = ArrayList<Result>()
    val busy = database()
    busy.beginTransaction() // the database is busy: a pack is being written
    try {
      RadarHere.tap(context, clock, false) { answers.add(it) }
      assertFalse("said at once to be on its way, not to be saved", RadarHere.undoable(clock)!!.isStored)
      assertEquals(emptyList<Result>(), answers)
      RadarHere.tap(context, clock, false) { answers.add(it) }
      assertEquals("a second tap meanwhile", listOf(Result.ALREADY_MARKED), answers)
      // Undo before it is stored.
      RadarHere.remove(context, RadarHere.undoable(clock)!!.mark.id) { assertTrue(it) }
      assertNull(RadarHere.undoable(clock))
    } finally {
      busy.endTransaction()
      busy.close()
    }
    settle()
    assertEquals("taken back, whatever came first", 0, marks().size)
    fix(at(3.0), 0.0)
    assertTrue(offered)
  }

  @Test
  fun aSaveThatFailsSaysSoAndTheButtonStays() {
    put(moroccan)
    drive(-1.0, 3.0)
    database().use { it.execSQL("CREATE TRIGGER full BEFORE INSERT ON hazards BEGIN SELECT RAISE(ABORT, 'disk full'); END") }
    assertEquals(Result.FAILED, tap())
    assertNull("nothing to undo", RadarHere.undoable(clock))
    assertEquals(0, marks().size)
    database().use { it.execSQL("DROP TRIGGER full") }
    fix(at(3.0), 0.0)
    assertTrue(offered)
    assertEquals(Result.SAVED, tap())
  }

  @Test
  fun onAnyRoadATapIsAFixedRadarKeptUntilRemovedAndWarnsOnLaterPasses() {
    for (route in listOf(null, routeNorth(-2.0, 13.0))) {
      fresh()
      val label = "route ${route != null}"
      drive(1.0, 5.0, route = route)
      assertFalse("$label: no zone", offered)
      assertEquals("$label: the zones' button", Result.NOT_IN_ZONE, tap())
      assertEquals(label, Result.SAVED, tap(anywhere = true))
      val mark = marks().single()
      assertTrue(RadarHere.isMark(mark.id))
      assertEquals(HazardType.FIXED_CAMERA, mark.type)
      assertNull(mark.expiresAt)
      assertEquals(0, mark.heading)
      assertEquals(at(5.0)[0], mark.lat, 1e-9)
      assertEquals("$label: not on the spot", 0, drive(5.0, 9.0, route = route).size)
      later()
      // New map data and a restart in between.
      store { it.applyRegionBundle("trip", listOf(moroccan.copy(id = "ma-bo7052-far", line = listOf(at(0.0, 30.0), at(9.0, 30.0))))) }
      HazardAlertService.reset()
      RadarHere.reset()
      assertEquals(listOf(mark), marks())
      assertEquals("$label: the next time", listOf(mark.id), drive(1.0, 9.0, route = route).map { it.second.id })
      assertTrue(remove(mark.id))
      later()
      assertEquals("$label: removed", 0, drive(1.0, 9.0, route = route).size)
    }
  }

  @Test
  fun onAnyRoadWithoutAGoodFixOrADirectionNothingIsSaved() {
    assertEquals("no fix yet", Result.NO_POSITION, tap(anywhere = true))
    fix(at(3.0), null, speed = 0.0)
    assertEquals("never moved", Result.NO_DIRECTION, tap(anywhere = true))
    drive(1.0, 3.0)
    clock += 6_000
    assertEquals("an old fix", Result.NO_POSITION, tap(anywhere = true))
    fix(at(3.0), 0.0, accuracy = 400f)
    assertEquals("a poor fix", Result.NO_POSITION, tap(anywhere = true))
    assertNull(RadarHere.undoable(clock))
    assertEquals(0, marks().size)
    fix(at(3.0), null, speed = 0.0)
    assertEquals("stopped just now", Result.SAVED, tap(anywhere = true))
    assertEquals(0, marks().single().heading)
  }

  @Test
  fun onAnyRoadTheSameRadarIsSavedOnce() {
    drive(1.0, 3.0)
    assertEquals(Result.SAVED, tap(anywhere = true))
    clock += 300
    assertEquals("a double tap", Result.ALREADY_MARKED, tap(anywhere = true))
    later()
    drive(1.0, 3.1)
    assertEquals("another day, 100 m on", Result.ALREADY_MARKED, tap(anywhere = true))
    assertEquals(1, marks().size)
    assertNull("nothing new to undo", RadarHere.undoable(clock))
    drive(3.1, 3.5)
    assertEquals("another radar", Result.SAVED, tap(anywhere = true))
    later()
    drive(5.0, 3.0)
    assertEquals("the other way", Result.SAVED, tap(anywhere = true))
    assertEquals(3, marks().size)
  }

  private fun camera(northKm: Double, heading: Int?, type: HazardType = HazardType.FIXED_CAMERA, id: String = "osm-n1") =
    Hazard(id, type, at(northKm)[0], at(northKm)[1], heading = heading, createdAt = "2026-12-22T00:00:00Z")

  @Test
  fun aTapAtACameraTheAppKnowsSavesNothing() {
    for (heading in listOf(0, 40, null)) {
      fresh()
      put(camera(3.05, heading))
      fix(at(2.0), 0.0) // out of its reach: not warned yet
      fix(at(3.0), 0.0)
      assertEquals("heading $heading", Result.ALREADY_MARKED, tap(anywhere = true))
      assertNull("heading $heading", RadarHere.undoable(clock))
      assertEquals("heading $heading", 0, marks().size)
      later()
      assertEquals("heading $heading: one warning on the next pass", listOf("osm-n1"), drive(1.0, 6.0).map { it.second.id })
      later()
    }
    // He said that it is on his side, whatever the data has.
    HazardDirectionStore(context).set("osm-n1", UserDirection.OURS)
    put(camera(3.05, 180))
    fix(at(3.0), 0.0)
    assertEquals(Result.ALREADY_MARKED, tap(anywhere = true))
  }

  @Test
  fun aTapAtACameraTheAppKnowsCountsAsItsWarning() {
    put(camera(3.05, 0))
    fix(at(3.0), 0.0)
    HazardAlertService.reset()
    assertEquals(Result.ALREADY_MARKED, tap(anywhere = true))
    assertEquals(0, drive(3.0, 3.04).size)
  }

  @Test
  fun aCameraThatIsNotThisRadarDoesNotStopTheTap() {
    val others = mapOf(
      "the opposite way" to camera(3.05, 180),
      "120 m away" to camera(3.12, 0),
      "for the red light" to camera(3.0, 0, HazardType.RED_LIGHT_CAMERA),
      "a section" to camera(3.0, 0).copy(line = listOf(at(2.9), at(3.5))),
      "answered other side" to camera(3.0, null, id = "osm-n2"),
    )
    HazardDirectionStore(context).set("osm-n2", UserDirection.OPPOSITE)
    for ((label, other) in others) {
      fresh()
      put(other)
      fix(at(3.0), 0.0)
      assertEquals(label, Result.SAVED, tap(anywhere = true))
      store { s -> (marks().map { it.id } + other.id).forEach { s.replaceLiveSource(it, emptyList()) } }
      later()
    }
  }

  @Test
  fun inAZoneAKnownCameraChangesNothing() {
    put(spanish, camera(3.05, 0))
    drive(-1.0, 3.0)
    assertTrue(offered)
    assertEquals(Result.SAVED, tap(anywhere = true))
    assertEquals(HazardType.MOBILE_CAMERA, marks().single().type)
  }

  @Test
  fun aFixFromTheFutureIsNoFix() {
    drive(1.0, 3.0)
    clock -= 60_000 // the clock was set back
    assertEquals(Result.NO_POSITION, tap(anywhere = true))
    fix(at(3.0), 0.0)
    assertEquals(Result.SAVED, tap(anywhere = true))
  }

  @Test
  fun aSightingMarkedAgainOutsideTheZoneBecomesFixedAndStaysSo() {
    put(spanish)
    drive(-1.0, 9.95)
    assertEquals(Result.SAVED, tap(anywhere = true))
    val sighting = marks().single()
    assertEquals("a zone's own type", HazardType.MOBILE_CAMERA, sighting.type)
    clock += 60_000
    drive(9.95, 10.1)
    assertFalse(offered)
    assertEquals(Result.ALREADY_MARKED, tap(anywhere = true))
    val fixed = sighting.copy(type = HazardType.FIXED_CAMERA, expiresAt = null)
    assertEquals(listOf(fixed), marks())
    clock += 60_000
    drive(8.0, 9.9)
    assertTrue(offered)
    assertEquals(Result.ALREADY_MARKED, tap())
    assertEquals(listOf(fixed), marks())
  }

  @Test
  fun onAnyRoadUndoAndAFailedSaveLeaveNothing() {
    drive(1.0, 3.0)
    assertEquals(Result.SAVED, tap(anywhere = true))
    assertTrue(remove(RadarHere.undoable(clock)!!.mark.id))
    assertEquals(0, marks().size)
    database().use { it.execSQL("CREATE TRIGGER full BEFORE INSERT ON hazards BEGIN SELECT RAISE(ABORT, 'disk full'); END") }
    assertEquals(Result.FAILED, tap(anywhere = true))
    assertNull(RadarHere.undoable(clock))
    assertEquals(0, marks().size)
    database().use { it.execSQL("DROP TRIGGER full") }
  }

  @Test
  fun hisOwnMarksAreDrawnWhateverIsSwitchedOffOrOnTheRoute() {
    val mine = mark(5.0, 3.0)
    val camera = Hazard("osm-1", HazardType.FIXED_CAMERA, at(5.0, 3.0)[0], at(5.0, 3.0)[1], createdAt = "2026-12-22T00:00:00Z")
    val police = Hazard("dgt-live-1", HazardType.POLICE, at(1.0)[0], at(1.0)[1], createdAt = "2026-12-22T00:00:00Z")
    val all = listOf(mine, camera, police)
    val settings = HazardSettings(context)
    settings.setTypeEnabled(HazardType.FIXED_CAMERA, false)
    val shown = HazardLayerController.enabledOnly(HazardRouteFilter.filter(all, routeNorth(-2.0, 13.0)), settings)
    assertEquals(listOf(police, mine), HazardLayerController.withOwnMarks(shown, all))
    assertEquals("once", listOf(mine, police), HazardLayerController.withOwnMarks(listOf(mine, police), all))
  }

  @Test
  fun undoTakesItBackForEightSeconds() {
    put(moroccan)
    drive(-1.0, 3.0)
    assertEquals(Result.SAVED, tap())
    val saved = RadarHere.undoable(clock + 7_900)
    assertNotNull(saved)
    assertNull(RadarHere.undoable(clock + 8_000))
    assertTrue(remove(saved!!.mark.id))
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
    assertTrue(remove(id))
    assertEquals("the zone speaks on this very pass", listOf(moroccan.id), drive(2.025, 5.0).map { it.second.id })
    assertTrue(offered)
    later()
    assertEquals("and on the next", listOf(moroccan.id), drive(-1.5, 9.0).map { it.second.id })
  }

  @Test
  fun onlyMarksCanBeRemoved() {
    val report = HazardReporter(context, HazardStore(context)).report(HazardType.POLICE, 34.0, -5.0)
    put(moroccan)
    assertFalse(remove(moroccan.id))
    assertFalse(remove(HazardReporter.LOCAL_ID_PREFIX + report.clientId))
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
      // The next zone is on the same road: a radar he marked there already would be this one.
      store { s -> (marks().map { it.id } + z.id).forEach { s.replaceLiveSource(it, emptyList()) } }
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

  private companion object {
    const val MARK = RadarHere.MARK_PREFIX + "earlier"
  }
}

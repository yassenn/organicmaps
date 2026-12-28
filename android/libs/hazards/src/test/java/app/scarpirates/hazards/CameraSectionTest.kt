package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Average-speed sections warn at their entry, once. Invented places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraSectionTest {
  private val created = "2026-12-27T00:00:00Z"

  /** 6.7 km north along lon -3.0; its own point, the middle, is 300 m off the road that bends. */
  private val section = Hazard(id = "dgt-s-mid", type = HazardType.FIXED_CAMERA, lat = 40.05, lon = -3.0035,
    createdAt = created, line = listOf(listOf(40.02, -3.0), listOf(40.08, -3.0)))

  @Before
  fun freshEngine() {
    HazardAlertService.reset()
    HazardAlertService.applyDistanceFactor(1f)
  }

  /** Every warning of a drive along lon -3.0, a fix each 111 m and 4 s: the id and the latitude it came at. */
  private fun drive(hazards: List<Hazard>, from: Double, to: Double, route: DoubleArray? = null, startMs: Long = 1_800_000_000_000L,
    answers: Map<String, UserDirection> = emptyMap()): List<Pair<String, Double>> {
    val step = if (to > from) 0.001 else -0.001
    val said = ArrayList<Pair<String, Double>>()
    for (i in 0..Math.round((to - from) / step).toInt()) {
      val fix = HazardFix(from + i * step, -3.0, if (step > 0) 0.0 else 180.0, 28.0)
      HazardAlertService.warningFor(hazards, fix, route, startMs + i * 4_000L, answers)?.let { said += it.hazard.id to fix.lat }
    }
    return said
  }

  private fun warnedOnceAtTheEntry(said: List<Pair<String, Double>>) {
    assertEquals(listOf("dgt-s-mid"), said.map { it.first })
    assertEquals(40.0155, said[0].second, 0.0011) // about 500 m before 40.02
  }

  @Test
  fun aSectionWarnsOnceAtItsEntry() = warnedOnceAtTheEntry(drive(listOf(section), 40.0, 40.1))

  @Test
  fun aSectionWarnsAtItsEntryOnARoute() =
    warnedOnceAtTheEntry(drive(listOf(section), 40.0, 40.1, doubleArrayOf(39.99, -3.0, 40.05, -3.0, 40.11, -3.0)))

  @Test
  fun theOtherWayItsEntryIsNoWarning() {
    val said = drive(listOf(section.copy(heading = 0)), 40.1, 40.0)
    assertEquals(emptyList<Pair<String, Double>>(), said)
  }

  @Test
  fun joinedAfterTheEntryItWarnsAtItsOwnPoint() {
    val said = drive(listOf(section), 40.03, 40.1)
    assertEquals(listOf("dgt-s-mid"), said.map { it.first })
  }

  @Test
  fun aCameraAtTheEntrySpeaksForBoth() {
    val cabin = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 40.022, lon = -3.0, createdAt = created)
    assertEquals(listOf("osm-n1"), drive(listOf(section, cabin), 40.0, 40.1).map { it.first })
  }

  @Test
  fun aCameraAtTheEntryForTheOtherWaySpeaksForItselfOnly() {
    val cabin = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 40.022, lon = -3.0, heading = 180, createdAt = created)
    warnedOnceAtTheEntry(drive(listOf(section, cabin), 40.0, 40.1))
  }

  @Test
  fun theNextDriveWarnsAgain() {
    warnedOnceAtTheEntry(drive(listOf(section), 40.0, 40.1))
    // Clear of the section at the end: less than the ten minutes after which anything is told again.
    warnedOnceAtTheEntry(drive(listOf(section), 40.0, 40.1, startMs = 1_800_000_500_000L))
  }

  /** On its road, so that the way back comes by its own point. */
  private val straight = section.copy(lon = -3.0)

  /** South past the entry to [turnAt], where he turns round and drives the section. */
  private fun warnedAfterTheTurn(hazards: List<Hazard>, turnAt: Double, from: Double = 40.1): List<Pair<String, Double>> {
    drive(hazards, from, turnAt)
    return drive(hazards, turnAt, 40.1, startMs = 1_800_000_000_000L + 4_000L * Math.round((from - turnAt) * 1000 + 1))
  }

  @Test
  fun turningRoundJustBeyondTheEntryItWarns() {
    for (turnAt in listOf(40.017, 40.0145, 40.005)) {
      freshEngine()
      assertEquals("turn at $turnAt", listOf("dgt-s-mid"), warnedAfterTheTurn(listOf(straight), turnAt).map { it.first })
    }
  }

  @Test
  fun toldAtTheEntryThenBackAndInAgainItWarnsAgain() {
    assertEquals(1, drive(listOf(straight), 40.0, 40.03).size)
    drive(listOf(straight), 40.03, 40.017, startMs = 1_800_000_130_000L)
    assertEquals(listOf("dgt-s-mid"), drive(listOf(straight), 40.017, 40.1, startMs = 1_800_000_190_000L).map { it.first })
  }

  /** A loop ramp of 60 m radius just before the entry: for some seconds he drives the other way. */
  @Test
  fun aLoopBeforeTheEntryWarnsOnce() {
    var at = 1_800_000_000_000L
    var said = 0
    fun fix(lat: Double, lon: Double, heading: Double) {
      if (HazardAlertService.warningFor(listOf(section), HazardFix(lat, lon, heading, 14.0), null, at) != null) said++
      at += 2_000L
    }
    val m = 1 / 111_195.0
    val k = Math.cos(Math.toRadians(40.0))
    val lat = 40.02 - 300 * m
    // West across the motorway, then left round to the north by way of the south.
    for (x in 600 downTo 0 step 28) fix(lat, -3.0 + x * m / k, 270.0)
    for (turned in 0..270 step 27) {
      val a = Math.toRadians(turned.toDouble())
      fix(lat - 60 * m * (1 - Math.cos(a)), -3.0 - 60 * m / k * Math.sin(a), (270.0 - turned + 360) % 360)
    }
    assertEquals(1, said)
    for (y in 240 downTo -3000 step 28) fix(40.02 - y * m, -3.0, 0.0)
    assertEquals(1, said)
  }

  @Test
  fun aCameraAtTheEntryToldOnTheWayOutDoesNotSilenceTheEntry() {
    val cabin = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 40.022, lon = -3.0, createdAt = created)
    // Its own point is out of reach, so only the entry can speak.
    val bendy = section.copy(lon = -3.05)
    assertEquals(listOf("dgt-s-mid"), warnedAfterTheTurn(listOf(bendy, cabin), 40.0193, from = 40.04).map { it.first })
  }

  @Test
  fun anOtherSideAnswerIsAboutItsOwnPointNotItsEntry() {
    val answers = mapOf("dgt-s-mid" to UserDirection.OPPOSITE)
    warnedOnceAtTheEntry(drive(listOf(straight), 40.0, 40.1, answers = answers))
    freshEngine()
    warnedOnceAtTheEntry(drive(listOf(straight), 40.0, 40.1, doubleArrayOf(39.99, -3.0, 40.05, -3.0, 40.11, -3.0), answers = answers))
    assertFalse(HazardRouteFilter.isOtherSide(CameraSection.atEntry(straight)!!, answers))
    assertTrue(HazardRouteFilter.isOtherSide(straight, answers))
  }

  @Test
  fun aMySideAnswerDoesNotWarnAtTheEntryOnTheWayOut() {
    val answers = mapOf("dgt-s-mid" to UserDirection.OURS)
    assertEquals(emptyList<Pair<String, Double>>(), drive(listOf(section.copy(lon = -3.05)), 40.04, 40.0, answers = answers))
  }

  @Test
  fun parkedNearTheEntryItWarnsAgainWhenHeDrivesOffLater() {
    val start = 1_800_000_000_000L
    val parked = HazardFix(40.0185, -3.0, null, 0.0)
    assertNotNull(HazardAlertService.warningFor(listOf(straight), parked, null, start))
    // Still under two hours, so it is no new trip. He joins past the entry.
    for (i in 1..30) HazardAlertService.warningFor(listOf(straight), parked, null, start + i * 1_000L)
    val said = drive(listOf(straight), 40.0205, 40.1, startMs = start + 1_800_000L)
    assertEquals(listOf("dgt-s-mid"), said.map { it.first })
  }

  @Test
  fun theSameSectionStoredTwiceWarnsOnceAtTheEntry() {
    val copy = straight.copy(id = "osm-r1", lat = 40.0801)
    assertEquals(1, drive(listOf(straight, copy), 40.0, 40.1).size)
    freshEngine()
    val atEntry = straight.copy(id = "osm-r1", lat = 40.0201)
    assertEquals(1, drive(listOf(straight, atEntry), 40.0, 40.1).size)
  }

  /** The way out through the entry is still told at the own point, as before sections had an entry. */
  @Test
  fun theOtherWayWithoutAHeadingItWarnsAtItsOwnPoint() {
    val said = drive(listOf(straight), 40.1, 40.0)
    assertEquals(listOf("dgt-s-mid"), said.map { it.first })
    assertEquals(40.0545, said[0].second, 0.0011)
  }

  /** As the store gives it: its source says one way, camera-directions.txt says both or unclear. */
  private val listedAsBoth =
    CameraDirections.parse("dgt-s-mid 40.05 -3.0 -1\n".reader()).applyTo(straight.copy(heading = 180))

  @Test
  fun aSectionListedAsBothWarnsOnceEachWay() {
    assertNull(listedAsBoth.heading)
    val north = doubleArrayOf(39.99, -3.0, 40.05, -3.0, 40.11, -3.0)
    val south = doubleArrayOf(40.11, -3.0, 40.05, -3.0, 39.99, -3.0)
    for (onRoute in listOf(false, true)) {
      freshEngine()
      warnedOnceAtTheEntry(drive(listOf(listedAsBoth), 40.0, 40.1, north.takeIf { onRoute }))
      freshEngine()
      val said = drive(listOf(listedAsBoth), 40.1, 40.0, south.takeIf { onRoute })
      assertEquals("route: $onRoute", listOf("dgt-s-mid"), said.map { it.first })
      assertEquals(40.0545, said[0].second, 0.0011) // about 500 m before its own point
    }
  }

  @Test
  fun aSectionListedAsBothWarnsOnTheWayOutAndOnTheWayBack() {
    warnedOnceAtTheEntry(drive(listOf(listedAsBoth), 40.0, 40.12))
    val back = drive(listOf(listedAsBoth), 40.12, 40.0, startMs = 1_800_000_484_000L)
    assertEquals(listOf("dgt-s-mid"), back.map { it.first })
  }

  @Test
  fun aSectionStandingAtItsEntryIsLeftAsItIs() {
    assertNull(CameraSection.atEntry(section.copy(lat = 40.0205, lon = -3.0)))
    assertNull(CameraSection.atEntry(section.copy(line = null)))
    assertNotNull(CameraSection.atEntry(section))
  }
}

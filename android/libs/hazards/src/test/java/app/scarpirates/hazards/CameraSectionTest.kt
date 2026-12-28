package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
  private fun drive(hazards: List<Hazard>, from: Double, to: Double, route: DoubleArray? = null, startMs: Long = 1_800_000_000_000L): List<Pair<String, Double>> {
    val step = if (to > from) 0.001 else -0.001
    val said = ArrayList<Pair<String, Double>>()
    for (i in 0..Math.round((to - from) / step).toInt()) {
      val fix = HazardFix(from + i * step, -3.0, if (step > 0) 0.0 else 180.0, 28.0)
      HazardAlertService.warningFor(hazards, fix, route, startMs + i * 4_000L)?.let { said += it.hazard.id to fix.lat }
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
    warnedOnceAtTheEntry(drive(listOf(section), 40.0, 40.1, startMs = 1_800_000_900_000L))
  }

  @Test
  fun aSectionStandingAtItsEntryIsLeftAsItIs() {
    assertNull(CameraSection.atEntry(section.copy(lat = 40.0205, lon = -3.0)))
    assertNull(CameraSection.atEntry(section.copy(line = null)))
    assertNotNull(CameraSection.atEntry(section))
  }
}

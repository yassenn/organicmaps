package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Cameras of the other carriageway: known from the shipped directions. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class OppositeCarriagewayTest {
  private val asset = File("../../app/src/radarsOwn/assets/hazards/camera-directions.txt")
  private val shipped by lazy { asset.bufferedReader().use(CameraDirections::parse) }
  private val pack by lazy {
    File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows.associateBy { it.id }
  }
  private lateinit var store: HazardStore

  @Before
  fun open() {
    store = HazardStore(RuntimeEnvironment.getApplication())
  }

  @After
  fun close() {
    store.close()
    CameraDirections.loaded = null
  }

  private fun camera(id: String, lat: Double, lon: Double, heading: Int? = null, line: List<List<Double>>? = null) =
    Hazard(id = id, type = HazardType.FIXED_CAMERA, lat = lat, lon = lon, heading = heading, createdAt = "2026-12-20T00:00:00Z", line = line)

  private fun known(text: String) = CameraDirections.parse(text.reader())

  /** The Catalan list fetched live has no direction and replaces the pack's row: the camera must keep the one it had. */
  @Test
  fun aLiveRowWithoutDirectionDoesNotCostTheCameraItsOwn() {
    CameraDirections.loaded = shipped
    val published = listOf("dgt-", "sct-", "madrid-")
    val directed = pack.values.filter { h ->
      published.any(h.id::startsWith) && CameraTwins.mergeable(h) && shipped.applyTo(h).heading != null
    }
    assertTrue(directed.count { it.id.startsWith("sct-") } >= 85)
    val before = directed.associate { it.id to shipped.applyTo(it).heading }
    assertEquals(before, directed.associate { it.id to shipped.applyTo(it.copy(heading = null)).heading })

    val own = pack.getValue("sct-A-2@522.046")
    // The camera of the other carriageway, a few metres away: no twin as long as the direction is known.
    val other = camera("osm-n1", own.lat + 0.0002, own.lon, (own.heading!! + 180) % 360)
    store.upsert(listOf(own, other))
    store.upsert(listOf(own.copy(heading = null)))
    assertEquals(own.heading, store.activeHazardById(own.id, "2026-12-25T00:00:00Z")!!.heading)
    assertTrue("osm-n1" in store.ids())
  }

  /** 4 km north, a point every 100 m; [back] the same road southwards, 12 m to the west. */
  private val north = (0..40).flatMap { listOf(40.0 + it * 0.0009, -3.0) }.toDoubleArray()
  private val back = (40 downTo 0).flatMap { listOf(40.0 + it * 0.0009, -3.00014) }.toDoubleArray()

  @Test
  fun aKnownDirectionIsGivenToTheRowThatHasNone() {
    val dirs = known("# comment\n\ncam 40.018 -3.00020 180\n")
    val cam = camera("cam", 40.018, -3.0002)
    assertEquals(listOf(cam), HazardRouteFilter.filter(listOf(cam), north))
    val turned = dirs.applyTo(cam)
    assertEquals(180, turned.heading)
    assertTrue(HazardRouteFilter.filter(listOf(turned), north).isEmpty())
    assertEquals(listOf(turned), HazardRouteFilter.filter(listOf(turned), back))
    assertFalse(HazardRouteFilter.needsDirectionAnswer(turned, emptyMap()))
  }

  @Test
  fun aCameraThatWatchesBothWaysOrHasMovedStaysOnTheRoute() {
    val dirs = known("both 40.018 -3.0 -1\nmoved 40.018 -3.0 180")
    val both = dirs.applyTo(camera("both", 40.018, -3.0, heading = 180))
    assertNull(both.heading)
    assertEquals(listOf(both), HazardRouteFilter.filter(listOf(both), north))
    val moved = camera("moved", 40.0184, -3.0)
    assertEquals(moved, dirs.applyTo(moved))
    val other = camera("other", 40.018, -3.0)
    assertEquals(other, dirs.applyTo(other))
  }

  @Test
  fun anAnswerOfTheDriverStillWinsOverAKnownDirection() {
    val cam = known("cam 40.018 -3.0 180").applyTo(camera("cam", 40.018, -3.0))
    val ours = mapOf("cam" to UserDirection.OURS)
    assertEquals(listOf(cam), HazardRouteFilter.filter(listOf(cam), north, overrides = ours))
  }

  /** 4 km north; its camera stands at the start, in the middle or at the end. */
  private fun section(lat: Double) = camera("tramo", lat, -3.0, line = listOf(listOf(40.0045, -3.0), listOf(40.0315, -3.0)))

  @Test
  fun aSectionKnownToWatchOneWayCountsOnlyThatWay() {
    val t0 = HazardTimes.parseOrNull("2026-12-26T10:00:00Z")!!
    for (lat in listOf(40.0045, 40.018, 40.0315)) {
      val tramo = known("tramo $lat -3.0 0").applyTo(section(lat))
      assertEquals(listOf(tramo), HazardRouteFilter.filter(listOf(tramo), north))
      assertTrue(HazardRouteFilter.filter(listOf(tramo), back).isEmpty())
      assertEquals("out and back", listOf(tramo), HazardRouteFilter.filter(listOf(tramo), back + north))
      assertEquals("tramo", HazardAlertEngine().onLocation(HazardFix(lat - 0.003, -3.0, 0.0, 25.0), t0, listOf(tramo))?.hazard?.id)
      assertNull(HazardAlertEngine().onLocation(HazardFix(lat + 0.003, -3.0, 180.0, 25.0), t0, listOf(tramo)))
    }
  }

  @Test
  fun aSectionOnlyItsLineSpeaksForStaysBothWays() {
    // OpenStreetMap often has a section each way on the same cameras, and a row keeps one line.
    val tramo = section(40.018)
    assertEquals(listOf(tramo), HazardRouteFilter.filter(listOf(tramo), north))
    assertEquals(listOf(tramo), HazardRouteFilter.filter(listOf(tramo), back))
  }

  @Test
  fun theShippedDirectionsBelongToRowsOfThePack() {
    val lines = asset.readLines().filter { !it.startsWith("#") }
    assertTrue("${lines.size}", lines.size > 700)
    for (l in lines) {
      val (id, _, _, heading) = l.split(' ')
      val row = pack[id] ?: error("$id is not in the pack")
      assertTrue(id, row.type == HazardType.FIXED_CAMERA || row.type == HazardType.RED_LIGHT_CAMERA)
      assertEquals(id, heading.toInt().takeIf { it >= 0 }, shipped.applyTo(row).heading)
    }
  }

  @Test
  fun aSourceWithoutDirectionsDoesNotBringTheCameraBack() {
    // The list is read before the store; whatever a bundle or a feed writes, the store answers with it.
    store.close()
    CameraDirections.loaded = known("cam 40.018 -3.0002 180")
    store = HazardStore(RuntimeEnvironment.getApplication())
    for (heading in listOf(180, null, 0)) {
      store.upsert(listOf(camera("cam", 40.018, -3.0002, heading)))
      assertEquals(180, store.activeHazardById("cam", "2026-12-26T00:00:00Z")!!.heading)
    }
  }

  @Test
  fun aStoreWithoutTheListStillWorks() {
    store.upsert(listOf(camera("cam", 40.018, -3.0, heading = 90)))
    assertEquals(90, store.activeHazardById("cam", "2026-12-26T00:00:00Z")!!.heading)
  }
}

package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The Catalan radar file gives no direction and no section line: a refresh must not take them off the pack's rows. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class RefreshKeepsDirectionsTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val now = "2026-12-30T00:00:00Z"
  private val assets = File("../../app/src/radarsOwn/assets/hazards")
  private lateinit var store: HazardStore

  @Before
  fun open() {
    use("")
  }

  @After
  fun close() {
    store.close()
    CameraDirections.loaded = null
  }

  /** Opens the store with [directions] as the shipped list. */
  private fun use(directions: String) {
    if (::store.isInitialized) store.close()
    CameraDirections.loaded = CameraDirections.parse(directions.reader())
    store = HazardStore(context)
  }

  private fun camera(id: String, lat: Double, lon: Double, heading: Int? = null, line: List<List<Double>>? = null) =
    Hazard(id, HazardType.FIXED_CAMERA, lat, lon, heading = heading, createdAt = now, line = line)

  private fun row(id: String) = store.activeHazardById(id, now)

  private fun all() = store.activeHazardsInBox(now, -90.0, -180.0, 90.0, 180.0).associateBy { it.id }

  @Test
  fun theOwnFetchOfEveryCatalanRadarTakesNothingOffThePack() {
    use(File(assets, "camera-directions.txt").readText())
    val pack = File(assets, "trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows
    TripPack.apply(store, pack)
    val before = all()
    val sct = pack.filter { it.id.startsWith("sct-") }
    assertTrue(sct.any { it.line != null } && sct.count { it.heading != null } >= 100)

    store.applyOpenArea("open:sct:all", sct.map { camera(it.id, it.lat, it.lon) })
    val after = all()
    assertEquals(before.keys, after.keys)
    for ((id, h) in before) {
      assertEquals(id, h.heading, after.getValue(id).heading)
      assertEquals(id, h.line, after.getValue(id).line)
    }
  }

  @Test
  fun theCameraOfTheOtherCarriagewayIsNotTakenForATwin() {
    TripPack.apply(store, listOf(camera("sct-1", 41.5, 2.0, 90), camera("osm-n1", 41.5001, 2.0, 270)))
    store.applyOpenArea("open:sct:tile", listOf(camera("sct-1", 41.5, 2.0)))
    assertEquals(90, row("sct-1")!!.heading)
    assertEquals(270, row("osm-n1")!!.heading)
  }

  @Test
  fun aDirectionTheSourceGivesOrAnotherPlaceReplacesTheOldOne() {
    TripPack.apply(store, listOf(camera("sct-1", 41.5, 2.0, 90), camera("sct-2", 41.6, 2.0, 90)))
    store.applyOpenArea("open:sct:tile", listOf(camera("sct-1", 41.5, 2.0, 200), camera("sct-2", 41.601, 2.0)))
    assertEquals(200, row("sct-1")!!.heading)
    assertNull(row("sct-2")!!.heading)
  }

  @Test
  fun theListAndANewPackCanStillTakeADirectionBack() {
    TripPack.apply(store, listOf(camera("sct-1", 41.5, 2.0, 90), camera("sct-2", 41.6, 2.0, 90)))
    use("sct-1 41.5 2.0 -1")
    store.applyOpenArea("open:sct:tile", listOf(camera("sct-1", 41.5, 2.0)))
    assertNull(row("sct-1")!!.heading)
    TripPack.apply(store, listOf(camera("sct-1", 41.5, 2.0), camera("sct-2", 41.6, 2.0)))
    assertNull(row("sct-2")!!.heading)
  }

  @Test
  fun anIncidentOfTheLiveFeedKeepsNothingOld() {
    val jam = camera("dgt-live-1", 41.5, 2.0, 90, listOf(listOf(41.5, 2.0), listOf(41.51, 2.0)))
      .copy(type = HazardType.TRAFFIC_JAM)
    store.replaceLiveSource("dgt-live-", listOf(jam))
    store.replaceLiveSource("dgt-live-", listOf(jam.copy(heading = null, line = null)))
    assertNull(row("dgt-live-1")!!.heading)
    assertNull(row("dgt-live-1")!!.line)
  }

  @Test
  fun aPhoneThatLostThemGetsThePackOnceMore() {
    val rows = listOf(camera("sct-1", 41.5, 2.0, 90), camera("osm-n1", 41.5001, 2.0, 270))
    val pack = TripPack.Parsed("2026-12-28T15:45:00Z", rows)
    // As the app before this fix left it: the pack marked as applied, the direction and the neighbour gone.
    context.getSharedPreferences("hazards_trip_pack", 0).edit()
      .putString("applied_server_time", pack.serverTime).commit()
    store.upsert(listOf(camera("sct-1", 41.5, 2.0)))

    TripPack.applyOnce(context, pack)
    assertEquals(90, row("sct-1")!!.heading)
    assertEquals(270, row("osm-n1")!!.heading)

    store.upsert(listOf(camera("sct-1", 41.5, 2.0, 200)))
    TripPack.applyOnce(context, pack)
    assertEquals("only once", 200, row("sct-1")!!.heading)
  }
}

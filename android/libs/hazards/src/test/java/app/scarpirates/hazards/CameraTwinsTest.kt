package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * One camera, one row and one warning, whichever of the three paths (trip pack, region bundle, the
 * app's own OpenStreetMap fetch) brings the DGT/SCT row and the OpenStreetMap row of a camera.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class CameraTwinsTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private lateinit var store: HazardStore

  // ~33 m apart (0.0003 deg of latitude), headings 20 deg apart.
  private val dgt = camera("dgt-1", 40.0, heading = 0)
  private val osm = camera("osm-n1", 40.0003, heading = 20)

  private fun camera(id: String, lat: Double, lon: Double = -3.0, heading: Int? = null,
                     type: HazardType = HazardType.FIXED_CAMERA, line: List<List<Double>>? = null) =
    Hazard(id = id, type = type, lat = lat, lon = lon, heading = heading, createdAt = "2026-12-22T00:00:00Z", line = line)

  @Before
  fun open() {
    store = HazardStore(context)
  }

  @After
  fun close() {
    store.close()
  }

  @Test
  fun packThenOwnFetchKeepsTheOfficialRow() {
    TripPack.apply(store, listOf(dgt))
    store.applyOpenArea("osm-tile-1", listOf(osm))
    assertEquals(setOf("dgt-1"), store.ids())
    // The next refresh of the same tile must not bring the duplicate back either.
    store.applyOpenArea("osm-tile-1", listOf(osm))
    assertEquals(setOf("dgt-1"), store.ids())
  }

  @Test
  fun ownFetchThenPackDropsTheStoredOsmRow() {
    store.applyOpenArea("osm-tile-1", listOf(osm))
    assertEquals(setOf("osm-n1"), store.ids())
    TripPack.apply(store, listOf(dgt))
    assertEquals(setOf("dgt-1"), store.ids())
  }

  @Test
  fun bundleWithBothAndPlainSyncKeepTheOfficialRow() {
    store.applyRegionBundle("ES", listOf(osm, dgt))
    assertEquals(setOf("dgt-1"), store.ids())
    store.upsert(listOf(osm))
    assertEquals(setOf("dgt-1"), store.ids())
  }

  @Test
  fun catalanAndRedLightTwinsMerge() {
    val sct = camera("sct-9", 41.4, 2.1, type = HazardType.RED_LIGHT_CAMERA)
    val twin = camera("osm-n9", 41.4002, 2.1, 90, HazardType.RED_LIGHT_CAMERA) // unknown heading on one side
    store.upsert(listOf(twin, sct))
    assertEquals(setOf("sct-9"), store.ids())
  }

  @Test
  fun oppositeCarriagewaysOfTheA42StayTwoCameras() {
    // Real pair of the trip pack: 36 m apart, headings 190 and 10. The backend keeps both; so must the phone.
    val official = camera("dgt-guid_cabinacinemometro_120661", 39.986393, -3.964661, heading = 190)
    val other = camera("osm-n992003876", 39.9864891, -3.9642553, heading = 10)
    assertEquals(false, CameraTwins.areTwins(official, other))
    TripPack.apply(store, listOf(official, other))
    assertEquals(setOf(official.id, other.id), store.ids())
    store.applyOpenArea("osm-tile-1", listOf(other))
    assertEquals(setOf(official.id, other.id), store.ids())
  }

  @Test
  fun aNewerPackThatGivesTheOfficialRowItsHeadingBringsTheOtherCarriagewayBack() {
    // The 2026-12-22 pack had the DGT camera without a heading, so the camera 36 m away counted as its
    // twin and was not stored. The next pack says 190 against 10: two cameras, and both must be there.
    val before = camera("dgt-guid_cabinacinemometro_120661", 39.986393, -3.964661)
    val other = camera("osm-n992003876", 39.9864891, -3.9642553, heading = 10)
    TripPack.apply(store, listOf(before, other))
    assertEquals(setOf(before.id), store.ids())
    TripPack.apply(store, listOf(before.copy(heading = 190), other))
    assertEquals(setOf(before.id, other.id), store.ids())
    // The other way round: the official row loses nothing when the twin is still a twin.
    TripPack.apply(store, listOf(before.copy(heading = 20), other))
    assertEquals(setOf(before.id), store.ids())
  }

  @Test
  fun madridRedLightCameraCoversItsOsmTwin() {
    // Real pair: Madrid's open-data row (no heading) and the OpenStreetMap camera 4 m from it.
    val madrid = camera("madrid-redlight-539", 40.4400855, -3.7101321, type = HazardType.RED_LIGHT_CAMERA)
    val twin = camera("osm-r12863024", 40.44012, -3.71015, heading = 200, type = HazardType.RED_LIGHT_CAMERA)
    TripPack.apply(store, listOf(madrid))
    store.applyOpenArea("osm-tile-1", listOf(twin))
    assertEquals(setOf(madrid.id), store.ids())
    // A speed camera at the same junction is another device.
    store.applyOpenArea("osm-tile-2", listOf(camera("osm-n7", 40.44012, -3.71015)))
    assertEquals(setOf(madrid.id, "osm-n7"), store.ids())
  }

  @Test
  fun distinctCamerasStay() {
    val line = listOf(listOf(40.0, -3.0), listOf(40.02, -3.0))
    val others = listOf(
      camera("osm-far", 40.0006), // 67 m away
      camera("osm-opposite", 40.0001, heading = 180), // other carriageway
      camera("osm-red", 40.0001, heading = 0, type = HazardType.RED_LIGHT_CAMERA), // other device
      camera("osm-section", 40.0001, heading = 0, line = line), // average-speed section
      camera("lufop-1", 40.0001, heading = 0), // not an OpenStreetMap row
    )
    store.upsert(listOf(dgt))
    store.upsert(others)
    assertEquals(others.map { it.id }.toSet() + "dgt-1", store.ids())
  }

  @Test
  fun officialSectionDoesNotAbsorbAPointCamera() {
    store.upsert(listOf(camera("dgt-sec-mid", 40.0, line = listOf(listOf(39.99, -3.0), listOf(40.01, -3.0)))))
    store.upsert(listOf(camera("osm-n1", 40.0)))
    assertEquals(setOf("dgt-sec-mid", "osm-n1"), store.ids())
  }

  @Test
  fun headingsCompareAcrossNorth() {
    val a = camera("dgt-n", 40.0, heading = 350)
    assertTrue(CameraTwins.areTwins(a, camera("osm-a", 40.0, heading = 15)))
    assertTrue(!CameraTwins.areTwins(a, camera("osm-b", 40.0, heading = 25)))
  }

  @Test
  fun aPairWarnsOnce() {
    store.applyOpenArea("osm-tile-1", listOf(osm))
    TripPack.apply(store, listOf(dgt))
    val engine = HazardAlertEngine()
    val alerts = ArrayList<HazardAlert>()
    var lat = 39.985
    var t = 1_766_400_000_000L
    while (lat < 40.01) {
      val near = store.activeHazardsInBox("2026-12-25T00:00:00Z", lat - 0.02, -3.02, lat + 0.02, -2.98)
      engine.onLocation(HazardFix(lat, -3.0, 0.0, 25.0), t, near)?.let(alerts::add)
      lat += 0.0009
      t += 4_000
    }
    assertEquals(listOf("dgt-1"), alerts.map { it.hazard.id })
  }

  @Test
  fun rowKeepsItsPayload() {
    store.upsert(listOf(dgt.copy(road = "A-7")))
    assertEquals("A-7", assertNotNullRow("dgt-1").road)
  }

  private fun assertNotNullRow(id: String): Hazard {
    val row = store.activeHazardById(id, "2026-12-25T00:00:00Z")
    assertNotNull(row)
    return row!!
  }
}

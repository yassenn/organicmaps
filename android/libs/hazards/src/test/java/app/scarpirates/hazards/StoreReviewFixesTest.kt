package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Store faults found by the first review of the radar-zone work, each with the case that showed it. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class StoreReviewFixesTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun cam(id: String, lat: Double, type: HazardType = HazardType.FIXED_CAMERA, heading: Int? = null) =
    Hazard(id = id, type = type, lat = lat, lon = -3.0, heading = heading, createdAt = "2026-12-22T00:00:00Z")

  @Before
  fun clean() {
    context.deleteDatabase("hazards.db")
  }

  @After
  fun cleanAgain() {
    context.deleteDatabase("hazards.db")
  }

  @Test
  fun aPackThatSwapsAnOfficialCameraForItsOsmRowKeepsTheOsmRow() {
    val store = HazardStore(context)
    try {
      val official = cam("dgt-x", 40.0)
      val osm = cam("osm-n1", 40.0002) // 22 m away: the same camera
      val far = cam("dgt-far", 41.0)
      TripPack.apply(store, listOf(official, far))
      assertEquals(setOf("dgt-x", "dgt-far"), store.ids())
      // The next pack no longer has the official row and brings OpenStreetMap's instead.
      TripPack.apply(store, listOf(osm, far))
      assertEquals(setOf("osm-n1", "dgt-far"), store.ids())
      // And back: the official row returns, the OpenStreetMap one is its twin again.
      TripPack.apply(store, listOf(official, osm, far))
      assertEquals(setOf("dgt-x", "dgt-far"), store.ids())
    } finally {
      store.close()
    }
  }

  @Test
  fun anOfficialRowTheBundleKeepsStillCoversItsOsmTwin() {
    val store = HazardStore(context)
    try {
      TripPack.apply(store, listOf(cam("dgt-x", 40.0)))
      TripPack.apply(store, listOf(cam("dgt-x", 40.0), cam("osm-n1", 40.0002)))
      assertEquals(setOf("dgt-x"), store.ids())
      // An official row another region still holds covers the twin too.
      store.applyRegionBundle("Spain_Madrid", listOf(cam("madrid-m30", 40.5)))
      TripPack.apply(store, listOf(cam("dgt-x", 40.0), cam("osm-n2", 40.5002)))
      assertEquals(setOf("dgt-x", "madrid-m30"), store.ids())
    } finally {
      store.close()
    }
  }

  @Test
  fun theVersion4RepairCountsMadridRowsAsOfficial() {
    val rows = listOf(
      cam("madrid-redlight-1", 40.4, HazardType.RED_LIGHT_CAMERA),
      cam("osm-n1", 40.4002, HazardType.RED_LIGHT_CAMERA), // its twin
      cam("madrid-m30-1", 40.45),
      cam("osm-n2", 40.4502), // its twin
      cam("osm-n3", 40.4502, HazardType.RED_LIGHT_CAMERA), // another type: stays
      cam("osm-n4", 40.6),
    )
    OldDatabase.create(context, 3, rows)
    val store = HazardStore(context)
    try {
      assertEquals(setOf("madrid-redlight-1", "madrid-m30-1", "osm-n3", "osm-n4"), store.ids())
      assertEquals(rows.map { it.id }.toSet() - store.ids(), CameraTwins.coveredOsmIds(rows))
    } finally {
      store.close()
    }
  }
}

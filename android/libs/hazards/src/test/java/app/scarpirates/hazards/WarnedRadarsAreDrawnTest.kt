package app.scarpirates.hazards

import android.os.Looper
import app.organicmaps.sdk.Framework
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** What the driver is warned of has its pin on the map: the real layer, settings, database and alert path. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], shadows = [WarnedRadarsAreDrawnTest.Map::class])
class WarnedRadarsAreDrawnTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val settings get() = HazardSettings(context)
  private lateinit var layer: HazardMapLayer

  /** The map engine: a view far away from the driver, and the marks it was given last. */
  @Implements(value = Framework::class, isInAndroidSdk = false)
  class Map {
    companion object {
      val drawn = ArrayList<String>()
      var pushes = 0

      @JvmStatic @Implementation
      fun nativeSetViewportChangedListener(listener: Framework.ViewportChangedListener?) = Unit

      @JvmStatic @Implementation
      fun nativeGetVisibleViewport() = doubleArrayOf(41.0, 1.0, 41.1, 1.1)

      @JvmStatic @Implementation
      fun nativeGetRoutePolyline() = DoubleArray(0)

      @JvmStatic @Implementation
      fun nativeGetRoutePointCount() = 0

      @JvmStatic @Implementation
      fun nativeSetHazardMarks(ids: Array<String>, latlons: DoubleArray, types: IntArray, headings: IntArray, otherSide: IntArray) {
        drawn.clear()
        drawn.addAll(ids)
        pushes++
      }

      @JvmStatic @Implementation
      fun nativeSetRouteHighlights(latlons: DoubleArray, kinds: IntArray) = Unit

      @JvmStatic @Implementation
      fun nativeSetHazardArrows(latlons: DoubleArray, counts: IntArray) = Unit
    }
  }

  @Before
  fun setUp() {
    for (name in listOf("sUserLat", "sUserLon"))
      HazardMapLayer::class.java.getDeclaredField(name).apply { isAccessible = true }.setDouble(null, Double.NaN)
    Map.drawn.clear()
    Map.pushes = 0
    HazardAlertService.reset()
    settings.setLiveDgtEnabled(false) // no network
    layer = HazardMapLayer(context)
  }

  @After
  fun tearDown() = layer.stop()

  private fun hazard(type: HazardType, lat: Double, id: String = type.wireName) =
    Hazard(id = id, type = type, lat = lat, lon = -5.0, createdAt = "2026-12-22T00:00:00Z")

  private fun put(vararg rows: Hazard) = HazardStore(context).run {
    upsert(rows.toList())
    close()
  }

  /** The driver is at [lat]; returns what is on the map once the layer has settled. */
  private fun mapAt(lat: Double): Set<String> {
    val before = Map.pushes
    HazardMapLayer.onUserLocation(lat, -5.0)
    val end = System.nanoTime() + 20_000_000_000L
    do {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(10)
    } while (Map.pushes == before && System.nanoTime() < end)
    assertTrue("nothing was drawn", Map.pushes > before)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6)) // the next fix finds the layer stale
    return Map.drawn.toSet()
  }

  /** The hazards the driver is told of between 1.5 km before [lat] and [lat], going north without a route. */
  private fun warnedOf(lat: Double): Set<String> {
    val out = HashSet<String>()
    var clock = System.currentTimeMillis()
    for (m in 1_500 downTo 0 step 50) {
      clock += 3_000
      val fix = HazardFix(lat - m / 111_132.0, -5.0, 0.0, 16.0, "N1")
      HazardAlertService.nextAlert(context, fix, null, clock)?.let { out.add(it.hazard.id) }
    }
    return out
  }

  @Test
  fun withoutARouteWhatWarnsIsDrawnAndNothingElse() {
    assertTrue("the default", settings.isRouteOnlyDisplay())
    val kinds = HazardType.entries.filter { it != HazardType.POSSIBLE_RADAR && it != HazardType.DANGER_ZONE }
    kinds.forEachIndexed { k, type -> put(hazard(type, 30.0 + k * 0.1)) }
    layer.start()
    kinds.forEachIndexed { k, type ->
      val lat = 30.0 + k * 0.1
      val warned = warnedOf(lat)
      assertEquals(type.name, type != HazardType.SURVEILLANCE_CAMERA, type.wireName in warned)
      assertEquals(type.name, warned, mapAt(lat - 0.008))
    }
    assertEquals("the pins stay behind", emptySet<String>(), mapAt(29.0))
  }

  @Test
  fun aTypeSwitchedOffIsNeitherToldNorDrawn() {
    put(hazard(HazardType.FIXED_CAMERA, 34.0), hazard(HazardType.SURVEILLANCE_CAMERA, 34.001))
    settings.setTypeEnabled(HazardType.FIXED_CAMERA, false)
    settings.setSurveillanceAlertEnabled(true)
    layer.start()
    assertEquals(setOf("surveillance_camera"), warnedOf(34.0))
    assertEquals(setOf("surveillance_camera"), mapAt(33.992))
  }

  @Test
  fun theLayerThatTakesOverDrawsAndTheOldOneCannotStopIt() {
    put(hazard(HazardType.FIXED_CAMERA, 34.0))
    layer.start()
    assertEquals(setOf("fixed_camera"), mapAt(33.992))
    // The map moves to the car: its layer may start before the phone's screen is destroyed.
    val car = HazardMapLayer(context)
    car.start()
    layer.stop()
    assertEquals(emptySet<String>(), mapAt(33.9))
    assertEquals(setOf("fixed_camera"), mapAt(33.992))
    car.stop()
  }
}

package app.scarpirates.hazards

import android.os.Looper
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The warning [HazardAlertService] offers to the car screens, with the real settings and database. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class CurrentWarningTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val camera = Hazard(
    id = "camera", type = HazardType.FIXED_CAMERA, lat = 40.0045, lon = -3.0, createdAt = "2026-12-22T00:00:00Z",
  )
  private val alert = HazardAlert(camera, 500.0)
  private var clock = 1_766_400_000_000L
  private var changes = 0
  private var lookups = 0
  private val listener = HazardAlertService.WarningListener { changes++ }
  private val nativeLookup = HazardAlertService.speedLimitLookup

  @Before
  fun setUp() {
    HazardAlertService.reset()
    HazardAlertService.onLocationLost()
    val store = HazardStore(context)
    store.upsert(listOf(camera))
    store.close()
    HazardAlertService.speedLimitLookup = { lookups++; 25.0 }
    HazardAlertService.addWarningListener(listener)
  }

  @After
  fun tearDown() {
    HazardAlertService.removeWarningListener(listener)
    HazardAlertService.speedLimitLookup = nativeLookup
    HazardAlertService.reset()
    HazardAlertService.onLocationLost()
  }

  private fun drive(lat: Double, alert: HazardAlert? = null) {
    clock += 3_000
    HazardAlertService.onLocationFound()
    HazardAlertService.trackWarning(context, HazardFix(lat, -3.0, 0.0, 25.0), alert, clock)
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun showsUpdatesAndClears() {
    drive(40.0)
    assertNull(HazardAlertService.currentWarning)
    assertEquals(0, changes)

    drive(40.0, alert)
    assertEquals(HazardWarning(HazardType.FIXED_CAMERA, 500, null, 25.0), HazardAlertService.currentWarning)
    assertEquals(1, changes)

    // A few metres on: the same text, so the screen is left alone.
    drive(40.0001)
    assertEquals(1, changes)

    drive(40.002)
    assertEquals(300, HazardAlertService.currentWarning!!.distanceM)
    assertEquals(2, changes)

    drive(40.0048)
    assertNull(HazardAlertService.currentWarning)
    assertEquals(3, changes)
    drive(40.005)
    assertEquals(3, changes)
  }

  @Test
  fun anotherWarningReplacesTheFirst() {
    val police = camera.copy(id = "police", type = HazardType.POLICE, lat = 40.0022)
    val store = HazardStore(context)
    store.upsert(listOf(police))
    store.close()
    drive(40.0, alert)
    drive(40.0001, HazardAlert(police, 233.0))
    assertEquals(HazardType.POLICE, HazardAlertService.currentWarning!!.type)
    assertEquals(2, changes)
    drive(40.0025)
    assertEquals(HazardType.FIXED_CAMERA, HazardAlertService.currentWarning!!.type)
    assertEquals(3, changes)
  }

  @Test
  fun aMoroccanMotorwaySectionIsShownAndSwitchedAsAPossibleRadar() {
    val section = Hazard(
      id = "ma-bo7052-test-0", type = HazardType.DANGER_ZONE, lat = 40.05, lon = -3.0, createdAt = "2026-12-22T00:00:00Z",
      line = listOf(listOf(40.0, -3.0), listOf(40.1, -3.0)),
    )
    val store = HazardStore(context)
    store.upsert(listOf(section))
    store.close()
    HazardSettings(context).setTypeEnabled(HazardType.DANGER_ZONE, false)
    drive(40.01, HazardAlert(section, 0.0, zoneLengthM = 10_000.0))
    assertEquals(HazardType.POSSIBLE_RADAR, HazardAlertService.currentWarning!!.type)

    HazardSettings(context).setTypeEnabled(HazardType.POSSIBLE_RADAR, false)
    drive(40.011)
    assertNull(HazardAlertService.currentWarning)
  }

  @Test
  fun switchingTheTypeOffClears() {
    drive(40.0, alert)
    HazardSettings(context).setTypeEnabled(HazardType.FIXED_CAMERA, false)
    drive(40.001)
    assertNull(HazardAlertService.currentWarning)
  }

  @Test
  fun markingTheOtherSideClears() {
    drive(40.0, alert)
    HazardDirectionStore(context).set(camera.id, UserDirection.OPPOSITE)
    drive(40.001)
    assertNull(HazardAlertService.currentWarning)
  }

  @Test
  fun aRowThatIsGoneClears() {
    drive(40.0, alert)
    val store = HazardStore(context)
    store.upsert(listOf(camera.copy(expiresAt = "2025-01-01T00:00:00Z")))
    store.close()
    drive(40.001)
    assertNull(HazardAlertService.currentWarning)
  }

  @Test
  fun dismissingClearsAtOnce() {
    drive(40.0, alert)
    HazardAlertService.dismissWarning(camera.id)
    assertNull(HazardAlertService.currentWarning)
    assertEquals(2, changes)
  }

  @Test
  fun aLostLocationHidesTheWarningUntilItReturns() {
    drive(40.0, alert)
    HazardAlertService.onLocationLost()
    assertNull(HazardAlertService.currentWarning)
    drive(40.002)
    assertEquals(300, HazardAlertService.currentWarning!!.distanceM)

    // No fix for a while and nobody says so.
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
    assertNull(HazardAlertService.currentWarning)
  }

  @Test
  fun theSpeedLimitIsLookedUpOnlyForAScreen() {
    HazardAlertService.removeWarningListener(listener)
    drive(40.0, alert)
    assertEquals(0, lookups)
    assertNull(HazardAlertService.currentWarning!!.speedLimitMps)

    HazardAlertService.addWarningListener(listener)
    drive(40.0001)
    drive(40.0002)
    // The test's clock stands still between the two fixes: one lookup.
    assertEquals(1, lookups)
    assertEquals(25.0, HazardAlertService.currentWarning!!.speedLimitMps!!, 0.0)
  }
}

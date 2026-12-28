package app.scarpirates.trucks

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The router gets the truck from the settings, and a planned route is built again when it changes. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class TruckRouterTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val setRouterTruck = TruckLimits.setRouterTruck
  private val rebuildPlannedRoute = TruckLimits.rebuildPlannedRoute
  private val isCarRoute = TruckLimits.isCarRoute
  private var routerTruck: TruckProfile? = null
  private var rebuilds = 0

  @Before
  fun setUp() {
    TruckLimits.setRouterTruck = { truck -> (truck != routerTruck).also { routerTruck = truck } }
    TruckLimits.rebuildPlannedRoute = { rebuilds++ }
    TruckLimits.isCarRoute = { true }
    TruckSettings(context).set(TruckMeasure.HEIGHT, 400)
  }

  @After
  fun tearDown() {
    TruckLimits.setRouterTruck = setRouterTruck
    TruckLimits.rebuildPlannedRoute = rebuildPlannedRoute
    TruckLimits.isCarRoute = isCarRoute
  }

  /** The rest of onSettingsChanged needs the native map. */
  private fun change(change: TruckSettings.() -> Unit) {
    TruckSettings(context).change()
    TruckLimits.updateRouter(context)
  }

  @Test
  fun aPlannedRouteIsBuiltAgainForAnotherTruck() {
    change { set(TruckMeasure.WEIGHT, 4000) }
    assertEquals("switched off", null, routerTruck)
    assertEquals(0, rebuilds)
    change { setEnabled(true) }
    assertEquals(TruckProfile(height = 400, weight = 4000), routerTruck)
    assertEquals(1, rebuilds)
    change { set(TruckMeasure.HEIGHT, 400) }
    assertEquals("nothing changed", 1, rebuilds)
    change { set(TruckMeasure.HEIGHT, 380) }
    assertEquals(380, routerTruck?.height)
    assertEquals(2, rebuilds)
    change { setEnabled(false) }
    assertEquals(null, routerTruck)
    assertEquals(3, rebuilds)
  }

  @Test
  fun aWalkIsNotBuiltAgain() {
    TruckLimits.isCarRoute = { false }
    change { setEnabled(true) }
    assertEquals(400, routerTruck?.height)
    assertEquals(0, rebuilds)
  }

  @Test
  fun theRouterGetsTheTruckWhenTheAppStarts() {
    TruckSettings(context).setEnabled(true)
    TruckLimits.onCoreReady(context)
    assertEquals(400, routerTruck?.height)
    assertEquals(0, rebuilds)
  }
}

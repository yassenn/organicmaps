package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * App start: the seed and the pack (and with them any database upgrade) run on the pack thread,
 * seed first, and a GPS fix that comes before they are in finds fewer rows, not an error.
 * All coordinates are made up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class HazardBootstrapOrderTest {
  private val context get() = RuntimeEnvironment.getApplication()

  @Before
  fun clean() {
    context.deleteDatabase("hazards.db")
    HazardAlertService.reset()
  }

  @After
  fun tearDown() {
    HazardBootstrap.onStep = null
    context.deleteDatabase("hazards.db")
  }

  @Test
  fun theSeedRunsBeforeThePackAndNeitherOnTheCallingThread() {
    val steps = Collections.synchronizedList(ArrayList<Pair<String, String>>())
    val done = CountDownLatch(1)
    HazardBootstrap.onStep = { step ->
      steps.add(step to Thread.currentThread().name)
      if (step == "refresh") done.countDown()
    }
    val caller = Thread.currentThread().name
    // The app's own entry point, called as the application does. (Scheduling the sync workers
    // fails here for want of a WorkManager; that must not stop the pack either.)
    HazardBootstrap.onAppCreate(context)
    // Nothing was done on the calling thread: when onAppCreate returns no step has run there.
    assertTrue(done.await(60, TimeUnit.SECONDS))
    assertEquals(listOf("start", "seed done", "workers", "pack", "pack done", "refresh"), steps.map { it.first })
    assertEquals(setOf("hazard-trip-pack"), steps.map { it.second }.toSet())
    assertTrue(caller != "hazard-trip-pack")
  }

  @Test
  fun theSyncWorkersAreScheduledAfterTheSeedAndBeforeThePack() {
    val steps = Collections.synchronizedList(ArrayList<String>())
    val done = CountDownLatch(1)
    HazardBootstrap.onStep = { step ->
      steps.add(step)
      if (step == "refresh") done.countDown()
    }
    HazardBootstrap.prepareAsync(context) { steps.add("workers") }
    assertTrue(done.await(60, TimeUnit.SECONDS))
    assertEquals(listOf("start", "seed done", "workers", "pack", "pack done", "refresh"), steps)
  }

  @Test
  fun aFailedSeedAndAFailedPackAreLoggedWithTheirStackTrace() {
    val broken = object : android.content.ContextWrapper(context) {
      override fun getApplicationContext() = this
      override fun getAssets(): android.content.res.AssetManager = throw IllegalStateException("no assets here")
    }
    HazardSyncState(context).lastServerTime = null
    val done = CountDownLatch(1)
    HazardBootstrap.onStep = { if (it == "refresh") done.countDown() }
    org.robolectric.shadows.ShadowLog.clear()
    HazardBootstrap.prepareAsync(broken) {}
    assertTrue(done.await(60, TimeUnit.SECONDS))
    val traces = org.robolectric.shadows.ShadowLog.getLogs().filter { it.tag == "ScarHazard" && it.throwable is IllegalStateException }.map { it.msg }
    assertEquals(traces.toString(), 2, traces.size)
  }

  @Test
  fun aFixThatComesBeforeTheSeedFindsNothingAndIsNoError() {
    val atSeed = CountDownLatch(1)
    val release = CountDownLatch(1)
    val done = CountDownLatch(1)
    HazardBootstrap.onStep = { step ->
      if (step == "start") {
        atSeed.countDown()
        release.await(60, TimeUnit.SECONDS)
      }
      if (step == "refresh") done.countDown()
    }
    HazardBootstrap.prepareAsync(context) {}
    assertTrue(atSeed.await(60, TimeUnit.SECONDS))
    // The seed has not opened the store yet: this fix creates the empty database itself.
    val fix = HazardFix(40.0, -3.7, 0.0, 14.0)
    assertNull(HazardAlertService.nextAlert(context, fix, null, 1_798_200_000_000L))
    assertNull(HazardAlertService.nextAlert(context, fix, doubleArrayOf(39.99, -3.7, 40.0, -3.7, 40.02, -3.7), 1_798_200_001_000L))
    release.countDown()
    // Fixes keep coming while the seed and the pack are being written.
    var t = 1_798_200_002_000L
    while (!done.await(5, TimeUnit.MILLISECONDS)) {
      HazardAlertService.nextAlert(context, fix, null, t)
      t += 1_000L
    }
    // Once rows are in, the next fix warns.
    val store = HazardStore(context)
    try {
      store.upsert(listOf(Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 40.003, lon = -3.7, createdAt = "2026-12-25T00:00:00Z")))
    } finally {
      store.close()
    }
    HazardAlertService.reset()
    assertNotNull(HazardAlertService.nextAlert(context, fix, null, t + 60_000L))
  }
}

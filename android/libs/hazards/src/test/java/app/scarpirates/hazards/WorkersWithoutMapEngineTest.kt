package app.scarpirates.hazards

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker.Result
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A queued job can run right at process start, before the map engine exists. Any engine call then
 * aborts the app, so the jobs must make none, and must not lose the download either.
 * All coordinates and region names are made up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class WorkersWithoutMapEngineTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val engineCalls = ArrayList<String>()
  /** Everything sent, uploads to our backend too. */
  private var requests = 0
  private var downloads = 0
  private val realFindCountry = MapEngine.findCountry
  private val realLeafRect = MapEngine.leafRect
  private val realHttp = OpenAreaWorker.http

  @Before
  fun setUp() {
    clean()
    HazardSettings(context).setOpenSourcesEnabled(true) // off by default
    MapEngine.isReady = false
    MapEngine.findCountry = { _, _ -> engineCalls.add("findCountry"); REGION }
    MapEngine.leafRect = { engineCalls.add("leafRect $it"); null }
    OpenAreaWorker.http = object : OpenHttp {
      override fun get(url: String) = answer(url)

      override fun post(url: String, contentType: String, body: ByteArray) = answer(url)

      private fun answer(url: String): OpenHttpResponse {
        requests++
        if (!url.startsWith(BACKEND)) downloads++
        return OpenHttpResponse(200, """{"elements":[]}""".toByteArray(), null)
      }
    }
  }

  @After
  fun tearDown() {
    MapEngine.isReady = false
    MapEngine.findCountry = realFindCountry
    MapEngine.leafRect = realLeafRect
    OpenAreaWorker.http = realHttp
    clean()
  }

  private fun clean() {
    context.deleteDatabase("hazards.db")
    File(context.filesDir, "open_data").deleteRecursively()
    File(context.filesDir, "hazard_bundles").deleteRecursively()
  }

  @Test
  fun aRouteJobWaitsForTheEngine() {
    setBackend()
    assertEquals(Result.retry(), routeJob(attempt = 0))
    assertEquals(emptyList<String>(), engineCalls)
    assertEquals(0, requests)
  }

  @Test
  fun aRouteJobRunsOnceTheEngineIsUp() {
    setBackend()
    assertEquals(Result.retry(), routeJob(attempt = 0))
    MapEngine.isReady = true
    assertEquals(Result.success(), routeJob(attempt = 1))
    assertEquals(listOf("findCountry"), engineCalls.distinct())
    assertTrue(requests > 0)
  }

  @Test
  fun aFreshBundleStillSparesTheDownload() {
    setBackend()
    RegionBundleCache(File(context.filesDir, "hazard_bundles"))
      .write(REGION, ByteArray(0), null, null, System.currentTimeMillis())
    HazardStore(context).run { applyRegionBundle(REGION, emptyList()); close() }
    MapEngine.isReady = true
    assertEquals(Result.success(), routeJob(attempt = 0))
    assertEquals(0, requests)
  }

  /** Also a job queued by an older version, whose crashes counted as attempts. */
  @Test
  fun aRouteJobStopsWaitingAndDownloadsWithoutTheEngine() {
    setBackend()
    for (attempt in 0 until OpenAreaWorker.MAX_ENGINE_WAITS) assertEquals(Result.retry(), routeJob(attempt))
    assertEquals(0, requests)
    assertEquals(Result.success(), routeJob(OpenAreaWorker.MAX_ENGINE_WAITS))
    assertTrue(requests > 0)
    assertEquals(Result.success(), routeJob(attempt = 40))
    assertEquals(emptyList<String>(), engineCalls)
  }

  /**
   * Near France the map region decides which cameras may be shown. Without the engine such a tile
   * is left alone, stored cameras included, and a later job with the engine downloads it.
   */
  @Test
  fun aTileNearFranceIsLeftAloneWithoutTheEngine() {
    setBackend()
    val near = GeoBox(48.0, 0.0, 48.5, 0.5)
    val stored = Hazard(id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = 48.2, lon = 0.2, createdAt = "2026-12-01T00:00:00Z")
    HazardStore(context).run { applyOpenArea("open:osm:${near.key}", listOf(stored)); close() }

    assertEquals(Result.success(), routeJob(attempt = 40, near))
    assertEquals(0, requests)
    assertEquals(setOf("osm-n1"), HazardStore(context).run { ids().also { close() } })

    // The rest of the same route is downloaded.
    assertEquals(Result.success(), routeJob(attempt = 40, near, AWAY))
    assertEquals(1, downloads)
    assertEquals(setOf("osm-n1"), HazardStore(context).run { ids().also { close() } })
    assertEquals(emptyList<String>(), engineCalls)

    MapEngine.isReady = true
    assertEquals(Result.success(), routeJob(attempt = 0, near))
    assertEquals(2, downloads)
  }

  @Test
  fun aRegionJobWaitsForTheEngineUpToALimit() {
    assertEquals(Result.retry(), regionJob(attempt = 0))
    assertEquals(Result.retry(), regionJob(RegionBundleWorker.MAX_ENGINE_WAITS - 1))
    assertEquals(Result.success(), regionJob(RegionBundleWorker.MAX_ENGINE_WAITS))
    assertEquals(emptyList<String>(), engineCalls)
  }

  @Test
  fun aRegionJobRunsWithTheEngine() {
    MapEngine.isReady = true
    assertEquals(Result.success(), regionJob(attempt = 0))
    assertEquals(listOf("leafRect $REGION"), engineCalls)
  }

  @Test
  fun aRegionJobDoesNotWaitWhenOpenSourcesAreOff() {
    HazardSettings(context).setOpenSourcesEnabled(false)
    assertEquals(Result.success(), regionJob(attempt = 0))
    assertEquals(emptyList<String>(), engineCalls)
  }

  /** The public OpenStreetMap servers are only asked by people who chose to. */
  @Test
  fun nothingIsAskedOfTheOpenSourcesByDefault() {
    context.getSharedPreferences("hazards_settings", Context.MODE_PRIVATE).edit().clear().commit()
    MapEngine.isReady = true
    assertEquals(Result.success(), routeJob(attempt = 0))
    assertEquals(Result.success(), regionJob(attempt = 0))
    assertEquals(0, requests)
  }

  /** Nothing listens there: only its being set matters. */
  private fun setBackend() = HazardSettings(context).setLanBaseUrl(BACKEND)

  private fun routeJob(attempt: Int, vararg tiles: GeoBox = arrayOf(AWAY)): Result {
    val flat = tiles.flatMap { listOf(it.minLat, it.minLon, it.maxLat, it.maxLon) }.toDoubleArray()
    return run(OpenAreaWorker(context, params(attempt, workDataOf("tiles" to flat, "reason" to "route"))))
  }

  private fun regionJob(attempt: Int) =
    run(RegionBundleWorker(context, params(attempt, workDataOf("region_id" to REGION))))

  private fun run(worker: CoroutineWorker): Result = runBlocking { worker.doWork() }

  private fun params(attempt: Int, input: Data): WorkerParameters {
    val direct = Executor { it.run() }
    return WorkerParameters(
      UUID.randomUUID(), input, emptyList(), WorkerParameters.RuntimeExtras(), attempt, 0, direct,
      Dispatchers.Unconfined, WorkManagerTaskExecutor(direct),
      object : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) = null
      },
      ProgressUpdater { _, _, _ -> throw UnsupportedOperationException() },
      ForegroundUpdater { _, _, _ -> throw UnsupportedOperationException() },
    )
  }

  private companion object {
    const val REGION = "Testland_North"
    const val BACKEND = "http://127.0.0.1:9"

    /** Outside the boxes of France and Spain. */
    val AWAY = GeoBox(52.0, 10.0, 52.5, 10.5)
  }
}

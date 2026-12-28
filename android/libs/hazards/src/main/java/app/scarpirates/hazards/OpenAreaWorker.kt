package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.organicmaps.sdk.Framework
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Gets radar data for an area straight from the open sources when our backend has nothing fresh
 * for it (or none is set or reachable), off the main thread:
 *  - a downloaded map region whose bundle is missing ([fetchRegion], from [RegionBundleWorker]);
 *  - the corridor of a planned route ([fetchRoute], from the route-built callback), tiles that a
 *    fresh region bundle already covers excepted.
 * Points land in the on-phone store first, then go to the backend when one is set.
 */
class OpenAreaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext
    val settings = HazardSettings(app)
    if (!settings.isOpenSourcesEnabled()) return Result.success()
    val flat = inputData.getDoubleArray(KEY_TILES) ?: return Result.success()
    // The job can start before the map engine: come back a little later (WorkManager doubles the
    // wait from 30 s), and past the limit do what can be done without it.
    if (!MapEngine.isReady && runAttemptCount < MAX_ENGINE_WAITS) return Result.retry()
    var tiles = (0 until flat.size / 4).map { GeoBox(flat[4 * it], flat[4 * it + 1], flat[4 * it + 2], flat[4 * it + 3]) }
    // Near France the map region decides which cameras may be kept. Leave those tiles, and what is
    // stored for them, to a later job.
    if (!MapEngine.isReady) tiles = tiles.filterNot(OpenAreaFetcher::needsRegion)
    val reason = inputData.getString(KEY_REASON) ?: "area"
    val dir = File(app.filesDir, "open_data")
    val urls = settings.bundleBaseUrls()
    val store = HazardStore(app)
    try {
      if (reason == REASON_ROUTE) tiles = tiles.filterNot { coveredByFreshBundle(app, store, it, urls) }
      if (tiles.isEmpty()) return Result.success()
      if (tiles.any { it.intersects(SPAIN) }) DgtCameraSync.syncIfDue(app) // DGT has its own weekly client
      val http = http
      val sources = listOf(OverpassSource(http), SctRadarSource(http)) + KeyedProviders.enabled(settings::providerKey, http)
      val uploader = ContributionUploader(http, urls, File(dir, "pending"))
      val fetcher = OpenAreaFetcher(
        sources, OpenAreaCache(File(dir, "tiles.json")), store, uploader,
        regionAt = MapEngine::countryAt,
      )
      val s = fetcher.fetch(tiles, MAX_REQUESTS)
      Log.i(TAG, "$reason: ${tiles.size} tiles, $s")
      if (s.points > 0) HazardMapLayer.requestRefresh()
      // Request cap reached: the rest of the area goes in a later run (fetched tiles are cached).
      if (s.fetched + s.failed >= MAX_REQUESTS) enqueue(app, tiles, reason, delayMin = 15)
    } catch (e: Exception) {
      Log.w(TAG, "open data fetch failed", e) // optional data: never crash over it
    } finally {
      store.close()
    }
    return Result.success()
  }

  /** True when a region bundle from our backend, fetched in the last week, covers this tile's centre. */
  private fun coveredByFreshBundle(context: Context, store: HazardStore, tile: GeoBox, urls: List<String>): Boolean {
    if (urls.isEmpty()) return false
    val region = MapEngine.countryAt((tile.minLat + tile.maxLat) / 2, (tile.minLon + tile.maxLon) / 2) ?: return false
    val meta = RegionBundleCache(File(context.filesDir, "hazard_bundles")).meta(region) ?: return false
    return store.hasRegionBundle(region) && System.currentTimeMillis() - meta.fetchedAtMillis < FRESH_MS
  }

  companion object {
    private const val TAG = "ScarOpenData"
    private const val KEY_TILES = "tiles"
    private const val KEY_REASON = "reason"
    private const val REASON_ROUTE = "route"
    internal const val MAX_ENGINE_WAITS = 5
    private const val MAX_REQUESTS = 40
    private const val MAX_TILES = 250 // WorkManager input stays under its 10 KB limit
    private val FRESH_MS = TimeUnit.DAYS.toMillis(7)
    private val SPAIN = GeoBox(27.5, -18.5, 44.5, 4.5)
    private val background = Executors.newSingleThreadExecutor()

    /** Replaced in tests. */
    internal var http: OpenHttp = OkOpenHttp

    /** A map region has no fresh bundle from us (none published, or no backend reachable). */
    @JvmStatic
    fun fetchRegion(context: Context, regionId: String) {
      val app = context.applicationContext
      if (!HazardSettings(app).isOpenSourcesEnabled()) return
      val rect = MapEngine.rectOf(regionId) ?: return
      enqueue(app, OpenAreaTiles.tilesFor(GeoBox(rect[0], rect[1], rect[2], rect[3])), "region $regionId")
    }

    /** A route was built: cover its corridor. Reads the route now, works in the background. */
    @JvmStatic
    fun fetchRoute(context: Context) {
      val app = context.applicationContext
      if (!HazardSettings(app).isOpenSourcesEnabled()) return
      val route = runCatching { Framework.nativeGetRoutePolyline() }.getOrNull() ?: return
      if (route.size < 4) return
      background.execute { enqueue(app, OpenAreaTiles.corridorTiles(route), REASON_ROUTE) }
    }

    private fun enqueue(context: Context, tiles: List<GeoBox>, reason: String, delayMin: Long = 0) {
      if (tiles.isEmpty()) return
      val flat = tiles.take(MAX_TILES).flatMap { listOf(it.minLat, it.minLon, it.maxLat, it.maxLon) }.toDoubleArray()
      val request = OneTimeWorkRequestBuilder<OpenAreaWorker>()
        .setInputData(workDataOf(KEY_TILES to flat, KEY_REASON to reason))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInitialDelay(delayMin, TimeUnit.MINUTES)
        .build()
      val name = "sca_open_data_" + if (reason == REASON_ROUTE) "route" else reason.hashCode()
      WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
    }
  }
}

/** OkHttp behind [OpenHttp], with the app's User-Agent and nothing else that identifies anyone. */
private object OkOpenHttp : OpenHttp {
  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(150, TimeUnit.SECONDS)
      .build()
  }

  private fun call(req: Request): OpenHttpResponse = client.newCall(req).execute().use { r ->
    OpenHttpResponse(r.code, r.body?.bytes(), r.header("Retry-After")?.trim()?.toLongOrNull())
  }

  override fun get(url: String) = call(Request.Builder().url(url).header("User-Agent", OpenDataHttp.USER_AGENT).build())

  override fun post(url: String, contentType: String, body: ByteArray) = call(
    Request.Builder().url(url).header("User-Agent", OpenDataHttp.USER_AGENT)
      .post(body.toRequestBody(contentType.toMediaType())).build(),
  )
}

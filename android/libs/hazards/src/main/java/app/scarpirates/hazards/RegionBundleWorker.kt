package app.scarpirates.hazards

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Fetches (or deletes) the hazard bundle of one map region, off the main thread.
 *
 * Fetch waits for any network and retries with backoff while the backend is unreachable;
 * meanwhile the region keeps its cached or bundled data, so nothing ever blocks on it.
 */
class RegionBundleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val regionId = inputData.getString(KEY_REGION) ?: return Result.success()
    val delete = inputData.getBoolean(KEY_DELETE, false)
    val store = HazardStore(applicationContext)
    try {
      val sync = create(applicationContext, store)
      if (delete) {
        sync.onMapDeleted(regionId)
        RegionBundleWatcher.forget(applicationContext, regionId)
        HazardMapLayer.requestRefresh()
        return Result.success()
      }
      val outcome = sync.onMapReady(regionId)
      android.util.Log.i("ScarHazard", "region bundle $regionId: $outcome")
      if (outcome == BundleSyncOutcome.UPDATED) HazardMapLayer.requestRefresh()
      val settings = HazardSettings(applicationContext)
      val hasBackend = settings.bundleBaseUrls().isNotEmpty()
      val retry = outcome == BundleSyncOutcome.OFFLINE && hasBackend && runAttemptCount < MAX_ATTEMPTS
      // Nothing from us for this region (none published, no backend, or it stayed unreachable):
      // get the open data directly. Tiles fetched in the last week are not asked for again.
      if (outcome == BundleSyncOutcome.NO_BUNDLE || (outcome == BundleSyncOutcome.OFFLINE && !retry)) {
        // The region's outline comes from the map engine, which may not be up yet. Past the limit,
        // the next app start asks again for a region without a bundle ([RegionBundleWatcher]).
        if (!MapEngine.isReady && settings.isOpenSourcesEnabled() && runAttemptCount < MAX_ENGINE_WAITS) return Result.retry()
        OpenAreaWorker.fetchRegion(applicationContext, regionId)
      }
      return if (retry) Result.retry() else Result.success()
    } catch (e: Exception) {
      // Never crash the process over the optional backend; local data stays as it was.
      android.util.Log.w("ScarHazard", "region bundle $regionId failed", e)
      return Result.success()
    } finally {
      store.close()
    }
  }

  companion object {
    private const val KEY_REGION = "region_id"
    private const val KEY_DELETE = "delete"
    private const val MAX_ATTEMPTS = 6
    internal const val MAX_ENGINE_WAITS = MAX_ATTEMPTS + 4

    fun create(context: Context, store: RegionBundleStore): RegionBundleSync {
      // Public server first, then LAN; none configured = cached/bundled data only.
      val urls = HazardSettings(context).bundleBaseUrls()
      val api = if (urls.isEmpty()) null else FallbackRegionBundleApi(urls.map { OkHttpRegionBundleApi(it) })
      return RegionBundleSync(api, RegionBundleCache(File(context.filesDir, "hazard_bundles")), store)
    }

    /** Map downloaded or updated: fetch its bundle (conditional on the cached ETag). */
    @JvmStatic
    fun fetch(context: Context, regionId: String) {
      val request = OneTimeWorkRequestBuilder<RegionBundleWorker>()
        .setInputData(workDataOf(KEY_REGION to regionId))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork(workName(regionId), ExistingWorkPolicy.REPLACE, request)
    }

    /** Map deleted: drop its bundle (no network needed). Replaces a pending fetch. */
    @JvmStatic
    fun delete(context: Context, regionId: String) {
      val request = OneTimeWorkRequestBuilder<RegionBundleWorker>()
        .setInputData(workDataOf(KEY_REGION to regionId, KEY_DELETE to true))
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork(workName(regionId), ExistingWorkPolicy.REPLACE, request)
    }

    private fun workName(regionId: String) = "sca_hazard_bundle_$regionId"
  }
}

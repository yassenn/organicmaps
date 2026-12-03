package app.scarpirates.hazards

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Periodic LAN-sync worker: delta-syncs hazards and flushes the offline report
 * queue when LAN sync is enabled in settings (opt-in, plain HTTP on the same
 * Wi-Fi; never metered data — SCA-2 §2/§5 and the owner addendum).
 *
 * Lives in `:libs:hazards` (not the app module) so all hazard logic stays in
 * one package; WorkManager needs no manifest entry beyond the library's own.
 */
class HazardSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val settings = HazardSettings(applicationContext)
    if (!settings.isLanSyncEnabled()) return Result.success()
    val url = settings.lanBaseUrl()
    if (url.isBlank()) return Result.success()

    val store = HazardStore(applicationContext)
    try {
      val api = OkHttpHazardApi(url)
      val sync = HazardSync(api, store, HazardSyncState(applicationContext))
      sync.deltaSync(HazardRegions.SPAIN)
      sync.flushReports()
      // Repaint the live map layer if a session is showing (no-op otherwise).
      HazardMapLayer.requestRefresh()
    } catch (_: Exception) {
      // Transport problems are normal here (car away from home Wi-Fi); the
      // queue is durable and the next run retries. Construction/parse failures
      // are caught too — a worker must never crash the process.
    } finally {
      store.close()
    }
    return Result.success()
  }

  companion object {
    private const val UNIQUE_WORK_NAME = "sca_hazards_lan_sync"
    private const val UNIQUE_ONESHOT_WORK_NAME = "sca_hazards_lan_sync_now"

    /**
     * Poll cadence for the periodic delta sync. The backend refreshes its live
     * DGT/SCT incidents every ~2 min; 15 min keeps the phone's hazard layer close
     * to live without waking the radio constantly. LAN sync is opt-in and
     * Wi-Fi-only (never metered data — SCA-2 §2/§5 and the owner addendum).
     */
    private const val SYNC_INTERVAL_MINUTES = 15L

    /** Enqueues (or updates) the periodic sync; Wi-Fi-only per the contract. */
    @JvmStatic
    fun schedule(context: Context) {
      val constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .build()
      val request = PeriodicWorkRequestBuilder<HazardSyncWorker>(SYNC_INTERVAL_MINUTES, TimeUnit.MINUTES)
        .setConstraints(constraints)
        .build()
      WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Enqueues an immediate one-shot delta poll (used on app start and whenever
     * connectivity returns). WorkManager's UNMETERED constraint holds it until the
     * service is actually reachable, so a call while offline is harmless: the work
     * simply waits for Wi-Fi. `KEEP` so rapid calls do not stack duplicate runs.
     */
    @JvmStatic
    fun syncNow(context: Context) {
      val constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .build()
      val request = OneTimeWorkRequestBuilder<HazardSyncWorker>()
        .setConstraints(constraints)
        .build()
      WorkManager.getInstance(context)
        .enqueueUniqueWork(UNIQUE_ONESHOT_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Cancels the periodic sync (LAN sync disabled in settings). */
    @JvmStatic
    fun cancel(context: Context) {
      WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
    }
  }
}

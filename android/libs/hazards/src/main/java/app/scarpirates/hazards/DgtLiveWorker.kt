package app.scarpirates.hazards

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Background refresh of the DGT/SCT live incidents (any network, incl. mobile data — the feed
 * is gzip-compressed and conditional GETs make unchanged polls nearly free). While the map is
 * open, [HazardMapLayer] polls every 2 min on top of this 15-min floor.
 */
class DgtLiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    DgtLiveSync.pollIfDue(applicationContext)
    return Result.success()
  }

  companion object {
    private const val UNIQUE_WORK_NAME = "sca_hazards_dgt_live"

    @JvmStatic
    fun schedule(context: Context) {
      val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
      val request = PeriodicWorkRequestBuilder<DgtLiveWorker>(15, TimeUnit.MINUTES)
        .setConstraints(constraints)
        .build()
      WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    @JvmStatic
    fun cancel(context: Context) {
      WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
    }
  }
}

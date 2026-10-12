package app.scarpirates.hazards

import android.content.Context

/**
 * First-run bootstrap: seeds the store from the bundled snapshot once, then
 * keeps the periodic LAN-sync worker in sync with the settings toggle.
 *
 * Idempotent — every app start re-checks the sync-state cursor, so a fresh
 * install (or a cleared data dir) re-seeds and no-op otherwise.
 */
object HazardBootstrap {
  private const val ASSET_PATH = "hazards/spain.hazards"

  @JvmStatic
  fun onAppCreate(context: Context) {
    val store = HazardStore(context)
    try {
      val syncState = HazardSyncState(context)
      if (syncState.lastServerTime == null) {
        context.assets.open(ASSET_PATH).use { stream ->
          when (val result = SnapshotLoader.load(stream, store, HazardTimes.nowUtc())) {
            is SnapshotLoadResult.Success -> syncState.lastServerTime = result.header.serverTime
            is SnapshotLoadResult.Failure -> {} // Store stays empty; next sync fills it.
          }
        }
      }
    } catch (_: Exception) {
      // Missing asset or read failure must never break app startup.
    } finally {
      store.close()
    }

    // Keep the worker aligned with the current settings.
    val settings = HazardSettings(context)
    if (settings.isLanSyncEnabled()) HazardSyncWorker.schedule(context) else HazardSyncWorker.cancel(context)
  }
}

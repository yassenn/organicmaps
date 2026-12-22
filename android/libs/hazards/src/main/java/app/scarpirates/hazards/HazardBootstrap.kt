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
  private const val PREFS = "hazards_bootstrap"
  private const val KEY_SEED_VERSION = "seed_version"
  /**
   * Bump when the bundled snapshot gains data an existing install must pick up without a
   * reinstall (2 = tramo section lines). Stores seeded before it get [SnapshotLoader.backfillLines].
   */
  private const val SEED_VERSION = 2

  @JvmStatic
  fun onAppCreate(context: Context) {
    val store = HazardStore(context)
    try {
      val syncState = HazardSyncState(context)
      val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      if (syncState.lastServerTime == null) {
        context.assets.open(ASSET_PATH).use { stream ->
          when (val result = SnapshotLoader.load(stream, store, HazardTimes.nowUtc())) {
            is SnapshotLoadResult.Success -> {
              syncState.lastServerTime = result.header.serverTime
              prefs.edit().putInt(KEY_SEED_VERSION, SEED_VERSION).apply()
            }
            is SnapshotLoadResult.Failure -> {} // Store stays empty; next sync fills it.
          }
        }
      } else if (prefs.getInt(KEY_SEED_VERSION, 1) < SEED_VERSION) {
        val nowUtc = HazardTimes.nowUtc()
        val n = context.assets.open(ASSET_PATH).use { stream ->
          SnapshotLoader.backfillLines(stream, { store.activeHazardById(it, nowUtc) }, store)
        }
        if (n >= 0) {
          prefs.edit().putInt(KEY_SEED_VERSION, SEED_VERSION).apply()
          android.util.Log.i("ScarHazard", "bootstrap: backfilled $n tramo lines")
        }
      }
    } catch (_: Exception) {
      // Missing asset or read failure must never break app startup.
    } finally {
      store.close()
    }

    // Offline radars for the Spain -> Morocco trip, applied in the background once per pack build.
    TripPack.applyAsync(context)

    val liveSettings = HazardSettings(context)
    // Live DGT/SCT incidents straight from DGT (internet, no LAN backend needed).
    if (liveSettings.isLiveDgtEnabled()) DgtLiveWorker.schedule(context) else DgtLiveWorker.cancel(context)

    // Keep the worker aligned with the current settings, and poll once now so a
    // launch with connectivity picks up the latest live incidents immediately.
    val settings = HazardSettings(context)
    if (settings.isLanSyncEnabled()) {
      HazardSyncWorker.schedule(context)
      HazardSyncWorker.syncNow(context)
    } else {
      HazardSyncWorker.cancel(context)
    }
  }
}

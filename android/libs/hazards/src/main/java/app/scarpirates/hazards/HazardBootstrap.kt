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

  /** Test hook: told "start", "seed done", "workers", "pack", "pack done" and "refresh" on the thread that does each. */
  @Volatile
  internal var onStep: ((String) -> Unit)? = null

  /**
   * Called on the main thread at app start. Nothing here opens the database: the first open may
   * have to upgrade it, and the seed writes thousands of rows. All of that runs on the pack
   * thread, seed first, then the pack, then the map is told to draw again. A GPS fix or a map
   * render that comes earlier opens the store on its own background thread and simply finds
   * fewer rows.
   */
  @JvmStatic
  fun onAppCreate(context: Context) {
    val app = context.applicationContext
    prepareAsync(app) {
      onStep?.invoke("workers")
      scheduleWorkers(app)
    }
  }

  /** Seed, then [afterSeed] (the sync workers: a sync must not run before the seed), then the pack, then a map refresh. */
  internal fun prepareAsync(context: Context, afterSeed: Runnable) {
    TripPack.applyAsync(
      context,
      before = {
        onStep?.invoke("start")
        try {
          seed(context)
          onStep?.invoke("seed done")
        } finally {
          // Scheduling the workers must never keep the pack from being applied.
          try {
            afterSeed.run()
          } catch (e: Exception) {
            android.util.Log.w("ScarHazard", "bootstrap: workers not scheduled", e)
          }
        }
        onStep?.invoke("pack")
      },
      after = {
        onStep?.invoke("pack done")
        HazardMapLayer.requestRefresh()
        onStep?.invoke("refresh")
      },
    )
  }

  /** The bundled snapshot, once per install; an old database is upgraded here, by the first query. */
  internal fun seed(context: Context) {
    val store = HazardStore(context)
    try {
      // Opens (and, on an old install, upgrades) the database here before anything else can.
      store.hasActiveHazard("", HazardTimes.nowUtc())
      val syncState = HazardSyncState(context)
      val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      if (syncState.lastServerTime == null) {
        context.assets.open(ASSET_PATH).use { stream ->
          when (val result = SnapshotLoader.load(stream, store, HazardTimes.nowUtc())) {
            is SnapshotLoadResult.Success -> {
              syncState.lastServerTime = result.header.serverTime
              prefs.edit().putInt(KEY_SEED_VERSION, SEED_VERSION).apply()
            }
            // Store stays empty; next sync fills it.
            is SnapshotLoadResult.Failure -> android.util.Log.w("ScarHazard", "bootstrap: seed not loaded: $result")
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
    } catch (e: Exception) {
      // Missing asset or read failure must never break app startup.
      android.util.Log.w("ScarHazard", "bootstrap: seed failed", e)
    } finally {
      store.close()
    }
  }

  private fun scheduleWorkers(context: Context) {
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

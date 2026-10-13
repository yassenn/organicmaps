package app.scarpirates.nearby

import android.content.Context

/**
 * First-run bootstrap: seeds the on-device store from the bundled offline
 * snapshot once, so fuel stations and SOS providers are available with no network
 * at all.
 *
 * Idempotent — the seeded format version gates the work, so a fresh install (or a
 * cleared data dir) re-seeds and every later start is a no-op. Mirrors
 * `app.scarpirates.hazards.HazardBootstrap`, including its rule that a read
 * failure must never break app startup.
 */
object NearbyBootstrap {
    private const val ASSET_PATH = "nearby/spain.places"

    @JvmStatic
    fun onAppCreate(context: Context) {
        val store = SqliteNearbyPlaceStore(context)
        try {
            val prefs = context.applicationContext
                .getSharedPreferences(NearbySettings.PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(NearbySettings.KEY_SEEDED_FORMAT_VERSION, 0) >=
                NearbySnapshotLoader.SUPPORTED_FORMAT_VERSION
            ) {
                return
            }

            context.assets.open(ASSET_PATH).use { stream ->
                when (val result = NearbySnapshotLoader.load(stream, store)) {
                    is NearbySnapshotLoadResult.Success ->
                        prefs.edit()
                            .putInt(NearbySettings.KEY_SEEDED_FORMAT_VERSION, result.header.formatVersion)
                            .apply()

                    is NearbySnapshotLoadResult.Failure -> {
                        // Store stays as it was; the next start retries the seed.
                    }
                }
            }
        } catch (_: Exception) {
            // Missing asset or read failure must never break app startup.
        } finally {
            store.close()
        }
    }
}
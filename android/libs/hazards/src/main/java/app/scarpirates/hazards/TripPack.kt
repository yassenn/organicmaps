package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Offline trip pack shipped in the APK (assets/hazards/trip-es-ma.hazards, built by the backend's
 * trip_pack.py): every radar, average-speed section, DGT INVIVE watched section, Catalan SCT radar
 * and section, OpenStreetMap camera of mainland Spain and northern Morocco, and Morocco's official
 * fixed-radar motorway sections. It is applied once per pack build as one region bundle, so a phone
 * with no network and no backend still has the whole Barcelona -> Rabat trip; region bundles and
 * live feeds fetched later update the same rows by id.
 *
 * Runs on its own thread: parsing and writing ~8k rows must never hold the main thread.
 */
object TripPack {
  const val REGION_ID = "trip-es-ma"
  private const val ASSET_PATH = "hazards/trip-es-ma.hazards"
  private const val PREFS = "hazards_trip_pack"
  private const val KEY_APPLIED = "applied_server_time"
  /**
   * Raise to have the same pack applied once more on phones that already have it. 1: a refresh of the
   * Catalan radars had taken directions, section lines and neighbouring cameras off its rows.
   */
  private const val REPAIR = 1
  private const val KEY_REPAIR = "applied_repair"
  private const val TAG = "ScarHazard"
  private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "hazard-trip-pack") }

  /**
   * Applies the pack on the pack thread. [before] runs first on that same thread (the first-run
   * seed: it must be in before the pack, and neither may hold the main thread), [after] when both
   * are done, whether or not the pack had anything to do.
   */
  @JvmStatic
  @JvmOverloads
  fun applyAsync(context: Context, before: Runnable? = null, after: Runnable? = null) {
    val app = context.applicationContext
    executor.execute {
      try {
        before?.run()
      } catch (e: Exception) {
        Log.w(TAG, "before the trip pack", e)
      }
      try {
        applyNow(app)
      } catch (e: Exception) {
        // A missing or unreadable asset must never break the app.
        Log.w(TAG, "trip pack not applied", e)
      }
      try {
        after?.run()
      } catch (e: Exception) {
        Log.w(TAG, "after the trip pack", e)
      }
    }
  }

  private fun applyNow(context: Context) {
    val parsed = context.assets.open(ASSET_PATH).use { read(it) }
    if (parsed == null) {
      Log.w(TAG, "trip pack not applied: unreadable")
      return
    }
    applyOnce(context, parsed)
  }

  /** Applies [parsed] unless this very pack, with its latest [REPAIR], is already in. */
  internal fun applyOnce(context: Context, parsed: Parsed) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getString(KEY_APPLIED, null) == parsed.serverTime && prefs.getInt(KEY_REPAIR, 0) >= REPAIR) return
    val store = HazardStore(context)
    try {
      apply(store, parsed.rows)
    } finally {
      store.close()
    }
    prefs.edit().putString(KEY_APPLIED, parsed.serverTime).putInt(KEY_REPAIR, REPAIR).apply()
    Log.i(TAG, "trip pack ${parsed.serverTime}: ${parsed.rows.size} rows applied")
  }

  class Parsed(val serverTime: String, val rows: List<Hazard>)

  /** Pack file -> rows (expired ones dropped), or null when unreadable. */
  @JvmStatic
  fun read(stream: InputStream): Parsed? {
    val rows = ArrayList<Hazard>()
    val writer = object : HazardStoreWriter {
      override fun upsert(hazards: Collection<Hazard>) {
        rows.addAll(hazards)
      }

      override fun pruneExpired(nowUtc: String) {}
    }
    val result = SnapshotLoader.load(stream, writer, HazardTimes.nowUtc())
    if (result !is SnapshotLoadResult.Success) return null
    val now = HazardTimes.nowUtc()
    return Parsed(result.header.serverTime, rows.filter { !it.isExpired(now) })
  }

  /** The pack holds no French row: trip_pack.py drops every row inside France when it builds it. */
  @JvmStatic
  fun apply(store: RegionBundleStore, rows: List<Hazard>) {
    store.applyRegionBundle(REGION_ID, rows)
  }
}

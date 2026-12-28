package app.scarpirates.hazards

import android.content.Context
import app.organicmaps.sdk.downloader.CountryItem
import app.organicmaps.sdk.downloader.MapManager

/**
 * Ties hazard bundles to map downloads: a leaf map region that reaches "downloaded"
 * (new download or update) triggers a bundle fetch; one that goes back to
 * "downloadable" (map deleted) drops its bundle. A country or continent download is
 * reported leaf by leaf, so each of its regions gets its own bundle.
 *
 * Call [attach] once the native core is initialised (it needs MapManager).
 */
object RegionBundleWatcher {
  private const val PREFS = "hazards_region_bundles"
  private const val KEY_REGIONS = "regions"
  private const val KEY_ADOPTED = "adopted_existing_maps"
  private var slot = 0

  @JvmStatic
  fun attach(context: Context) {
    val app = context.applicationContext
    MapEngine.isReady = true
    if (slot != 0) return
    slot = MapManager.nativeSubscribe(object : MapManager.StorageCallback {
      override fun onStatusChanged(data: List<MapManager.StorageCallbackData>) {
        for (item in data) {
          if (!item.isLeafNode) continue
          when (item.newStatus) {
            CountryItem.STATUS_DONE -> {
              remember(app, item.countryId)
              RegionBundleWorker.fetch(app, item.countryId)
            }
            CountryItem.STATUS_DOWNLOADABLE -> if (item.countryId in tracked(app)) {
              RegionBundleWorker.delete(app, item.countryId)
            }
          }
        }
      }

      override fun onProgress(countryId: String, localSize: Long, remoteSize: Long) {}
    })
    try {
      reconcile(app)
    } catch (e: Exception) {
      // Bundles are optional: never break app start over them.
      android.util.Log.w("ScarHazard", "region bundle reconcile failed", e)
    }
  }

  /**
   * App start: a region whose map was deleted while we were not listening loses its
   * bundle; a downloaded one that never got its bundle (offline at the time) retries.
   */
  private fun reconcile(context: Context) {
    // First run with this feature: adopt the maps downloaded before it existed.
    if (!prefs(context).getBoolean(KEY_ADOPTED, false)) {
      downloadedLeaves(null, HashSet()).forEach { remember(context, it) }
      prefs(context).edit().putBoolean(KEY_ADOPTED, true).apply()
    }
    for (regionId in tracked(context)) {
      when (MapManager.nativeGetStatus(regionId)) {
        CountryItem.STATUS_DOWNLOADABLE -> RegionBundleWorker.delete(context, regionId)
        CountryItem.STATUS_DONE, CountryItem.STATUS_UPDATABLE ->
          if (!java.io.File(context.filesDir, "hazard_bundles").let { RegionBundleCache(it).meta(regionId) != null }) {
            RegionBundleWorker.fetch(context, regionId)
          }
      }
    }
  }

  /** Downloaded leaf regions under [root] (null = all downloaded maps). */
  private fun downloadedLeaves(root: String?, seen: MutableSet<String>): List<String> {
    val items = ArrayList<CountryItem>()
    MapManager.nativeListItems(root, 0.0, 0.0, false, true, items)
    val out = ArrayList<String>()
    for (item in items) {
      if (!seen.add(item.id) || item.id == "World" || item.id == "WorldCoasts") continue
      if (item.totalChildCount > 0) {
        out.addAll(downloadedLeaves(item.id, seen))
      } else if (item.status == CountryItem.STATUS_DONE || item.status == CountryItem.STATUS_UPDATABLE) {
        out.add(item.id)
      }
    }
    return out
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun tracked(context: Context): Set<String> = prefs(context).getStringSet(KEY_REGIONS, emptySet()).orEmpty()

  private fun remember(context: Context, regionId: String) {
    val set = HashSet(tracked(context))
    if (set.add(regionId)) prefs(context).edit().putStringSet(KEY_REGIONS, set).apply()
  }

  /** The backend address changed: refetch every downloaded region's bundle (conditional GETs). */
  @JvmStatic
  fun refetchAll(context: Context) {
    val app = context.applicationContext
    for (regionId in tracked(app)) RegionBundleWorker.fetch(app, regionId)
  }

  /** Called once a region's bundle is deleted. */
  fun forget(context: Context, regionId: String) {
    val set = HashSet(tracked(context))
    if (set.remove(regionId)) prefs(context).edit().putStringSet(KEY_REGIONS, set).apply()
  }
}

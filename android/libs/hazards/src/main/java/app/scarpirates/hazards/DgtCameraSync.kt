package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Refreshes DGT's fixed-camera list straight from DGT's National Access Point (no backend).
 * Its main job is the tramo (average-speed section) entry -> exit lines that the bundled
 * snapshot lacks, so sections can be painted red on the route; it also picks up new cameras.
 *
 * The list changes rarely, so it is fetched at most once per [INTERVAL_MS] (a conditional GET
 * makes an unchanged list nearly free) and retried at the next poll after a failure. Rows are
 * only ever upserted, never deleted: a camera missing from one download is kept.
 */
object DgtCameraSync {
  private const val TAG = "ScarDgtCameras"
  private const val PREFS = "hazards_dgt_cameras"
  private const val KEY_LAST_OK = "last_ok_ms"
  private const val KEY_ETAG = "etag"
  private const val KEY_LAST_MODIFIED = "last_modified"
  private const val KEY_PARSER_VERSION = "parser_version"
  /**
   * Bump whenever [DgtCameraFeed] starts extracting something new (2 = tramo entry -> exit
   * lines). A device that synced with an older parser then refetches the full list at once,
   * ignoring the weekly interval and the ETag (a 304 would otherwise keep the old rows forever).
   */
  private const val PARSER_VERSION = 2
  private val INTERVAL_MS = TimeUnit.DAYS.toMillis(7)
  /** The real list is ~1 MB; anything tiny is an outage page. */
  private const val MIN_FEED_BYTES = 10_000

  private val running = AtomicBoolean(false)

  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(90, TimeUnit.SECONDS)
      .build()
  }

  /**
   * Downloads and applies the list when the last successful sync is older than a week (or
   * [force]). Blocking — call off the main thread. Returns true when the store changed. Never throws.
   */
  @JvmStatic
  @JvmOverloads
  fun syncIfDue(context: Context, force: Boolean = false): Boolean {
    val app = context.applicationContext
    if (!HazardSettings(app).isLiveDgtEnabled()) return false
    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val stale = prefs.getInt(KEY_PARSER_VERSION, 0) < PARSER_VERSION
    if (!force && !stale && now - prefs.getLong(KEY_LAST_OK, 0L) in 0 until INTERVAL_MS) return false
    if (!running.compareAndSet(false, true)) return false
    var changed = false
    val store = HazardStore(app)
    try {
      val req = Request.Builder().url(DgtCameraFeed.URL)
        .header("User-Agent", "scar-hazard-maps/1.0 (personal project)")
        .header("Accept", "application/xml, text/xml, */*")
        .apply {
          if (stale) return@apply
          prefs.getString(KEY_ETAG, null)?.let { header("If-None-Match", it) }
          prefs.getString(KEY_LAST_MODIFIED, null)?.let { header("If-Modified-Since", it) }
        }
        .build()
      client.newCall(req).execute().use { resp ->
        if (resp.code == 304) {
          prefs.edit().putLong(KEY_LAST_OK, now).apply()
          return false
        }
        check(resp.isSuccessful) { "HTTP ${resp.code}" }
        val bytes = resp.body?.bytes() ?: error("empty body")
        check(bytes.size >= MIN_FEED_BYTES) { "camera list suspiciously small (${bytes.size} bytes)" }
        val nowUtc = HazardTimes.nowUtc(now)
        val cameras = DgtCameraFeed.parse(bytes, nowUtc)
        check(cameras.isNotEmpty()) { "camera list parsed to 0 rows (format changed?)" }
        store.upsert(DgtCameraFeed.merge(cameras) { store.activeHazardById(it, nowUtc) })
        prefs.edit()
          .putLong(KEY_LAST_OK, now)
          .putString(KEY_ETAG, resp.header("ETag"))
          .putString(KEY_LAST_MODIFIED, resp.header("Last-Modified"))
          .putInt(KEY_PARSER_VERSION, PARSER_VERSION)
          .apply()
        changed = true
        Log.i(TAG, "${cameras.size} DGT cameras applied (${cameras.count { it.line != null }} tramo sections)")
      }
    } catch (e: Exception) {
      Log.w(TAG, "DGT camera list sync failed: ${e.message}")
    } finally {
      store.close()
      running.set(false)
    }
    if (changed) HazardMapLayer.requestRefresh()
    return changed
  }
}

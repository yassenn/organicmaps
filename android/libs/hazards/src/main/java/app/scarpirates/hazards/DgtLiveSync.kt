package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Pulls the DGT + SCT live incident feeds straight from DGT's National Access Point whenever
 * the phone has internet, and applies them to the on-device store. Offline, the last applied
 * incidents stay until their `expiresAt` (and the bundled snapshot keeps the cameras).
 *
 * Conditional GET (ETag / Last-Modified) + OkHttp's transparent gzip keep repeat polls cheap;
 * the NAP itself refreshes about every 2 minutes, so polls are throttled to [MIN_INTERVAL_MS].
 */
object DgtLiveSync {
  private const val TAG = "ScarDgtLive"
  private const val PREFS = "hazards_dgt_live"
  private const val KEY_LAST_POLL = "last_poll_ms"
  private const val MIN_INTERVAL_MS = 110_000L
  /** Refuse a suspiciously small body (outage page) instead of wiping live incidents. */
  private const val MIN_FEED_BYTES = 1000

  /** The feeds refresh every couple of minutes; older incidents say nothing sure about the traffic now. */
  private const val MAX_FRESH_AGE_MS = 20 * 60_000L

  private val running = AtomicBoolean(false)

  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()
  }

  private val FEEDS = listOf(
    DgtLiveFeed.SOURCE_DGT to DgtLiveFeed.DGT_URL,
    DgtLiveFeed.SOURCE_SCT to DgtLiveFeed.SCT_URL,
  )

  internal val FEED_SOURCES: List<String> = FEEDS.map { it.first }

  /** The feeds whose incidents in the store were confirmed by the server lately. */
  @JvmStatic
  fun freshFeeds(context: Context, nowMs: Long): Set<String> {
    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    return FEED_SOURCES.filterTo(HashSet()) { isFresh(prefs.getLong("read_ms_$it", 0L), nowMs) }
  }

  /** The feed was applied by a version that didn't note when it was written. */
  internal const val NOT_NOTED = -1L

  /**
   * True when a feed must be read even if it didn't change: it was applied whole ([trimmed] is false) and stands
   * still since, or nobody noted its time. [publishedMs] is 0 for a feed that doesn't say it.
   */
  internal fun mustReadAgain(publishedMs: Long, trimmed: Boolean, nowMs: Long): Boolean =
    publishedMs == NOT_NOTED || (!trimmed && publishedMs > 0L && DgtLiveFeed.isStale(publishedMs, nowMs))

  internal fun isFresh(readMs: Long, nowMs: Long): Boolean = nowMs - readMs in 0..MAX_FRESH_AGE_MS

  /**
   * Polls both feeds if the last poll is older than the throttle (or [force]). Blocking — call
   * off the main thread. Returns true when the store changed. Never throws.
   */
  @JvmStatic
  @JvmOverloads
  fun pollIfDue(context: Context, force: Boolean = false): Boolean {
    val app = context.applicationContext
    if (!HazardSettings(app).isLiveDgtEnabled()) return false
    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    if (!force && now - prefs.getLong(KEY_LAST_POLL, 0L) in 0 until MIN_INTERVAL_MS) return false
    if (!running.compareAndSet(false, true)) return false
    var changed = false
    val store = HazardStore(app)
    try {
      prefs.edit().putLong(KEY_LAST_POLL, now).apply()
      val nowUtc = HazardTimes.nowUtc(now)
      for ((source, url) in FEEDS) {
        try {
          val again = mustReadAgain(prefs.getLong("published_ms_$source", NOT_NOTED), prefs.getBoolean("stale_$source", false), now)
          val got = fetch(prefs, source, url, conditional = !again)
          if (got == null) { // 304: unchanged
            if (!prefs.getBoolean("stale_$source", false)) prefs.edit().putLong("read_ms_$source", now).apply()
            continue
          }
          val feed = DgtLiveFeed.read(got.body, source, nowUtc)
          val stale = DgtLiveFeed.isStale(feed.publishedMs, now)
          val hazards = feed.current(now)
          store.replaceLiveSource("$source-", hazards)
          // Validators only after a successful apply, so a failed parse retries a full GET.
          prefs.edit().putString("etag_$source", got.etag).putString("lm_$source", got.lastModified)
            .putLong("published_ms_$source", feed.publishedMs ?: 0L).putBoolean("stale_$source", stale)
            .apply { if (stale) remove("read_ms_$source") else putLong("read_ms_$source", now) }
            .apply()
          changed = true
          Log.i(TAG, "$source: ${hazards.size} live incidents applied" + if (stale) ", the feed is out of date" else "")
        } catch (e: Exception) {
          // One feed failing (offline, outage, format change) must not block the other,
          // and keeps the incidents already in the store.
          Log.w(TAG, "$source poll failed: ${e.message}")
        }
      }
      if (changed) store.pruneExpired(nowUtc)
    } finally {
      store.close()
      running.set(false)
    }
    if (changed) HazardMapLayer.requestRefresh()
    // Weekly refresh of DGT's fixed-camera list (tramo lines), riding the same connectivity.
    if (DgtCameraSync.syncIfDue(app)) changed = true
    return changed
  }

  private class Fetched(val body: ByteArray, val etag: String?, val lastModified: String?)

  /** GET, with conditional headers unless [conditional] is false; null on 304. */
  private fun fetch(prefs: android.content.SharedPreferences, source: String, url: String, conditional: Boolean): Fetched? {
    val req = Request.Builder().url(url)
      .header("User-Agent", "scar-hazard-maps/1.0 (personal project)")
      .header("Accept", "application/xml, text/xml, */*")
      .apply {
        if (!conditional) return@apply
        prefs.getString("etag_$source", null)?.let { header("If-None-Match", it) }
        prefs.getString("lm_$source", null)?.let { header("If-Modified-Since", it) }
      }
      .build()
    client.newCall(req).execute().use { resp ->
      if (resp.code == 304) return null
      check(resp.isSuccessful) { "HTTP ${resp.code}" }
      val bytes = resp.body?.bytes() ?: error("empty body")
      check(bytes.size >= MIN_FEED_BYTES) { "feed suspiciously small (${bytes.size} bytes)" }
      return Fetched(bytes, resp.header("ETag"), resp.header("Last-Modified"))
    }
  }
}

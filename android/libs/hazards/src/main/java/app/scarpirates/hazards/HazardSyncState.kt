package app.scarpirates.hazards

import android.content.Context

/**
 * Persisted state for LAN sync (opt-in, plain HTTP per API.md v2): the
 * `server_time` to feed `since=` on the next delta, and when the last sync
 * finished. Kept apart from user settings so tests and the settings screen
 * can evolve independently.
 */
interface HazardSyncStateStore {
  /** `server_time` of the last full sync or snapshot load; null before any apply. */
  var lastServerTime: String?

  /** Wall-clock millis of the last completed sync; 0 before any sync. */
  var lastSyncAtMillis: Long
}

/** SharedPreferences-backed implementation. */
class HazardSyncState(context: Context) : HazardSyncStateStore {
  private val prefs = context.getSharedPreferences("hazards_sync", Context.MODE_PRIVATE)
  private val editor get() = prefs.edit()

  override var lastServerTime: String?
    get() = prefs.getString(KEY_SERVER_TIME, null)
    set(value) = editor.putString(KEY_SERVER_TIME, value).apply()

  override var lastSyncAtMillis: Long
    get() = prefs.getLong(KEY_LAST_SYNC, 0L)
    set(value) = editor.putLong(KEY_LAST_SYNC, value).apply()

  private companion object {
    const val KEY_SERVER_TIME = "last_server_time"
    const val KEY_LAST_SYNC = "last_sync_at"
  }
}

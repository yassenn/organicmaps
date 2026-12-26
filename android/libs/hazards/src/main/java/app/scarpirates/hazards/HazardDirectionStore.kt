package app.scarpirates.hazards

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * What the driver told us about a camera's monitored direction, *relative to travel*.
 * Absolute bearings are only known while driving, so the answer is kept relative and
 * resolved against the route/heading at filter time.
 */
enum class UserDirection {
  /** Monitors the same direction the driver travels -> this is the driver's side. */
  OURS,

  /** Monitors the opposite carriageway -> the driver's side is not enforced. */
  OPPOSITE,

  /** "Not sure": counts like no answer. The row stays visible and the next approach asks again. */
  UNSURE;

  companion object {
    fun fromName(name: String?): UserDirection? = entries.firstOrNull { it.name == name }
  }
}

/**
 * Per-camera direction overrides set from the approach card and the camera's card on the map, persisted as one JSON map
 * (hazard id -> [UserDirection]) in SharedPreferences so no DB migration is needed.
 */
class HazardDirectionStore(context: Context) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences("hazards_directions", Context.MODE_PRIVATE)

  /** Every override. Parsed from a single string, cheap enough per map re-render. */
  fun all(): Map<String, UserDirection> = synchronized(LOCK) { read() }

  private fun read(): Map<String, UserDirection> {
    val raw = prefs.getString(KEY, null) ?: return emptyMap()
    return try {
      val json = JSONObject(raw)
      buildMap {
        for (id in json.keys()) UserDirection.fromName(json.optString(id))?.let { put(id, it) }
      }
    } catch (_: Exception) {
      // Corrupt blob: behave as if nothing was set rather than break the map.
      emptyMap()
    }
  }

  fun get(id: String): UserDirection? = all()[id]

  fun set(id: String, direction: UserDirection) = change { it[id] = direction }

  fun clear(id: String) = change { it.remove(id) }

  /** Gives [id] this answer unless it has one already (an answer carried over never replaces the driver's own). */
  fun setIfAbsent(id: String, direction: UserDirection) = change { if (id !in it) it[id] = direction }

  /**
   * Read, change and write back as one step. Every store of the app shares the one map and the
   * whole map is rewritten each time, so the lock is the process's, not this object's: a carry-over
   * on a worker thread and the driver's tap on the main thread must not overwrite each other.
   */
  private fun change(block: (MutableMap<String, UserDirection>) -> Unit) = synchronized(LOCK) {
    val map = read().toMutableMap()
    block(map)
    val json = JSONObject()
    for ((k, v) in map) json.put(k, v.name)
    // apply() changes what every reader in the process sees at once; the disk write follows.
    prefs.edit().putString(KEY, json.toString()).apply()
  }

  private companion object {
    const val KEY = "overrides"
    val LOCK = Any()
  }
}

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

  /** Driver declined ("Not sure") -> don't ask again; keep the row visible. */
  UNSURE;

  companion object {
    fun fromName(name: String?): UserDirection? = entries.firstOrNull { it.name == name }
  }
}

/**
 * Per-camera direction overrides set from the approach card, persisted as one JSON map
 * (hazard id -> [UserDirection]) in SharedPreferences so no DB migration is needed.
 */
class HazardDirectionStore(context: Context) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences("hazards_directions", Context.MODE_PRIVATE)

  /** Every override. Parsed from a single string, cheap enough per map re-render. */
  @Synchronized
  fun all(): Map<String, UserDirection> {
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

  @Synchronized
  fun set(id: String, direction: UserDirection) = put(id, direction)

  @Synchronized
  fun clear(id: String) = put(id, null)

  private fun put(id: String, direction: UserDirection?) {
    val map = all().toMutableMap()
    if (direction == null) map.remove(id) else map[id] = direction
    val json = JSONObject()
    for ((k, v) in map) json.put(k, v.name)
    prefs.edit().putString(KEY, json.toString()).apply()
  }

  private companion object {
    const val KEY = "overrides"
  }
}

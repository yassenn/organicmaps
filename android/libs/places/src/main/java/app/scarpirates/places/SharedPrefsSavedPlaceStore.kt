package app.scarpirates.places

import android.content.Context
import org.json.JSONObject

/**
 * [SavedPlaceStore] backed by SharedPreferences. Local device storage only — no network, no upload.
 * Corrupt or out-of-range entries are treated as "not saved" rather than crashing.
 */
class SharedPrefsSavedPlaceStore(context: Context) : SavedPlaceStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(kind: PlaceKind): SavedPlace? {
        val raw = prefs.getString(key(kind), null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            SavedPlace(
                kind = kind,
                latitude = json.getDouble("lat"),
                longitude = json.getDouble("lon"),
                label = json.optString("label", ""),
                updatedAtMillis = json.getLong("updatedAt"),
            )
        }.getOrNull()?.takeIf { it.isValid }
    }

    override fun save(place: SavedPlace) {
        val json = JSONObject()
            .put("lat", place.latitude)
            .put("lon", place.longitude)
            .put("label", place.label)
            .put("updatedAt", place.updatedAtMillis)
        prefs.edit().putString(key(place.kind), json.toString()).apply()
    }

    override fun clear(kind: PlaceKind) {
        prefs.edit().remove(key(kind)).apply()
    }

    private fun key(kind: PlaceKind) = "place_" + kind.name.lowercase()

    private companion object {
        const val PREFS_NAME = "scar_places"
    }
}

package app.scarpirates.parking

import android.content.Context
import org.json.JSONObject

/**
 * [ParkingSpotStore] backed by SharedPreferences. Local device storage only — no network, no
 * upload. Corrupt or out-of-range entries are treated as "no spot" rather than crashing.
 */
class SharedPrefsParkingSpotStore(context: Context) : ParkingSpotStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): ParkingSpot? {
        val raw = prefs.getString(KEY_SPOT, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            ParkingSpot(
                latitude = json.getDouble("lat"),
                longitude = json.getDouble("lon"),
                savedAtMillis = json.getLong("savedAt"),
                note = json.optString("note", ""),
            )
        }.getOrNull()?.takeIf { it.isValid }
    }

    override fun save(spot: ParkingSpot) {
        val json = JSONObject()
            .put("lat", spot.latitude)
            .put("lon", spot.longitude)
            .put("savedAt", spot.savedAtMillis)
            .put("note", spot.note)
        prefs.edit().putString(KEY_SPOT, json.toString()).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_SPOT).apply()
    }

    private companion object {
        const val PREFS_NAME = "scar_parking"
        const val KEY_SPOT = "spot"
    }
}

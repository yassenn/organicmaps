package app.scarpirates.nearby

import android.content.Context

/**
 * Which nearby layers are painted on the map. Both default to on: the fork's
 * premise is that fuel and emergency points are visible without asking.
 *
 * Offline-only state (SharedPreferences), like [app.scarpirates.parking
 * .SharedPrefsParkingSpotStore] — nothing leaves the device.
 */
class NearbySettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isFuelLayerEnabled(): Boolean = prefs.getBoolean(KEY_FUEL_LAYER, true)

    fun setFuelLayerEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_FUEL_LAYER, enabled).apply()

    fun isSosLayerEnabled(): Boolean = prefs.getBoolean(KEY_SOS_LAYER, true)

    fun setSosLayerEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_SOS_LAYER, enabled).apply()

    companion object {
        const val PREFS = "scar_nearby"
        const val KEY_FUEL_LAYER = "layer_fuel_enabled"
        const val KEY_SOS_LAYER = "layer_sos_enabled"

        /** Set once the bundled snapshot has been loaded into the store. */
        const val KEY_SEEDED_FORMAT_VERSION = "seeded_format_version"
    }
}
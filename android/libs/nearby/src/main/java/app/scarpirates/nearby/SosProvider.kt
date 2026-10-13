package app.scarpirates.nearby

import com.google.gson.annotations.SerializedName

/**
 * Emergency-service categories, mirroring Waze's SOS provider list with only the
 * kinds that open data can actually supply (OSM emergency/amenity tags).
 *
 * [kindOrdinal] must stay in sync with `NearbyMark::Kind` in
 * `libs/map/nearby_mark.hpp` — it is the value handed across JNI to pick the map
 * glyph. `Fuel` is ordinal 0 there and is not an SOS category.
 */
enum class SosCategory(val wireName: String, val kindOrdinal: Int) {
    EMERGENCY_PHONE("emergency_phone", 1),
    DEFIBRILLATOR("defibrillator", 2),
    FIRE_STATION("fire_station", 3),
    POLICE("police", 4),
    HOSPITAL("hospital", 5),
    DOCTOR("doctor", 6),
    OTHER("other", 7);

    companion object {
        /**
         * Unknown/absent wire names map to [OTHER] rather than dropping the row:
         * a future server category must not make an emergency point vanish.
         */
        fun fromWireName(name: String?): SosCategory = values().firstOrNull { it.wireName == name } ?: OTHER
    }
}

/**
 * An SOS / emergency-service provider from open data (OSM `emergency=*`,
 * `amenity=fire_station`, `amenity=police`, `healthcare=hospital`).
 *
 * Offline-first: read from the on-device store, never the network. [phone] is
 * whatever the open data carries — the app dials it only on an explicit tap.
 */
data class SosProvider(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val category: SosCategory,
    val phone: String? = null,
    val address: String? = null,
    @SerializedName("opening_hours") val openingHours: String? = null,
    @SerializedName("osm_id") val osmId: String? = null,
) {
    val isValid: Boolean
        get() = id.isNotBlank() && name.isNotBlank() && lat in -90.0..90.0 && lon in -180.0..180.0
}
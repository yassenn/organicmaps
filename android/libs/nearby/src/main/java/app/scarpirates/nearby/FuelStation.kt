package app.scarpirates.nearby

import com.google.gson.annotations.SerializedName

/**
 * A fuel station from open data (OSM `amenity=fuel`; prices from public
 * open-data lists where available).
 *
 * Offline-first: the row is stored on device and read from there; nothing here
 * touches the network. Optional fields are nullable because the snapshot omits
 * them and Gson does not run Kotlin default arguments.
 *
 * Prices are carried as the raw wire map ([pricesRaw]) and exposed typed as
 * [prices], so an unknown fuel grade from a newer source is ignored instead of
 * failing the parse.
 */
data class FuelStation(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val brand: String? = null,
    val address: String? = null,
    @SerializedName("opening_hours") val openingHours: String? = null,
    val currency: String? = null,
    /** Euros per litre keyed by fuel grade wire name, exactly as stored. */
    @SerializedName("prices") val pricesRaw: Map<String, Double>? = null,
    @SerializedName("price_updated_at") val priceUpdatedAt: String? = null,
    @SerializedName("osm_id") val osmId: String? = null,
) {
    val isValid: Boolean
        get() = id.isNotBlank() && name.isNotBlank() && lat in -90.0..90.0 && lon in -180.0..180.0

    /** Known grades only, euros per litre. A grade absent here is "not available". */
    val prices: Map<FuelType, Double>
        get() = pricesRaw.orEmpty().entries
            .mapNotNull { (grade, value) -> FuelType.fromWireName(grade)?.let { it to value } }
            .toMap()

    /** The price of [type], or `null` when the source has none. */
    fun priceFor(type: FuelType): Double? = prices[type]

    /** The grade with the lowest price, or `null` when no grade is priced. */
    val cheapest: Map.Entry<FuelType, Double>?
        get() = prices.entries.minByOrNull { it.value }
}
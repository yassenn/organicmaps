package app.scarpirates.nearby

/**
 * The nearby query surface the UI talks to: "what is around me, offline?".
 *
 * It owns no I/O of its own — it reads the on-device store through
 * [NearbyPlaceStoreReader] and applies [NearbySearch]. That split is what makes
 * the whole pipeline testable on the JVM with a fake store, and it means the
 * screens never touch SQLite or the network directly.
 */
class NearbyManager(private val store: NearbyPlaceStoreReader) {
    /** Fuel stations within [radiusMeters] of the origin, ordered by [sort]. */
    @JvmOverloads
    fun nearbyFuel(
        lat: Double,
        lon: Double,
        radiusMeters: Double = DEFAULT_FUEL_RADIUS_M,
        sort: FuelSort = FuelSort.DISTANCE,
        cheapestOf: FuelType = FuelType.EURO95,
    ): List<FuelStationWithDistance> {
        if (!lat.isFinite() || !lon.isFinite()) return emptyList()
        val box = Geo.boundingBox(lat, lon, radiusMeters)
        return NearbySearch.fuelNearby(store.fuelInBox(box[0], box[1], box[2], box[3]), lat, lon, radiusMeters, sort, cheapestOf)
    }

    /** SOS providers within [radiusMeters] of the origin, nearest first. */
    @JvmOverloads
    fun nearbySos(
        lat: Double,
        lon: Double,
        radiusMeters: Double = DEFAULT_SOS_RADIUS_M,
    ): List<SosProviderWithDistance> {
        if (!lat.isFinite() || !lon.isFinite()) return emptyList()
        val box = Geo.boundingBox(lat, lon, radiusMeters)
        return NearbySearch.sosNearby(store.sosInBox(box[0], box[1], box[2], box[3]), lat, lon, radiusMeters)
    }

    /** How much of each layer is loaded on device at all (empty-state messaging). */
    fun hasFuel(): Boolean = store.fuelCount() > 0

    /** See [hasFuel]. */
    fun hasSos(): Boolean = store.sosCount() > 0

    companion object {
        /** Waze's gas list shows a wide net; 25 km covers a driver's realistic detour. */
        const val DEFAULT_FUEL_RADIUS_M: Double = 25_000.0

        /** Emergency help must be genuinely local; 10 km is the useful radius. */
        const val DEFAULT_SOS_RADIUS_M: Double = 10_000.0
    }
}
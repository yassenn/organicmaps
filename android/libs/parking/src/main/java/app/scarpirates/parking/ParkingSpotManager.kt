package app.scarpirates.parking

/**
 * Remembers / clears / reads the user's parking spot. Pure logic over a [ParkingSpotStore] and an
 * injectable clock, so it is unit-testable without Android and never touches the network.
 */
class ParkingSpotManager @JvmOverloads constructor(
    private val store: ParkingSpotStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** @return the remembered spot, or `null`. */
    fun current(): ParkingSpot? = store.load()

    /**
     * Remember [latitude],[longitude] as the parking spot.
     * @throws IllegalArgumentException when the coordinates are out of range.
     */
    @JvmOverloads
    fun remember(latitude: Double, longitude: Double, note: String = ""): ParkingSpot {
        val spot = ParkingSpot(latitude, longitude, clock(), note)
        require(spot.isValid) { "Invalid parking coordinates: $latitude,$longitude" }
        store.save(spot)
        return spot
    }

    fun clear() = store.clear()

    /** Elapsed time since the spot was saved, clamped at zero against clock skew. */
    fun ageMillis(spot: ParkingSpot): Long = (clock() - spot.savedAtMillis).coerceAtLeast(0L)

    /** True when the spot is older than [staleAfterMillis] (defaults to ~12h). */
    fun isStale(spot: ParkingSpot, staleAfterMillis: Long = DEFAULT_STALE_AFTER_MILLIS): Boolean =
        ageMillis(spot) > staleAfterMillis

    companion object {
        /** A parking spot is treated as stale after ~12 hours (a typical day parked). */
        const val DEFAULT_STALE_AFTER_MILLIS: Long = 12L * 60L * 60L * 1000L
    }
}

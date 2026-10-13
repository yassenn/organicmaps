package app.scarpirates.parking

/**
 * Persistence for the single remembered [ParkingSpot]. Kept as an interface so the manager logic is
 * unit-testable without Android, and so the storage backend can change without touching callers.
 */
interface ParkingSpotStore {
    /** @return the stored spot, or `null` when none is remembered. */
    fun load(): ParkingSpot?

    fun save(spot: ParkingSpot)

    fun clear()
}

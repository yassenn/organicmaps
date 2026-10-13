package app.scarpirates.parking

/**
 * A remembered parking location (Waze `ParkingUpdateLocationActivity` parity, SCA-149 §5).
 *
 * Offline-only: it is a single locally-stored point, never synced or uploaded.
 */
data class ParkingSpot(
    val latitude: Double,
    val longitude: Double,
    val savedAtMillis: Long,
    val note: String = "",
) {
    /** Coordinates are valid for a real parking location. */
    val isValid: Boolean
        get() = latitude in -90.0..90.0 && longitude in -180.0..180.0 && savedAtMillis >= 0
}

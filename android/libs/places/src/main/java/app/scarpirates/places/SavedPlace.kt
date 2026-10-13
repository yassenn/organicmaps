package app.scarpirates.places

/**
 * A saved personal destination. Offline-only: stored locally, never synced or uploaded.
 *
 * @param label an optional user-visible name (e.g. the address); falls back to the kind's name.
 */
data class SavedPlace(
    val kind: PlaceKind,
    val latitude: Double,
    val longitude: Double,
    val label: String = "",
    val updatedAtMillis: Long = 0L,
) {
    val isValid: Boolean
        get() = latitude in -90.0..90.0 && longitude in -180.0..180.0 && updatedAtMillis >= 0
}

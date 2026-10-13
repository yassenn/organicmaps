package app.scarpirates.places

/**
 * Set / read / clear the user's Home and Work destinations. Pure logic over a [SavedPlaceStore]
 * with an injectable clock, so it is unit-testable without Android and never touches the network.
 */
class SavedPlaceManager @JvmOverloads constructor(
    private val store: SavedPlaceStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun get(kind: PlaceKind): SavedPlace? = store.load(kind)

    fun has(kind: PlaceKind): Boolean = store.load(kind) != null

    /**
     * Save [latitude],[longitude] as [kind].
     * @throws IllegalArgumentException when the coordinates are out of range.
     */
    @JvmOverloads
    fun set(kind: PlaceKind, latitude: Double, longitude: Double, label: String = ""): SavedPlace {
        val place = SavedPlace(kind, latitude, longitude, label, clock())
        require(place.isValid) { "Invalid coordinates for $kind: $latitude,$longitude" }
        store.save(place)
        return place
    }

    fun clear(kind: PlaceKind) = store.clear(kind)
}

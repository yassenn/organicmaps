package app.scarpirates.places

/** Persistence for [SavedPlace]s, keyed by [PlaceKind]. Interface keeps the manager unit-testable. */
interface SavedPlaceStore {
    /** @return the saved place of [kind], or `null`. */
    fun load(kind: PlaceKind): SavedPlace?

    fun save(place: SavedPlace)

    fun clear(kind: PlaceKind)
}

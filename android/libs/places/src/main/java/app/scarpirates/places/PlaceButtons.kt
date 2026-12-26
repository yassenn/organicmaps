package app.scarpirates.places

/**
 * What the Home, Work and Favourite map buttons do. A tap on a set place routes there at once; a
 * tap on an unset one opens its set-up. A long press changes or removes it (no Clear button).
 */
object PlaceButtons {
    enum class TapAction { ROUTE, SET_UP }

    /** A tap on a saved place in the search screen; FILL_ROUTE_SLOT while the route plan waits for a point. */
    enum class SearchCellAction { FILL_ROUTE_SLOT, ROUTE, SET_UP }

    enum class Option { SEARCH_ADDRESS, CURRENT_LOCATION, PICK_ON_MAP, REMOVE }

    private const val MAX_LABEL = 40

    @JvmStatic
    fun onTap(place: SavedPlace?): TapAction = if (place != null) TapAction.ROUTE else TapAction.SET_UP

    /** An unset place cannot fill a route slot: it opens its set-up, as it does outside route planning. */
    @JvmStatic
    fun onSearchCellTap(place: SavedPlace?, isWaitingRoutePoint: Boolean): SearchCellAction = when {
        place == null -> SearchCellAction.SET_UP
        isWaitingRoutePoint -> SearchCellAction.FILL_ROUTE_SLOT
        else -> SearchCellAction.ROUTE
    }

    /** Choices in the set-up (unset) or long-press (set) sheet, in display order. */
    @JvmStatic
    fun options(place: SavedPlace?): List<Option> {
        val choices = listOf(Option.SEARCH_ADDRESS, Option.CURRENT_LOCATION, Option.PICK_ON_MAP)
        return if (place != null) choices + Option.REMOVE else choices
    }

    /** Name of the route's destination: the saved label (an address or a place name) if any. */
    @JvmStatic
    fun routeTitle(place: SavedPlace, buttonName: String): String = place.label.trim().ifEmpty { buttonName }

    /** A label short enough for the route card. */
    @JvmStatic
    fun shortLabel(name: String): String = name.trim().take(MAX_LABEL)

    /** How long "Search an address" / "Pick on map" waits for the driver's choice. */
    private const val PICK_WINDOW_MILLIS = 3 * 60 * 1000L

    /** Whether the next chosen place should still become the pending place (a clock going back cancels). */
    @JvmStatic
    fun pickStillPending(armedAtMillis: Long, nowMillis: Long): Boolean =
        nowMillis >= armedAtMillis && nowMillis - armedAtMillis < PICK_WINDOW_MILLIS

    /** The place whose set-up was open, from its saved name (null if none or unknown). */
    @JvmStatic
    fun kindFromSaved(name: String?): PlaceKind? = PlaceKind.entries.firstOrNull { it.name == name }
}

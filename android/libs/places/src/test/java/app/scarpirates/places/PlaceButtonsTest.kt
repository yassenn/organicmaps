package app.scarpirates.places

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceButtonsTest {
    private fun place(kind: PlaceKind, label: String = "") = SavedPlace(kind, 41.39, 2.17, label, 1L)

    @Test
    fun `a set place routes on one tap`() {
        for (kind in PlaceKind.entries)
            assertEquals(PlaceButtons.TapAction.ROUTE, PlaceButtons.onTap(place(kind)))
    }

    @Test
    fun `an unset place opens the set-up on tap`() {
        assertEquals(PlaceButtons.TapAction.SET_UP, PlaceButtons.onTap(null))
    }

    @Test
    fun `a set place fills the route slot only while the plan waits for one`() {
        for (kind in PlaceKind.entries) {
            assertEquals(PlaceButtons.SearchCellAction.FILL_ROUTE_SLOT, PlaceButtons.onSearchCellTap(place(kind), true))
            assertEquals(PlaceButtons.SearchCellAction.ROUTE, PlaceButtons.onSearchCellTap(place(kind), false))
        }
    }

    @Test
    fun `an unset place opens the set-up from the search screen, planning or not`() {
        assertEquals(PlaceButtons.SearchCellAction.SET_UP, PlaceButtons.onSearchCellTap(null, true))
        assertEquals(PlaceButtons.SearchCellAction.SET_UP, PlaceButtons.onSearchCellTap(null, false))
    }

    @Test
    fun `set-up offers an address search, the current location and a map pick, never remove`() {
        assertEquals(
            listOf(PlaceButtons.Option.SEARCH_ADDRESS, PlaceButtons.Option.CURRENT_LOCATION, PlaceButtons.Option.PICK_ON_MAP),
            PlaceButtons.options(null),
        )
    }

    @Test
    fun `long press on a set place can also remove it`() {
        assertEquals(
            listOf(
                PlaceButtons.Option.SEARCH_ADDRESS, PlaceButtons.Option.CURRENT_LOCATION,
                PlaceButtons.Option.PICK_ON_MAP, PlaceButtons.Option.REMOVE,
            ),
            PlaceButtons.options(place(PlaceKind.WORK)),
        )
    }

    @Test
    fun `the route is titled with the saved label, else the button name`() {
        assertEquals("Casa Batllo", PlaceButtons.routeTitle(place(PlaceKind.FAVOURITE, "Casa Batllo"), "Favourite"))
        assertEquals("Home", PlaceButtons.routeTitle(place(PlaceKind.HOME, "  "), "Home"))
    }

    @Test
    fun `labels are kept short`() {
        assertEquals(40, PlaceButtons.shortLabel("x".repeat(80)).length)
        assertEquals("Gym", PlaceButtons.shortLabel("  Gym "))
    }

    @Test
    fun `a pending address pick lapses after a few minutes`() {
        assertEquals(true, PlaceButtons.pickStillPending(armedAtMillis = 1_000L, nowMillis = 1_000L + 179_000L))
        assertEquals(false, PlaceButtons.pickStillPending(armedAtMillis = 1_000L, nowMillis = 1_000L + 181_000L))
        assertEquals(false, PlaceButtons.pickStillPending(armedAtMillis = 5_000L, nowMillis = 1_000L))
    }

    @Test
    fun `the open set-up survives the screen being recreated`() {
        for (kind in PlaceKind.entries)
            assertEquals(kind, PlaceButtons.kindFromSaved(kind.name))
        assertEquals(null, PlaceButtons.kindFromSaved(null))
        assertEquals(null, PlaceButtons.kindFromSaved("GARAGE"))
    }
}

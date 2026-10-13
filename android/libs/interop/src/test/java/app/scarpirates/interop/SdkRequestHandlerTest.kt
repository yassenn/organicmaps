package app.scarpirates.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdkRequestHandlerTest {
    /** Records the URLs the handler hands to the launcher so each capability is asserted end-to-end. */
    private val launched = mutableListOf<String>()
    private val handler = SdkRequestHandler { url -> launched.add(url) }

    // --- open a route (origin/destination) ----------------------------------------------------

    @Test
    fun `openRoute builds a route url with the explicit origin and destination`() {
        val status = handler.openRoute(48.8584, 2.2945, 48.8606, 2.3376, "Louvre")

        assertEquals(SdkContract.STATUS_OK, status)
        assertEquals(
            "om://route?sll=48.8584,2.2945&saddr=&dll=48.8606,2.3376&daddr=Louvre&type=vehicle",
            launched.single(),
        )
    }

    @Test
    fun `openRoute from current location uses the 0,0 start sentinel`() {
        val status = handler.openRouteFromCurrentLocation(48.8606, 2.3376, "Louvre")

        assertEquals(SdkContract.STATUS_OK, status)
        assertEquals(
            "om://route?sll=0,0&saddr=&dll=48.8606,2.3376&daddr=Louvre&type=vehicle",
            launched.single(),
        )
    }

    @Test
    fun `openRoute encodes the destination name and tolerates a missing name`() {
        assertEquals(SdkContract.STATUS_OK, handler.openRoute(0.0, 0.0, 1.0, 2.0, "Café & Bar"))
        assertEquals(
            "om://route?sll=0.0,0.0&saddr=&dll=1.0,2.0&daddr=Caf%C3%A9%20%26%20Bar&type=vehicle",
            launched.single(),
        )

        launched.clear()
        assertEquals(SdkContract.STATUS_OK, handler.openRoute(0.0, 0.0, 1.0, 2.0, null))
        assertEquals("om://route?sll=0.0,0.0&saddr=&dll=1.0,2.0&daddr=&type=vehicle", launched.single())
    }

    @Test
    fun `openRoute rejects out-of-range coordinates without launching`() {
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.openRoute(91.0, 0.0, 1.0, 2.0, "x"))
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.openRoute(0.0, 0.0, 1.0, 181.0, "x"))
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.openRouteFromCurrentLocation(1.0, 181.0, "x"))
        assertEquals(emptyList<String>(), launched)
    }

    // --- run a search -------------------------------------------------------------------------

    @Test
    fun `search builds a search url`() {
        val status = handler.search("coffee near me")

        assertEquals(SdkContract.STATUS_OK, status)
        assertEquals("om://search?query=coffee%20near%20me", launched.single())
    }

    @Test
    fun `search trims the query and rejects blank input`() {
        assertEquals(SdkContract.STATUS_OK, handler.search("  fuel  "))
        assertEquals("om://search?query=fuel", launched.single())

        launched.clear()
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.search(null))
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.search("   "))
        assertEquals(emptyList<String>(), launched)
    }

    // --- show a point -------------------------------------------------------------------------

    @Test
    fun `showPoint builds a map url with the default zoom`() {
        val status = handler.showPoint(48.8584, 2.2945, null)

        assertEquals(SdkContract.STATUS_OK, status)
        assertEquals("om://map?ll=48.8584,2.2945&z=16", launched.single())
    }

    @Test
    fun `showPoint keeps an optional name`() {
        assertEquals(SdkContract.STATUS_OK, handler.showPoint(48.8584, 2.2945, "Eiffel Tower"))
        assertEquals("om://map?ll=48.8584,2.2945&n=Eiffel%20Tower&z=16", launched.single())
    }

    @Test
    fun `showPoint rejects out-of-range coordinates without launching`() {
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.showPoint(100.0, 0.0, null))
        assertEquals(SdkContract.STATUS_INVALID_ARGUMENTS, handler.showPoint(Double.NaN, 0.0, null))
        assertEquals(emptyList<String>(), launched)
    }

    // --- url builder contract -----------------------------------------------------------------

    @Test
    fun `url builder rejects blank and malformed input`() {
        assertNull(SdkUrlBuilder.search(""))
        assertNull(SdkUrlBuilder.search(null))
        assertNull(SdkUrlBuilder.point(200.0, 0.0, null))
        assertNull(SdkUrlBuilder.routeFromCurrentLocation(0.0, 190.0, null))
    }

    @Test
    fun `api version is exposed for client negotiation`() {
        assertEquals(1, SdkContract.API_VERSION)
    }
}
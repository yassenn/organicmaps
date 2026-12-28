package app.scarpirates.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WazeInteropTest {
    @Test
    fun `waze search link normalizes to search api url`() {
        assertEquals("om://search?query=coffee", WazeInterop.normalize("waze://?q=coffee"))
    }

    @Test
    fun `waze point link normalizes to map api url with zoom`() {
        assertEquals(
            "om://map?ll=48.8584,2.2945&z=16",
            WazeInterop.normalize("waze://?ll=48.8584,2.2945"),
        )
    }

    @Test
    fun `waze point link with name keeps name`() {
        assertEquals(
            "om://map?ll=48.8584,2.2945&n=Eiffel%20Tower&z=16",
            WazeInterop.normalize("waze://?ll=48.8584,2.2945&n=Eiffel Tower"),
        )
    }

    @Test
    fun `waze navigate link normalizes to route api url`() {
        assertEquals(
            "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle",
            WazeInterop.normalize("waze://?ll=48.8584,2.2945&navigate=yes"),
        )
    }

    @Test
    fun `google navigation with coordinates routes`() {
        assertEquals(
            "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle",
            WazeInterop.normalize("google.navigation:q=48.8584,2.2945"),
        )
    }

    @Test
    fun `google navigation with address searches`() {
        assertEquals(
            "om://search?query=Eiffel%20Tower",
            WazeInterop.normalize("google.navigation:q=Eiffel Tower"),
        )
    }

    @Test
    fun `google maps daddr routes`() {
        assertEquals(
            "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle",
            WazeInterop.normalize("google.maps:?daddr=48.8584,2.2945"),
        )
    }

    @Test
    fun `waze web link normalizes to map api url`() {
        assertEquals(
            "om://map?ll=48.8584,2.2945&z=16",
            WazeInterop.normalize("https://www.waze.com/ul?ll=48.8584,2.2945"),
        )
    }

    @Test
    fun `foreign https host is not part of the surface`() {
        assertNull(WazeInterop.normalize("https://example.com/ul?ll=48.8584,2.2945"))
    }

    @Test
    fun `organic maps own schemes are left untouched`() {
        assertNull(WazeInterop.normalize("geo:48.8584,2.2945?q=coffee"))
        assertNull(WazeInterop.normalize("om://map?ll=48.8584,2.2945"))
        assertNull(WazeInterop.normalize("https://omaps.app/48.8584,2.2945"))
    }

    @Test
    fun `malformed coordinates are rejected`() {
        assertNull(WazeInterop.normalize("waze://?ll=not,coords"))
        assertNull(WazeInterop.normalize("waze://?ll=999,2.2945"))
        assertNull(WazeInterop.normalize("waze://?ll=48.8584"))
    }

    @Test
    fun `empty and null inputs are rejected`() {
        assertNull(WazeInterop.normalize(null))
        assertNull(WazeInterop.normalize(""))
        assertNull(WazeInterop.normalize("waze://"))
    }

    @Test
    fun `matrix examples all normalize to their declared result`() {
        for (entry in DeepLinkMatrix.entries) {
            assertEquals(entry.example, entry.normalized, WazeInterop.normalize(entry.example))
        }
    }

    @Test
    fun `route placeholder origin is detected so callers can resolve current position`() {
        assertTrue(WazeInterop.isPlaceholderOrigin(0.0, 0.0))
        assertFalse(WazeInterop.isPlaceholderOrigin(48.8584, 2.2945))
        assertFalse(WazeInterop.isPlaceholderOrigin(0.0, 2.2945))
        assertFalse(WazeInterop.isPlaceholderOrigin(48.8584, 0.0))
    }

    @Test
    fun `a broken percent sign in a link does not throw`() {
        assertEquals("om://search?query=100%25", WazeInterop.normalize("waze://?q=100%"))
        assertEquals("om://search?query=a%25zzb", WazeInterop.normalize("google.navigation:q=a%zzb"))
        assertEquals("om://map?ll=48.8584,2.2945&z=16", WazeInterop.normalize("https://waze.com/ul?ll=48.8584%2C2.2945&x=%"))
    }
}

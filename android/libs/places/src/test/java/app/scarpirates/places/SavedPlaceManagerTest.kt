package app.scarpirates.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPlaceManagerTest {
    private class InMemoryStore : SavedPlaceStore {
        val places = mutableMapOf<PlaceKind, SavedPlace>()
        override fun load(kind: PlaceKind): SavedPlace? = places[kind]
        override fun save(place: SavedPlace) { places[place.kind] = place }
        override fun clear(kind: PlaceKind) { places.remove(kind) }
    }

    private var now = 1_000_000L
    private fun manager(store: SavedPlaceStore) = SavedPlaceManager(store) { now }

    @Test
    fun `nothing is saved initially`() {
        val m = manager(InMemoryStore())
        assertNull(m.get(PlaceKind.HOME))
        assertNull(m.get(PlaceKind.WORK))
        assertFalse(m.has(PlaceKind.HOME))
    }

    @Test
    fun `set stores the place with the current time`() {
        val store = InMemoryStore()
        val home = manager(store).set(PlaceKind.HOME, 48.8584, 2.2945, "12 Rue X")

        assertEquals(PlaceKind.HOME, home.kind)
        assertEquals(48.8584, home.latitude, 0.0)
        assertEquals("12 Rue X", home.label)
        assertEquals(now, home.updatedAtMillis)
        assertEquals(home, store.load(PlaceKind.HOME))
    }

    @Test
    fun `home and work are stored independently`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.set(PlaceKind.HOME, 1.0, 2.0)
        m.set(PlaceKind.WORK, 3.0, 4.0)

        assertEquals(1.0, m.get(PlaceKind.HOME)!!.latitude, 0.0)
        assertEquals(3.0, m.get(PlaceKind.WORK)!!.latitude, 0.0)

        m.clear(PlaceKind.HOME)
        assertNull(m.get(PlaceKind.HOME))
        assertTrue(m.has(PlaceKind.WORK))
    }

    @Test
    fun `set overwrites the previous value`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.set(PlaceKind.WORK, 1.0, 2.0)
        now = 2_000_000L
        val second = m.set(PlaceKind.WORK, 5.0, 6.0)
        assertEquals(second, m.get(PlaceKind.WORK))
        assertEquals(2_000_000L, m.get(PlaceKind.WORK)!!.updatedAtMillis)
    }

    @Test
    fun `set rejects out-of-range coordinates`() {
        val m = manager(InMemoryStore())
        assertThrows(IllegalArgumentException::class.java) { m.set(PlaceKind.HOME, 91.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { m.set(PlaceKind.WORK, 0.0, -181.0) }
        assertNull(m.get(PlaceKind.HOME))
    }

    @Test
    fun `place validity checks coordinate ranges`() {
        assertTrue(SavedPlace(PlaceKind.HOME, 0.0, 0.0, "", 1L).isValid)
        assertFalse(SavedPlace(PlaceKind.HOME, 120.0, 0.0, "", 1L).isValid)
        assertFalse(SavedPlace(PlaceKind.WORK, 0.0, 200.0, "", 1L).isValid)
    }

    @Test
    fun `the favourite is a third place, kept apart from home and work`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.set(PlaceKind.HOME, 41.38, 2.17)
        m.set(PlaceKind.FAVOURITE, 41.40, 2.15, "Gym")

        assertEquals("Gym", m.get(PlaceKind.FAVOURITE)?.label)
        assertNull(m.get(PlaceKind.WORK))
        m.clear(PlaceKind.FAVOURITE)
        assertNull(m.get(PlaceKind.FAVOURITE))
        assertTrue(m.has(PlaceKind.HOME))
    }
}

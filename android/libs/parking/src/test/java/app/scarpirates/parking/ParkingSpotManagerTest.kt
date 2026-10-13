package app.scarpirates.parking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkingSpotManagerTest {
    private class InMemoryStore : ParkingSpotStore {
        var spot: ParkingSpot? = null
        override fun load(): ParkingSpot? = spot
        override fun save(spot: ParkingSpot) { this.spot = spot }
        override fun clear() { spot = null }
    }

    private var now = 1_000_000L
    private fun manager(store: ParkingSpotStore) = ParkingSpotManager(store) { now }

    @Test
    fun `current is null when nothing is remembered`() {
        assertNull(manager(InMemoryStore()).current())
    }

    @Test
    fun `remember stores the spot with the current time`() {
        val store = InMemoryStore()
        val spot = manager(store).remember(48.8584, 2.2945, "Level 3")

        assertEquals(48.8584, spot.latitude, 0.0)
        assertEquals(2.2945, spot.longitude, 0.0)
        assertEquals(now, spot.savedAtMillis)
        assertEquals("Level 3", spot.note)
        assertEquals(spot, store.load())
    }

    @Test
    fun `clear forgets the spot`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.remember(1.0, 2.0)
        m.clear()
        assertNull(m.current())
    }

    @Test
    fun `remember overwrites the previous spot`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.remember(1.0, 2.0)
        now = 2_000_000L
        val second = m.remember(3.0, 4.0)
        assertEquals(second, m.current())
        assertEquals(3.0, m.current()!!.latitude, 0.0)
    }

    @Test
    fun `remember rejects out-of-range coordinates`() {
        val m = manager(InMemoryStore())
        assertThrows(IllegalArgumentException::class.java) { m.remember(91.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { m.remember(0.0, 181.0) }
        assertNull(m.current())
    }

    @Test
    fun `staleness is measured from the save time`() {
        val store = InMemoryStore()
        val m = manager(store)
        val spot = m.remember(1.0, 2.0)

        assertFalse(m.isStale(spot))
        now += ParkingSpotManager.DEFAULT_STALE_AFTER_MILLIS + 1
        assertTrue(m.isStale(spot))
    }

    @Test
    fun `age clamps negative clock skew to zero`() {
        val store = InMemoryStore()
        val m = manager(store)
        val spot = m.remember(1.0, 2.0)
        now -= 5_000L
        assertEquals(0L, m.ageMillis(spot))
    }

    @Test
    fun `spot validity checks coordinate ranges`() {
        assertTrue(ParkingSpot(0.0, 0.0, 1L).isValid)
        assertFalse(ParkingSpot(120.0, 0.0, 1L).isValid)
        assertFalse(ParkingSpot(0.0, -200.0, 1L).isValid)
    }
}

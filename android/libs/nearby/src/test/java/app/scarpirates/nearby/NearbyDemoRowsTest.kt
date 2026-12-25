package app.scarpirates.nearby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDemoRowsTest {
    /** Every id the removed sample file held: 3 cities, 5 fuel and 7 SOS rows each. */
    private val demoIds: List<String> = listOf("madrid", "barcelona", "zaragoza").flatMap { city ->
        (0..4).map { "osm-$city-fuel-$it" } + (0..6).map { "osm-$city-sos-$it" }
    }

    @Test
    fun everySampleRowIsRecognised() {
        assertEquals(36, demoIds.size)
        assertTrue(demoIds.all { NearbyDemoRows.isDemoId(it) })
    }

    @Test
    fun realIdsAreKept() {
        val real = listOf("osm-node-900000000", "node/4311815199", "osm-way-12345", "es:12345", "map:36.13000,-5.45000", "", "osm-fuel-1")
        assertTrue(real.none { NearbyDemoRows.isDemoId(it) })
        assertFalse(NearbyDemoRows.isDemoId(null))
    }

    @Test
    fun onlySampleRowsAreDeletedFromAMixedStore() {
        val stored = demoIds + listOf("osm-node-1", "node/2")
        assertEquals(demoIds, NearbyDemoRows.demoIds(stored))
        assertEquals(listOf("osm-node-1", "node/2"), stored - NearbyDemoRows.demoIds(stored).toSet())
    }
}

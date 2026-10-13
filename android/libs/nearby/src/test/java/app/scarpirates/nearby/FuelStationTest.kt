package app.scarpirates.nearby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelStationTest {
    private fun station(prices: Map<String, Double>? = null) =
        FuelStation(id = "s1", name = "Station", lat = 40.0, lon = -3.0, pricesRaw = prices)

    @Test
    fun mapsKnownGradesOnly() {
        val s = station(mapOf("diesel" to 1.5, "euro95" to 1.6, "rocket_fuel" to 9.9))
        assertEquals(2, s.prices.size)
        assertEquals(1.5, s.priceFor(FuelType.DIESEL)!!, 1e-9)
        assertEquals(1.6, s.priceFor(FuelType.EURO95)!!, 1e-9)
        // An unknown future grade is ignored, not fatal.
        assertNull(s.priceFor(FuelType.LPG))
    }

    @Test
    fun cheapestIsLowestPricedGrade() {
        val s = station(mapOf("diesel" to 1.7, "euro95" to 1.6, "lpg" to 0.99))
        assertEquals(FuelType.LPG, s.cheapest!!.key)
    }

    @Test
    fun noPricesMeansNoCheapest() {
        assertNull(station().cheapest)
        assertTrue(station().prices.isEmpty())
    }

    @Test
    fun validityRequiresIdNameAndInRangeCoords() {
        assertTrue(station().isValid)
        assertTrue(!station().copy(id = "").isValid)
        assertTrue(!station().copy(name = " ").isValid)
        assertTrue(!station().copy(lat = 91.0).isValid)
        assertTrue(!station().copy(lon = -181.0).isValid)
    }
}

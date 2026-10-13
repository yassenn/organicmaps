package app.scarpirates.nearby

import org.junit.Assert.assertEquals
import org.junit.Test

class NearbySearchTest {
    private val madrid = 40.4168 to -3.7038

    private fun fuel(id: String, lat: Double, lon: Double, prices: Map<String, Double>? = null) =
        FuelStation(id = id, name = id, lat = lat, lon = lon, pricesRaw = prices)

    @Test
    fun sortsByDistance() {
        val near = fuel("near", madrid.first + 0.001, madrid.second)
        val far = fuel("far", madrid.first + 0.05, madrid.second)
        val rows = NearbySearch.fuelNearby(listOf(far, near), madrid.first, madrid.second, 25_000.0)
        assertEquals(listOf("near", "far"), rows.map { it.station.id })
    }

    @Test
    fun filtersByRadius() {
        val inside = fuel("in", madrid.first + 0.001, madrid.second)
        val outside = fuel("out", madrid.first + 0.5, madrid.second)
        val rows = NearbySearch.fuelNearby(listOf(inside, outside), madrid.first, madrid.second, 2_000.0)
        assertEquals(listOf("in"), rows.map { it.station.id })
    }

    @Test
    fun priceSortKeepsUnpricedLast() {
        val cheap = fuel("cheap", madrid.first + 0.02, madrid.second, mapOf("euro95" to 1.40))
        val pricey = fuel("pricey", madrid.first + 0.01, madrid.second, mapOf("euro95" to 1.70))
        val unknown = fuel("unknown", madrid.first + 0.001, madrid.second)
        val rows = NearbySearch.fuelNearby(
            listOf(pricey, unknown, cheap), madrid.first, madrid.second, 25_000.0, FuelSort.PRICE,
        )
        // Priced first (cheapest → dearest), then the station with no price.
        assertEquals(listOf("cheap", "pricey", "unknown"), rows.map { it.station.id })
    }

    @Test
    fun invalidAndOutOfRangeAreDropped() {
        val bad = fuel("bad", 999.0, 0.0)
        val ok = fuel("ok", madrid.first, madrid.second)
        val rows = NearbySearch.fuelNearby(listOf(bad, ok), madrid.first, madrid.second, 25_000.0)
        assertEquals(listOf("ok"), rows.map { it.station.id })
    }

    @Test
    fun sosIsNearestFirst() {
        val p1 = SosProvider("a", "a", madrid.first + 0.03, madrid.second, SosCategory.POLICE)
        val p2 = SosProvider("b", "b", madrid.first + 0.001, madrid.second, SosCategory.HOSPITAL)
        val rows = NearbySearch.sosNearby(listOf(p1, p2), madrid.first, madrid.second, 10_000.0)
        assertEquals(listOf("b", "a"), rows.map { it.provider.id })
    }

    @Test
    fun nonFiniteOriginYieldsEmpty() {
        val ok = fuel("ok", madrid.first, madrid.second)
        assertEquals(0, NearbySearch.fuelNearby(listOf(ok), Double.NaN, madrid.second, 25_000.0).size)
    }
}

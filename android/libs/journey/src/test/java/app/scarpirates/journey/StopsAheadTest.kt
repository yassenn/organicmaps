package app.scarpirates.journey

import app.organicmaps.sdk.scar.OfflinePois
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopsAheadTest {
    private val route = eastward(100)

    /** The right side of a road to the east is south. */
    private fun place(kind: Int, lon: Double, southM: Double, name: String = "") =
        MapPlace(kind, -southM / 111_320.0, lon, name)

    private fun group(vararg places: MapPlace, current: Double = 0.0, isLeftHand: Boolean = false) =
        StopsAhead.group(places.toList(), route, current, StopsAhead.AHEAD_M, isLeftHand)

    @Test
    fun aServiceAreaIsOneStopWithAllItHas() {
        val stops = group(
            place(OfflinePois.KIND_FUEL, 0.101, 90.0, "Repsol"),
            place(OfflinePois.KIND_MOTORWAY_SERVICES, 0.1, 100.0, "Area de Montseny"),
            place(OfflinePois.KIND_CAFE, 0.1005, 110.0),
            place(OfflinePois.KIND_RESTAURANT, 0.099, 230.0),
        )
        val stop = stops.single()
        assertEquals("Area de Montseny", stop.name)
        assertEquals(setOf(Service.FUEL, Service.RESTAURANT, Service.CAFE), stop.services)
        assertTrue(stop.isServiceArea)
        assertFalse(stop.isOtherSide)
        assertEquals(10 * HUNDREDTH_M, stop.alongM, 1.0)
    }

    @Test
    fun theAreaOfTheOtherCarriagewayIsLeftOutWithItsFuel() {
        val here = place(OfflinePois.KIND_MOTORWAY_SERVICES, 0.1, 100.0, "South")
        val there = place(OfflinePois.KIND_MOTORWAY_SERVICES, 0.1, -100.0, "North")
        val fuel = place(OfflinePois.KIND_FUEL, 0.1, -110.0)
        assertEquals(listOf("South"), group(here, there, fuel).map { it.name })
        assertTrue(group(here, there, fuel).single().services.isEmpty())
        // On the left in Great Britain.
        assertEquals(listOf("North"), group(here, there, fuel, isLeftHand = true).map { it.name })
    }

    @Test
    fun aFuelStationAcrossTheRoadSaysSo() {
        assertTrue(group(place(OfflinePois.KIND_FUEL, 0.1, -40.0)).single().isOtherSide)
        assertFalse(group(place(OfflinePois.KIND_FUEL, 0.1, 40.0)).single().isOtherSide)
    }

    @Test
    fun whatIsFarOffOrBehindIsNoStop() {
        assertTrue(group(place(OfflinePois.KIND_CAFE, 0.1, 150.0)).isEmpty())
        assertTrue(group(place(OfflinePois.KIND_FUEL, 0.1, 250.0)).isEmpty())
        assertTrue(group(place(OfflinePois.KIND_FUEL, 0.1, 50.0), current = 11_200.0).isEmpty())
        assertTrue(group(place(OfflinePois.KIND_FUEL, 0.6, 50.0)).isEmpty())
    }

    @Test
    fun theFuelOfAnAreaJustPassedIsNotAheadOfIt() {
        val area = place(OfflinePois.KIND_MOTORWAY_SERVICES, 0.1, 100.0, "Passed")
        val fuel = place(OfflinePois.KIND_FUEL, 0.101, 100.0)
        assertTrue(group(area, fuel, current = 10.05 * HUNDREDTH_M).isEmpty())
    }

    @Test
    fun theCafeOfAFuelStationComesWithIt() {
        val stops = group(
            place(OfflinePois.KIND_CAFE, 0.2002, 60.0, "Bar"),
            place(OfflinePois.KIND_FUEL, 0.2, 50.0, "Cepsa"),
            place(OfflinePois.KIND_RESTAURANT, 0.3, 50.0, "A"),
            place(OfflinePois.KIND_RESTAURANT, 0.3001, 50.0, "B"),
        )
        assertEquals(listOf("Cepsa", "A", "B"), stops.map { it.name })
        assertEquals(setOf(Service.FUEL, Service.CAFE), stops[0].services)
    }

    @Test
    fun filters() {
        val rest = group(place(OfflinePois.KIND_REST_AREA, 0.1, 50.0)).single()
        assertTrue(rest.matches(StopFilter.ALL))
        assertTrue(rest.matches(StopFilter.PARKING))
        assertFalse(rest.matches(StopFilter.FUEL))
        assertTrue(group(place(OfflinePois.KIND_CHARGING, 0.1, 50.0)).single().matches(StopFilter.FUEL))
    }

    @Test
    fun readsWhatTheEngineSends() {
        val places = StopsAhead.parse(
            arrayOf(
                "fuel", "1.5", "2.5", "", "", "", "Repsol", "closed",
                "unknown", "1", "2", "x", "", "", "", "open",
                "services", "bad", "2", "x", "", "", "", "open",
                "rest_area", "3", "4", " Rest ", "", "", "", "unknown",
            ),
        )
        assertEquals(
            listOf(
                MapPlace(OfflinePois.KIND_FUEL, 1.5, 2.5, "Repsol", isClosedNow = true),
                MapPlace(OfflinePois.KIND_REST_AREA, 3.0, 4.0, "Rest"),
            ),
            places,
        )
        assertTrue(StopsAhead.parse(emptyArray()).isEmpty())
    }

    @Test
    fun sideOfTheRoadByCountry() {
        assertTrue(StopsAhead.isLeftHandTraffic("UK_England_Kent"))
        assertFalse(StopsAhead.isLeftHandTraffic("Spain_Catalonia_Provincia de Girona"))
        assertFalse(StopsAhead.isLeftHandTraffic(null))
    }

    @Test
    fun knowsEveryWordOfTheEngine() {
        // kKinds in OfflinePoisJni.cpp, in the order of the bits of OfflinePois.KIND_*.
        val words = listOf(
            "fuel", "hospital", "clinic", "pharmacy", "police", "parking", "charging_station", "restaurant", "fast_food",
            "cafe", "services", "rest_area",
        )
        val wanted = Service.entries.map { it.kind } +
            listOf(app.organicmaps.sdk.scar.OfflinePois.KIND_MOTORWAY_SERVICES, app.organicmaps.sdk.scar.OfflinePois.KIND_REST_AREA)
        for ((bit, word) in words.withIndex()) {
            val kinds = StopsAhead.parse(arrayOf(word, "41.0", "2.0", "", "", "", "", "unknown")).map { it.kind }
            assertEquals(word, listOf(1 shl bit).filter { it in wanted }, kinds)
        }
    }
}

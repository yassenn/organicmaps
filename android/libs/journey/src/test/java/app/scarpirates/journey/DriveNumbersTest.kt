package app.scarpirates.journey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveNumbersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun mark(km: Double, priority: Int = 1, what: String = "$km") = BarMark(km * 1000, priority, what)

    @Test
    fun theBarShowsTheNextStretchOrTheWholeRoute() {
        val marks = listOf(mark(5.0), mark(15.0), mark(40.0), mark(0.5))
        val near = RouteBar.layOut(marks, currentM = 1_000.0, lengthM = 101_000.0, isWhole = false, minGap = 0.05f)
        assertEquals(listOf("5.0", "15.0"), near.marks.map { it.second.what })
        assertEquals(0.2f, near.marks[0].first, 1e-4f)
        assertFalse(near.hasEnd)

        val whole = RouteBar.layOut(marks, currentM = 1_000.0, lengthM = 101_000.0, isWhole = true, minGap = 0.05f)
        assertEquals(listOf("5.0", "40.0"), whole.marks.map { it.second.what }.minus("15.0"))
        assertTrue(whole.hasEnd)
        assertEquals(100_000.0, whole.shownM, 0.0)
    }

    @Test
    fun onTheBarTheMoreImportantOneStays() {
        val view = RouteBar.layOut(
            listOf(mark(10.0, 1, "roadworks"), mark(10.4, 3, "radar"), mark(12.0, 1, "jam")),
            currentM = 0.0, lengthM = 50_000.0, isWhole = false, minGap = 0.05f,
        )
        assertEquals(listOf("radar", "jam"), view.marks.map { it.second.what })
    }

    @Test
    fun theEndOfTheRouteOnTheBar() {
        val view = RouteBar.layOut(listOf(mark(10.0)), currentM = 9_990.0, lengthM = 10_000.0, isWhole = false, minGap = 0.05f)
        assertTrue(view.hasEnd)
        assertEquals(1_000.0, view.shownM, 0.0)
    }

    @Test
    fun aBorderNeedsTwoLooks() {
        val watch = BorderWatch(null)
        assertNull(watch.onRegion("Spain_Andalusia_Cadiz"))
        assertNull(watch.onRegion("Morocco_Western"))
        assertNull(watch.onRegion("Spain_Andalusia_Cadiz"))
        assertNull(watch.onRegion("Morocco_Western"))
        assertNull(watch.onRegion(null))
        assertEquals("Morocco", watch.onRegion("Morocco_Rabat"))
        assertNull(watch.onRegion("Morocco_Rabat"))
        assertEquals("Morocco", watch.current)
    }

    @Test
    fun rules() {
        assertEquals(SpeedRules(60, 100, 120), CountryRules.of("Morocco"))
        assertEquals(SpeedRules(null, 90, 120), CountryRules.of(CountryRules.countryOf("Spain_Catalonia_X")!!))
        assertNull(CountryRules.of("Belgium"))
    }

    @Test
    fun aTripAddsUp() {
        val meter = TripMeter(1_000)
        var lon = 0.0
        var ms = 0L
        fun drive(seconds: Int, mps: Double) = repeat(seconds) {
            ms += 1000
            lon += mps / 111_320.0
            meter.onFix(ms, 0.0, lon, mps, 5.0)
        }
        drive(61, 20.0)
        drive(30, 0.0)
        drive(20, 30.0)
        // A bad fix and a jump by 50 km are no part of the drive.
        meter.onFix(ms + 500, 0.0, 9.0, 20.0, 200.0)
        ms += 1000
        meter.onFix(ms, 0.0, lon + 0.5, 20.0, 5.0)

        val trip = meter.finish()!!
        assertEquals(1200.0 + 600.0, trip.distanceM, 5.0)
        assertEquals(80.0, trip.movingS, 0.1)
        assertEquals(30.0, trip.stoppedS, 0.1)
        assertEquals(30.0, trip.maxMps, 0.1)
        assertEquals(22.5, trip.averageMps, 0.2)
    }

    @Test
    fun aShortTripIsNotKept() {
        val meter = TripMeter(0)
        assertNull(meter.finish())
        meter.onFix(1000, 0.0, 0.0, 10.0, 5.0)
        meter.onFix(11_000, 0.0, 100 / 111_320.0, 10.0, 5.0)
        assertNull(meter.finish())
    }

    @Test
    fun aDriveCutOffIsNotLostAndCountsOnce() {
        val file = TripFile(folder.root.resolve("trips.txt"))
        assertNull(file.readCurrent())
        val trip = Trip(7, 5000.0, 300.0, 20.0, 30.0)
        file.saveCurrent(trip)
        assertTrue(file.read().isEmpty())
        assertEquals(trip, file.readCurrent()!!.first)

        assertEquals(listOf(trip), file.add(trip))
        assertNull(file.readCurrent())
        // It went on after the app was opened again.
        val meter = TripMeter(trip)
        meter.onFix(1000, 0.0, 0.0, 20.0, 5.0)
        meter.onFix(11_000, 0.0, 200 / 111_320.0, 20.0, 5.0)
        val whole = meter.finish()!!
        assertEquals(5200.0, whole.distanceM, 1.0)
        assertEquals(310.0, whole.movingS, 0.1)
        assertEquals(listOf(whole), file.add(whole))
        file.saveCurrent(trip)
        file.delete()
        assertNull(file.readCurrent())
    }

    @Test
    fun theTripFileKeepsTheNewestAndSurvivesDamage() {
        val path = folder.root.resolve("trips.txt")
        val file = TripFile(path)
        assertTrue(file.read().isEmpty())
        val trip = Trip(1, 1234.5, 60.0, 5.0, 33.3)
        file.add(trip)
        assertEquals(listOf(trip.copy(startUtcMs = 2), trip), file.add(trip.copy(startUtcMs = 2)))
        path.appendText("\n1 x y\n1 3 NaN 1 1 1\nold")
        assertEquals(listOf(2L, 1L), TripFile(path).read().map { it.startUtcMs })
        repeat(TripFile.MAX_TRIPS + 5) { file.add(trip.copy(startUtcMs = 100L + it)) }
        assertEquals(TripFile.MAX_TRIPS, file.read().size)
        assertEquals(100L + TripFile.MAX_TRIPS + 4, file.read().first().startUtcMs)
        file.delete()
        assertTrue(file.read().isEmpty())
    }
}

package app.scarpirates.journey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** At the equator a hundredth of a degree is 1,113.2 m in every direction. */
internal const val HUNDREDTH_M = 1113.2

/** Goes east along the equator with a point every hundredth of a degree. */
internal fun eastward(hundredths: Int) = RouteLine(DoubleArray(2 * (hundredths + 1)) { if (it % 2 == 0) 0.0 else it / 2 * 0.01 })

class RouteLineTest {
    @Test
    fun findsThePlaceAndItsSide() {
        val route = eastward(300)
        assertEquals(300 * HUNDREDTH_M, route.lengthM, 1.0)

        val north = route.project(0.001, 2.505, 500.0)!!
        assertEquals(250.5 * HUNDREDTH_M, north.alongM, 1.0)
        assertEquals(HUNDREDTH_M / 10, north.offsetM, 0.5)
        assertTrue(north.isLeft)
        assertFalse(route.project(-0.001, 2.505, 500.0)!!.isLeft)
    }

    @Test
    fun ignoresWhatIsFarOrOutsideTheStretch() {
        val route = eastward(300)
        assertNull(route.project(0.01, 1.0, 500.0))
        assertNull(route.project(0.0, 3.1, 500.0))
        assertNull(route.project(0.0, 1.0, 500.0, fromM = 101 * HUNDREDTH_M))
        assertNull(route.project(0.0, 1.0, 500.0, toM = 99 * HUNDREDTH_M))
    }

    @Test
    fun comesBackAlongTheSameRoad() {
        val route = RouteLine(doubleArrayOf(0.0, 0.0, 0.0, 0.1, 0.0001, 0.1, 0.0001, 0.0))
        val back = route.project(0.0, 0.05, 100.0, fromM = 10 * HUNDREDTH_M)!!
        assertEquals(15 * HUNDREDTH_M, back.alongM, 20.0)
    }

    @Test
    fun boxesCoverTheStretch() {
        val boxes = eastward(100).boxes(10_000.0, 30_000.0, 5_000.0, 400.0)
        assertTrue(boxes.size in 4..5)
        assertTrue(boxes.first().minLon <= 10_000 / HUNDREDTH_M * 0.01)
        assertTrue(boxes.last().maxLon >= 30_000 / HUNDREDTH_M * 0.01)
        assertEquals(400 / 111_320.0, boxes.first().maxLat, 1e-6)
        for ((a, b) in boxes.zipWithNext()) assertTrue(a.maxLon >= b.minLon)
    }

    @Test
    fun emptyAndSinglePoint() {
        for (route in listOf(RouteLine(DoubleArray(0)), RouteLine(doubleArrayOf(1.0, 1.0)))) {
            assertEquals(0.0, route.lengthM, 0.0)
            assertNull(route.project(1.0, 1.0, 100.0))
            assertTrue(route.boxes(0.0, 1000.0, 100.0, 10.0).isEmpty())
        }
    }

    @Test
    fun aRoadDrivenThereAndBack() {
        // 10 km east and back on the same road.
        val east = 10_000 / 111_320.0
        val line = RouteLine(doubleArrayOf(0.0, 0.0, 0.0, east, 0.0, 0.0))
        val at = east * 0.3
        assertEquals(3000.0, line.project(0.0, at, 50.0)!!.alongM, 5.0)
        assertEquals(3000.0, line.projectCar(0.0, at, 50.0, null)!!.alongM, 5.0)
        assertEquals(3000.0, line.projectCar(0.0, at, 50.0, 17_300.0)!!.alongM, 5.0)
        assertEquals(17_000.0, line.projectCar(0.0, at, 50.0, 2_900.0)!!.alongM, 5.0)
        // A remaining distance of another route says nothing.
        assertEquals(3000.0, line.projectCar(0.0, at, 50.0, 90_000.0)!!.alongM, 5.0)
        assertEquals(listOf(3000, 17_000), line.projectAll(0.0, at, 50.0).map { Math.round(it.alongM).toInt() })
        assertEquals(emptyList<RouteLine.Place>(), line.projectAll(1.0, at, 50.0))
        // Near the turn, on the way back.
        assertEquals(11_000.0, line.projectCar(0.0, east * 0.9, 50.0, 9_000.0)!!.alongM, 5.0)
        // A mountain road that comes back 100 m further up.
        val up = 100 / 111_320.0
        val bends = RouteLine(doubleArrayOf(0.0, 0.0, 0.0, east, up, east, up, 0.0))
        assertEquals(listOf(3000), bends.projectAll(0.0, at, 200.0).map { Math.round(it.alongM).toInt() })
    }
}

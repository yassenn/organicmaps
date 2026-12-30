package app.scarpirates.drive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomDriveFitTest {
  private val start = LatLon(40.0, -3.0)
  private val stops = doubleArrayOf(40.1, -3.0, 40.1, -2.9, 40.0, -2.9)

  private fun fit(minutes: Int = 30) = RandomDriveFit(start, minutes, stops)

  @Test
  fun aLoopTwiceTooLongShrinksToHalf() {
    val next = fit().nextStops(stops, 3600)
    assertArrayEquals(doubleArrayOf(40.05, -3.0, 40.05, -2.95, 40.0, -2.95), next, 1e-9)
  }

  @Test
  fun aLoopTooShortGrowsButNotWithoutLimit() {
    assertArrayEquals(doubleArrayOf(40.2, -3.0, 40.2, -2.8, 40.0, -2.8), fit().nextStops(stops, 900), 1e-9)
    assertArrayEquals(doubleArrayOf(40.3, -3.0, 40.3, -2.7, 40.0, -2.7), fit().nextStops(stops, 60), 1e-9)
  }

  @Test
  fun aLoopNearTheTimeAskedForStays() {
    assertNull(fit().nextStops(stops, 1800))
    assertNull(fit().nextStops(stops, 1500))
    assertNull(fit().nextStops(stops, 2100))
    assertNull(fit().nextStops(stops, 0))
  }

  @Test
  fun itStopsAfterTwoTries() {
    val fit = fit()
    val first = fit.nextStops(stops, 3600)!!
    val second = fit.nextStops(first, 3600)!!
    assertNull(fit.nextStops(second, 3600))
  }

  @Test
  fun aRouteTheUserChangedIsLeftAlone() {
    assertNull(fit().nextStops(doubleArrayOf(40.1, -3.0), 3600))
    assertNull(fit().nextStops(stops.copyOf().also { it[0] = 40.2 }, 3600))
    val fit = fit()
    assertNotNull(fit.nextStops(stops, 3600))
    assertNull(fit.stopsBefore(stops.copyOf().also { it[0] = 40.2 }))
  }

  @Test
  fun theEndsOfTheLoopAreKnown() {
    assertTrue(fit().isAtStart(40.0 + 1e-6, -3.0))
    assertFalse(fit().isAtStart(40.01, -3.0))
    assertFalse(fit().isAtStart(40.0, -3.01))
  }

  @Test
  fun aTryThatFoundNoRouteGoesBack() {
    val fit = fit()
    assertNull(fit.stopsBefore(stops))
    val next = fit.nextStops(stops, 3600)!!
    assertArrayEquals(stops, fit.stopsBefore(next), 0.0)
  }
}

package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportPositionTest {
  @Test
  fun savedLocationWins() {
    assertArrayEquals(doubleArrayOf(40.3, -3.7), ReportPosition.pick(40.3, -3.7, 41.0, -4.0), 0.0)
  }

  @Test
  fun myPositionMarkIsTheFallback() {
    assertArrayEquals(doubleArrayOf(41.0, -4.0), ReportPosition.pick(null, null, 41.0, -4.0), 0.0)
  }

  @Test
  fun noPositionYetMeansNoReport() {
    assertNull(ReportPosition.pick(null, null, null, null))
  }

  @Test
  fun thePlaceWhereTheSheetWasOpenedCountsWhileItIsFresh() {
    val opened = doubleArrayOf(40.3, -3.7)
    assertArrayEquals(opened, ReportPosition.atOpening(opened, 99_000, 100_000, 115_000), 0.0)
    assertNull(ReportPosition.atOpening(opened, 40_000, 100_000, 115_000)) // an old fix
    assertNull(ReportPosition.atOpening(opened, null, 100_000, 115_000))
    assertNull(ReportPosition.atOpening(opened, 99_000, 100_000, 400_000)) // open for long
    assertNull(ReportPosition.atOpening(opened, 99_000, 100_000, 5_000)) // restarted since
    assertNull(ReportPosition.atOpening(null, 99_000, 100_000, 115_000))
  }
}

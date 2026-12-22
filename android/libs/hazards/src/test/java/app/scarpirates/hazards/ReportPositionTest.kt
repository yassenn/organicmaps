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
}

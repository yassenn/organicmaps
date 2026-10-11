package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardTimesTest {
  @Test
  fun lexicographicExpiryMatchesApiFormat() {
    // Fixed-width zero-padded UTC strings: string order == time order.
    assertTrue(HazardTimes.isExpired("2026-10-11T16:00:00Z", "2026-10-11T16:00:01Z"))
    assertTrue(HazardTimes.isExpired("2026-10-11T16:00:00Z", "2026-10-11T16:00:00Z"))
    assertFalse(HazardTimes.isExpired("2026-10-11T16:00:00Z", "2026-10-11T15:59:59Z"))
    // Day and year boundaries compare correctly too.
    assertTrue(HazardTimes.isExpired("2026-12-31T23:59:59Z", "2027-01-01T00:00:00Z"))
    assertFalse(HazardTimes.isExpired("2027-01-01T00:00:00Z", "2026-12-31T23:59:59Z"))
  }

  @Test
  fun nowUtcProducesApiFormat() {
    // 2026-10-11T18:00:00Z in epoch millis.
    val millis = HazardTimes.parseOrNull("2026-10-11T18:00:00Z")!!
    assertEquals("2026-10-11T18:00:00Z", HazardTimes.nowUtc(millis))
  }

  @Test
  fun parseRejectsWrongFormat() {
    assertNull(HazardTimes.parseOrNull("not-a-time"))
    assertNull(HazardTimes.parseOrNull("2026-10-11T18:00:00")) // missing Z
    assertNull(HazardTimes.parseOrNull("2026-13-01T00:00:00Z")) // month 13, lenient=false
  }
}

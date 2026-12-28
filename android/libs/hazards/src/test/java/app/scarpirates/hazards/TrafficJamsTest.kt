package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only jams known to be going on now make the arrival times longer. */
class TrafficJamsTest {
  private val dgt = DgtLiveFeed.SOURCE_DGT
  private val sct = DgtLiveFeed.SOURCE_SCT

  private fun jam(id: String, severity: String? = null, line: List<List<Double>>? = null, expiresAt: String? = null) =
    Hazard(
      id = id, type = HazardType.TRAFFIC_JAM, lat = 40.1, lon = -3.1, createdAt = "2026-12-28T00:00:00Z",
      expiresAt = expiresAt, severity = severity, line = line,
    )

  @Test
  fun jamsKeepTheirEndsAndSeverity() {
    val line = listOf(listOf(40.0, -3.0), listOf(40.2, -3.2))
    val result = TrafficJams.of(listOf(jam("$dgt-1", "heavy", line), jam("$dgt-2", "moderate")), setOf(dgt))
    assertArrayEquals(doubleArrayOf(40.0, -3.0, 40.2, -3.2, 40.1, -3.1, 40.1, -3.1), result.latlons, 0.0)
    assertArrayEquals(
      intArrayOf(HazardRouteHighlights.KIND_HEAVY_JAM, HazardRouteHighlights.KIND_MODERATE_JAM), result.kinds,
    )
  }

  @Test
  fun jamsOfAFeedNotReadLatelyAreLeftOut() {
    val jams = listOf(jam("$dgt-1"), jam("$sct-1"))
    assertEquals(1, TrafficJams.of(jams, setOf(sct)).kinds.size)
    assertEquals(0, TrafficJams.of(jams, emptySet()).kinds.size)
  }

  @Test
  fun otherJamsNeedAnEndTime() {
    val jams = listOf(jam("local-1", expiresAt = "2026-12-28T01:00:00Z"), jam("other-1"))
    assertEquals(1, TrafficJams.of(jams, emptySet()).kinds.size)
  }

  @Test
  fun otherHazardsAreNoJams() {
    val works = jam("$dgt-1").copy(type = HazardType.ROADWORKS)
    assertEquals(0, TrafficJams.of(listOf(works), setOf(dgt)).kinds.size)
  }

  @Test
  fun aFeedIsFreshForTwentyMinutes() {
    val now = 1_800_000_000_000L
    assertTrue(DgtLiveSync.isFresh(now, now))
    assertTrue(DgtLiveSync.isFresh(now - 19 * 60_000L, now))
    assertFalse(DgtLiveSync.isFresh(now - 21 * 60_000L, now))
    assertFalse("never read", DgtLiveSync.isFresh(0L, now))
    assertFalse("the clock went back", DgtLiveSync.isFresh(now + 60_000L, now))
  }
}

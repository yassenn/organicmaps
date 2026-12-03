package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test

class HazardReporterTest {
  private fun report(type: HazardType) = QueuedReport(
    clientId = "abc", type = type, lat = 41.4, lon = 2.1, timestamp = "2026-11-19T10:00:00Z",
  )

  // 2026-11-19T10:00:00Z
  private val nowMs = 1_795_082_400_000L

  @Test
  fun localRowShowsAndExpiresLikeAServerReport() {
    val jam = HazardReporter.localHazard(report(HazardType.TRAFFIC_JAM), nowMs)
    assertEquals("local-abc", jam.id)
    assertEquals(HazardType.TRAFFIC_JAM, jam.type)
    assertEquals(41.4, jam.lat, 0.0)
    assertEquals("2026-11-19T10:00:00Z", jam.createdAt)
    assertEquals("2026-11-19T11:00:00Z", jam.expiresAt)
    assertEquals("2026-11-20T10:00:00Z", HazardReporter.localHazard(report(HazardType.HAZARD), nowMs).expiresAt)
    assertEquals("2026-11-19T12:00:00Z", HazardReporter.localHazard(report(HazardType.POLICE), nowMs).expiresAt)
  }
}

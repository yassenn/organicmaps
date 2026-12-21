package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F1 — drivers can report a road closure and roadworks, fully on-device. */
class DriveFeaturesReportTest {
  // 2026-11-19T10:00:00Z
  private val nowMs = 1_795_082_400_000L

  private fun report(type: HazardType) = QueuedReport(
    clientId = "abc", type = type, lat = 41.4, lon = 2.1, timestamp = "2026-11-19T10:00:00Z",
  )

  @Test
  fun closureLastsOneDayAndRoadworksOneWeek() {
    assertEquals("2026-11-20T10:00:00Z", HazardReporter.localHazard(report(HazardType.CLOSURE), nowMs).expiresAt)
    assertEquals("2026-11-26T10:00:00Z", HazardReporter.localHazard(report(HazardType.ROADWORKS), nowMs).expiresAt)
  }

  @Test
  fun onlyTypesTheBackendAcceptsAreQueuedForUpload() {
    // The backend rejects these, and a rejected upload deletes the local twin: they stay on-device.
    assertFalse(HazardReporter.queuesForUpload(HazardType.CLOSURE))
    assertFalse(HazardReporter.queuesForUpload(HazardType.ROADWORKS))
    assertFalse(HazardReporter.queuesForUpload(HazardType.FIXED_CAMERA))
    listOf(HazardType.POLICE, HazardType.MOBILE_CAMERA, HazardType.ACCIDENT, HazardType.HAZARD, HazardType.TRAFFIC_JAM)
      .forEach { assertTrue(it.name, HazardReporter.queuesForUpload(it)) }
  }
}

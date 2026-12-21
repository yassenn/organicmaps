package app.scarpirates.hazards

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for the bugs found on the emulator on 2026-12-20. */
class EmulatorBugs20261220Test {
  private fun hazard(id: String) =
    Hazard(id = id, type = HazardType.POLICE, lat = 41.0, lon = 2.0, createdAt = "2026-12-20T10:00:00Z")

  @Test
  fun ownReportNeverAsksToConfirm() {
    val own = HazardReporter.localHazard(
      QueuedReport(clientId = "abc", type = HazardType.POLICE, lat = 41.0, lon = 2.0, timestamp = "2026-12-20T10:00:00Z"),
      1_797_760_800_000L,
    )
    assertFalse(HazardReporter.asksToConfirm(own))
    assertTrue(HazardReporter.asksToConfirm(hazard("srv-123")))
    assertTrue(HazardReporter.asksToConfirm(hazard("dgt-live-1")))
  }
}

package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardSyncTest {
  private val store = FakeStore()
  private val state = FakeSyncState()

  @Test
  fun fullSyncTilesTheRegionAndStoresServerTime() {
    val api = RecordingApi()
    val sync = HazardSync(api, store, state)
    val ok = sync.fullSync(HazardRegions.SPAIN)

    assertTrue(ok)
    // One call per tile, no `since` on a full sync.
    val expectedTiles = HazardRegions.tileBoundingBox(HazardRegions.SPAIN).size
    assertEquals(expectedTiles, api.regionCalls.size)
    api.regionCalls.forEach { assertEquals(null, it.since) }
    // All tiles answered with the same server_time in this fake.
    assertEquals("2026-10-11T18:00:00Z", state.lastServerTime)
    // One seeded row per tile is stored.
    assertEquals(expectedTiles, store.hazards.size)
  }

  @Test
  fun deltaSyncSendsStoredServerTime() {
    state.lastServerTime = "2026-10-11T18:00:00Z"
    val api = RecordingApi()
    val sync = HazardSync(api, store, state)

    assertTrue(sync.deltaSync(HazardRegions.SPAIN))
    api.regionCalls.forEach { assertEquals("2026-10-11T18:00:00Z", it.since) }
    assertEquals("2026-10-11T18:00:00Z", state.lastServerTime)
  }

  @Test
  fun unseededDeltaFallsBackToFull() {
    val api = RecordingApi()
    val sync = HazardSync(api, store, state)
    assertTrue(sync.deltaSync(HazardRegions.SPAIN))
    api.regionCalls.forEach { assertEquals(null, it.since) }
  }

  @Test
  fun failedTileAbortsSyncWithoutAdvancingCursor() {
    state.lastServerTime = "2026-10-11T18:00:00Z"
    val api = RecordingApi(failTile = 2) // second tile fails
    val sync = HazardSync(api, store, state)

    assertTrue(!sync.deltaSync(HazardRegions.SPAIN))
    // Cursor must not advance past a partially-applied sync.
    assertEquals("2026-10-11T18:00:00Z", state.lastServerTime)
  }

  @Test
  fun flushReportsUploadsAndClearsQueue() {
    store.queue(
      QueuedReport("id-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"),
      QueuedReport("id-2", HazardType.ACCIDENT, 40.42, -3.71, 90, "2026-10-11T09:11:00Z"),
    )
    val api = RecordingApi()
    val sync = HazardSync(api, store, state)

    assertEquals(2, sync.flushReports())
    // Both reports fit one contract-sized chunk.
    assertEquals(1, api.batchCalls.size)
    assertEquals(2, api.batchCalls[0].size)
    // Queue is drained.
    assertEquals(0, store.pending.size)
  }

  @Test
  fun flushReportsChunksLargeQueues() {
    (1..1200).forEach {
      store.queue(QueuedReport("id-$it", HazardType.HAZARD, 40.0, -3.0, null, "2026-10-11T09:10:00Z"))
    }
    val api = RecordingApi()
    val sync = HazardSync(api, store, state)

    assertEquals(1200, sync.flushReports())
    assertEquals(3, api.batchCalls.size) // 500 + 500 + 200
  }

  @Test
  fun flushReportsKeepsQueueOnNetworkError() {
    store.queue(QueuedReport("id-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"))
    val api = RecordingApi(batchFails = true)
    val sync = HazardSync(api, store, state)

    assertEquals(0, sync.flushReports())
    assertEquals(1, store.pending.size) // retried at next sync
  }

  @Test
  fun flushReportsRetriesNextSyncAfterNetworkError() {
    store.queue(QueuedReport("id-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"))
    val api = RecordingApi(batchFailuresRemaining = 1)
    val sync = HazardSync(api, store, state)

    // First flush: backend unreachable — queue untouched, no crash, no throw.
    assertEquals(0, sync.flushReports())
    assertEquals(1, store.pending.size)
    // Next sync (e.g. back on the home Wi-Fi): the same report uploads.
    assertEquals(1, sync.flushReports())
    assertEquals(0, store.pending.size)
    assertEquals(2, api.batchCalls.size)
  }

  @Test
  fun flushReportsStopsWhenServerAcknowledgesNothing() {
    store.queue(QueuedReport("id-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"))
    val api = RecordingApi(acknowledgeNone = true)
    val sync = HazardSync(api, store, state)

    // A Success that answers zero ids must not replay the same chunk forever:
    // one attempt, then stop and keep the report queued for the next sync.
    assertEquals(0, sync.flushReports())
    assertEquals(1, api.batchCalls.size)
    assertEquals(1, store.pending.size)
  }

  @Test
  fun flushReportsDropsPerItemServerErrors() {
    store.queue(
      QueuedReport("bad-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"),
      QueuedReport("ok-1", HazardType.POLICE, 40.41, -3.70, null, "2026-10-11T09:10:00Z"),
    )
    val api = RecordingApi(errorClientIds = setOf("bad-1"))
    val sync = HazardSync(api, store, state)

    assertEquals(1, sync.flushReports())
    // bad-1 is dropped (terminal), ok-1 uploaded.
    assertEquals(0, store.pending.size)
  }

  // --- helpers ---

  private class RegionCall(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double, val since: String?)

  private class RecordingApi(
    private val failTile: Int = -1,
    private val batchFails: Boolean = false,
    private val batchFailuresRemaining: Int = 0,
    private val acknowledgeNone: Boolean = false,
    private val errorClientIds: Set<String> = emptySet(),
  ) : HazardApi {
    val regionCalls = ArrayList<RegionCall>()
    val batchCalls = ArrayList<List<QueuedReport>>()
    private var tileIndex = 0
    private var remainingBatchFailures = batchFailuresRemaining

    override fun syncRegion(
      minLat: Double,
      minLon: Double,
      maxLat: Double,
      maxLon: Double,
      since: String?,
    ): RegionSyncResult {
      regionCalls.add(RegionCall(minLat, minLon, maxLat, maxLon, since))
      val current = tileIndex++
      if (current == failTile) return RegionSyncResult.Failure("boom")
      val hazard = Hazard(
        id = "tile-$current",
        type = HazardType.FIXED_CAMERA,
        lat = minLat + 0.1,
        lon = minLon + 0.1,
        createdAt = "2026-10-11T17:00:00Z",
      )
      return RegionSyncResult.Success("2026-10-11T18:00:00Z", listOf(hazard))
    }

    override fun uploadReports(reports: List<QueuedReport>): BatchUploadResult {
      batchCalls.add(reports)
      if (batchFails) return BatchUploadResult.NetworkError("offline")
      if (remainingBatchFailures > 0) {
        remainingBatchFailures--
        return BatchUploadResult.NetworkError("offline")
      }
      if (acknowledgeNone) return BatchUploadResult.Success(emptySet(), emptySet())
      val uploaded = reports.map { it.clientId }.filter { it !in errorClientIds }.toSet()
      return BatchUploadResult.Success(uploaded, errorClientIds)
    }
  }

  private class FakeStore : HazardSyncStore {
    val hazards = LinkedHashMap<String, Hazard>()
    val pending = ArrayList<QueuedReport>()

    override fun upsert(hazards: Collection<Hazard>) {
      this.hazards.putAll(hazards.associateBy { it.id })
    }

    override fun pruneExpired(nowUtc: String) {
      hazards.entries.removeIf { h ->
        val expiresAt = h.value.expiresAt
        expiresAt != null && expiresAt <= nowUtc
      }
    }

    override fun pendingReports(): List<QueuedReport> = pending.toList()

    override fun markReportsUploaded(clientIds: Collection<String>) {
      pending.removeIf { it.clientId in clientIds }
    }

    override fun queueReport(report: QueuedReport) {
      pending.add(report)
    }

    fun queue(vararg reports: QueuedReport) {
      pending.addAll(reports)
    }
  }

  private class FakeSyncState : HazardSyncStateStore {
    override var lastServerTime: String? = null
    override var lastSyncAtMillis: Long = 0
  }
}

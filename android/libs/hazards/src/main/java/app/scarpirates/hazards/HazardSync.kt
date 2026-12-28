package app.scarpirates.hazards

/**
 * What the sync orchestrator needs from the store: apply rows, prune, and
 * manage the offline report queue.
 */
interface HazardSyncStore : HazardStoreWriter {
  /** All queued (not yet uploaded) reports, oldest first. */
  fun pendingReports(): List<QueuedReport>

  /**
   * Marks queued reports as uploaded after `POST /reports/batch`. Only ids in
   * [clientIds] are flipped; a failed batch leaves the queue untouched.
   */
  fun markReportsUploaded(clientIds: Collection<String>)

  /** Queues one report for the next LAN sync. */
  fun queueReport(report: QueuedReport)
}

/**
 * Orchestrates LAN sync (API.md v2): a full sync over the whole region by
 * tiling, or a delta since the stored `server_time`, then a batch upload of
 * the offline report queue. Applies rows by id (`INSERT OR REPLACE`), so
 * re-delivered delta rows are harmless and expired rows are upserted only to
 * be pruned again right after — the store never grows stale rows.
 */
class HazardSync(
  private val api: HazardApi,
  private val store: HazardSyncStore,
  private val syncState: HazardSyncStateStore,
) {
  /** Convenience overload taking `[minLat, minLon, maxLat, maxLon]`. */
  fun fullSync(bbox: DoubleArray): Boolean = fullSync(bbox[0], bbox[1], bbox[2], bbox[3])

  /** Convenience overload taking `[minLat, minLon, maxLat, maxLon]`. */
  fun deltaSync(bbox: DoubleArray): Boolean = deltaSync(bbox[0], bbox[1], bbox[2], bbox[3])

  /** Tiles the whole region. Call when no usable `server_time` is stored. */
  fun fullSync(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): Boolean {
    val nowUtc = HazardTimes.nowUtc()
    val serverTime = syncRegionTiled(minLat, minLon, maxLat, maxLon, since = null) ?: return false
    store.pruneExpired(nowUtc)
    syncState.lastServerTime = serverTime
    syncState.lastSyncAtMillis = System.currentTimeMillis()
    return true
  }

  /** Delta since the last apply. Cheap and small; falls back to full when unseeded. */
  fun deltaSync(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): Boolean {
    val since = syncState.lastServerTime
      ?: return fullSync(minLat, minLon, maxLat, maxLon)
    val nowUtc = HazardTimes.nowUtc()
    val serverTime = syncRegionTiled(minLat, minLon, maxLat, maxLon, since) ?: return false
    store.pruneExpired(nowUtc)
    syncState.lastServerTime = serverTime
    syncState.lastSyncAtMillis = System.currentTimeMillis()
    return true
  }

  /**
   * Uploads queued reports in contract-sized chunks (the server takes at most
   * 1000 items per batch; split more conservatively). A `client_id` that was
   * `created` or `duplicate` is success and leaves the queue; per-item
   * `error` rows are terminal server rejections and are dropped so they do
   * not wedge the queue forever. A transport failure retries nothing now —
   * the next sync replays the same ids (idempotent by contract).
   */
  fun flushReports(): Int {
    var flushed = 0
    while (true) {
      val pending = store.pendingReports()
      if (pending.isEmpty()) break
      val chunk = pending.take(CHUNK_SIZE)
      when (val result = api.uploadReports(chunk)) {
        is BatchUploadResult.Success -> {
          store.markReportsUploaded(result.uploadedClientIds + result.errored)
          flushed += result.uploadedClientIds.size
          if (result.uploadedClientIds.size + result.errored.size < chunk.size) {
            // The server answered fewer ids than we sent (empty/foreign
            // `results`, truncated response). The queue is drained by the mark
            // above, so the loop cannot replay the same chunk forever.
            break
          }
        }
        is BatchUploadResult.NetworkError -> break
      }
    }
    return flushed
  }

  /** Runs tiles sequentially, stopping at the first failure. */
  private fun syncRegionTiled(
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
    since: String?,
  ): String? {
    var firstServerTime: String? = null
    HazardRegions.tileBoundingBox(minLat, minLon, maxLat, maxLon).forEach { tile ->
      val result = api.syncRegion(tile[0], tile[1], tile[2], tile[3], since)
      val success = result as? RegionSyncResult.Success ?: return null
      if (success.hazards.isNotEmpty()) store.upsert(success.hazards)
      // The next delta goes on from the first answer: a row that reached the server while the later
      // tiles were fetched may lie in an earlier one. Fetching a row twice is harmless.
      if (firstServerTime == null) firstServerTime = success.serverTime
    }
    return firstServerTime
  }

  private companion object {
    const val CHUNK_SIZE = 500
  }
}

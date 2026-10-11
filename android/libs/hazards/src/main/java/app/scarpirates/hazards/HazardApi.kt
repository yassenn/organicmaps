package app.scarpirates.hazards

/** Result of a `GET /hazards/region` sync. */
sealed class RegionSyncResult {
  data class Success(val serverTime: String, val hazards: List<Hazard>) : RegionSyncResult()
  data class Failure(val reason: String) : RegionSyncResult()
}

/** Result of a `POST /reports/batch` upload. */
sealed class BatchUploadResult {
  /**
   * HTTP-level success. [uploadedClientIds] are done (created or duplicate —
   * per the contract a duplicate is success); [errored] are per-item server
   * rejections, treated as terminal (never retried).
   */
  data class Success(val uploadedClientIds: Set<String>, val errored: Set<String>) : BatchUploadResult()

  /** Transport/HTTP failure — nothing was accepted; retry the whole batch later. */
  data class NetworkError(val reason: String) : BatchUploadResult()
}

/** The hazard backend endpoints the app depends on (see hazard-service/API.md v2). */
interface HazardApi {
  /**
   * Fetches one region tile. [since] null = full sync for that tile, non-null =
   * delta (inclusive). Implementations must keep the tile within the 2-degree
   * endpoint cap.
   */
  fun syncRegion(
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
    since: String?,
  ): RegionSyncResult

  /** Uploads one batch (max 1000 items per the contract; chunks stay well below). */
  fun uploadReports(reports: List<QueuedReport>): BatchUploadResult
}

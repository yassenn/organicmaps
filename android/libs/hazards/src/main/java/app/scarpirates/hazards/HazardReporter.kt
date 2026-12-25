package app.scarpirates.hazards

import android.content.Context

/**
 * One-tap hazard report (SCA-2 §5). Works fully on-device: the report is written straight into
 * the local store as a hazard row (`local-<client_id>`) with the same lifetime the backend
 * would give it, so it shows on the map, alerts and paints the route (jams) with no backend.
 * It is also queued with a fresh UUID `client_id` for an eventual LAN sync; once that upload
 * succeeds the local twin is dropped in favour of the server's row.
 */
class HazardReporter(
  @Suppress("UNUSED_PARAMETER") context: Context,
  private val store: HazardSyncStore,
) {
  /**
   * Reports a hazard at [lat]/[lon] with the chosen [type]. Returns the queued report for
   * optimistic UI updates. Device timestamp is UTC per the contract.
   */
  fun report(type: HazardType, lat: Double, lon: Double, heading: Int? = null): QueuedReport {
    val nowMs = System.currentTimeMillis()
    val report = QueuedReport(
      // One id per report (not per install): the server dedupes retries by it, and the queue
      // table is keyed by it, so a shared id would silently drop every report after the first.
      clientId = java.util.UUID.randomUUID().toString(),
      type = type,
      lat = lat,
      lon = lon,
      heading = heading,
      timestamp = HazardTimes.nowUtc(nowMs),
    )
    store.upsert(listOf(localHazard(report, nowMs)))
    if (queuesForUpload(type)) store.queueReport(report)
    HazardMapLayer.requestRefresh()
    return report
  }

  companion object {
    const val LOCAL_ID_PREFIX = "local-"

    /**
     * True when the approach alert may ask "still there / not there" about [hazard]: never for
     * the driver's own on-device report, nor for a watched zone (nothing stands there to be seen).
     */
    @JvmStatic
    fun asksToConfirm(hazard: Hazard): Boolean = !hazard.id.startsWith(LOCAL_ID_PREFIX) && !WatchedZone.isZone(hazard)

    /** Report lifetimes, hours — same as hazard-service EXPIRY_HOURS. */
    private val LIFETIME_HOURS = mapOf(
      HazardType.POLICE to 2,
      HazardType.MOBILE_CAMERA to 2,
      HazardType.ACCIDENT to 6,
      HazardType.HAZARD to 24,
      HazardType.TRAFFIC_JAM to 1,
      // On-device only (see [queuesForUpload]).
      HazardType.CLOSURE to 24,
      HazardType.ROADWORKS to 24 * 7,
    )
    private const val DEFAULT_LIFETIME_HOURS = 2

    /** Types the backend accepts in `POST /reports` (hazard-service REPORTABLE_TYPES). */
    private val UPLOADABLE_TYPES = setOf(
      HazardType.POLICE,
      HazardType.MOBILE_CAMERA,
      HazardType.ACCIDENT,
      HazardType.HAZARD,
      HazardType.TRAFFIC_JAM,
    )

    /**
     * True when a report of [type] goes to the LAN sync queue. Other types stay on this device:
     * the backend rejects them, and a rejected upload would delete the local row too.
     */
    @JvmStatic
    fun queuesForUpload(type: HazardType): Boolean = type in UPLOADABLE_TYPES

    /** The on-device hazard row for [report], expiring like a server-side report would. */
    @JvmStatic
    fun localHazard(report: QueuedReport, nowMs: Long): Hazard {
      val hours = LIFETIME_HOURS[report.type] ?: DEFAULT_LIFETIME_HOURS
      return Hazard(
        id = LOCAL_ID_PREFIX + report.clientId,
        type = report.type,
        lat = report.lat,
        lon = report.lon,
        heading = report.heading,
        createdAt = report.timestamp,
        expiresAt = HazardTimes.nowUtc(nowMs + hours * 3_600_000L),
      )
    }
  }
}

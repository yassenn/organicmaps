package app.scarpirates.hazards

import android.content.Context

/**
 * One-tap hazard report (SCA-2 §5): builds a [QueuedReport] at the given
 * position with a client-generated UUID `client_id` (kept for the report's
 * lifetime on the device so batch retries can never create server twins) and
 * queues it in the local store. The next LAN sync flushes the queue; the map
 * shows the queued row immediately through the normal mark refresh.
 */
class HazardReporter(
  private val context: Context,
  private val store: HazardSyncStore,
) {
  /** UUID persisted in prefs: stable across app restarts, unique per device install. */
  private val clientId: String

  init {
    val prefs = context.getSharedPreferences("hazards_reporter", Context.MODE_PRIVATE)
    val existing = prefs.getString(KEY_CLIENT_ID, null)
    clientId = if (existing != null) existing else {
      val fresh = java.util.UUID.randomUUID().toString()
      prefs.edit().putString(KEY_CLIENT_ID, fresh).apply()
      fresh
    }
  }

  /**
   * Reports a hazard at [lat]/[lon] with the chosen [type]. Returns the queued
   * report for optimistic UI updates. Device timestamp is UTC per the contract;
   * the server keeps it as `created_at` but starts expiry at receipt.
   */
  fun report(type: HazardType, lat: Double, lon: Double, heading: Int? = null): QueuedReport {
    val report = QueuedReport(
      clientId = clientId,
      type = type,
      lat = lat,
      lon = lon,
      heading = heading,
      timestamp = HazardTimes.nowUtc(),
    )
    store.queueReport(report)
    return report
  }

  private companion object {
    const val KEY_CLIENT_ID = "hazards_client_id"
  }
}
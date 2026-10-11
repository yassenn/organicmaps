package app.scarpirates.hazards

import com.google.gson.annotations.SerializedName

/**
 * One queued report — the body of `POST /reports/batch` items (API.md v2):
 * report fields plus the required client-generated `client_id`, kept for the
 * report's lifetime so retries can never create twins on the server.
 */
data class QueuedReport(
  @SerializedName("client_id") val clientId: String,
  @SerializedName("type") val type: HazardType,
  @SerializedName("lat") val lat: Double,
  @SerializedName("lon") val lon: Double,
  /** Degrees 0..359; null when the device had no bearing at report time. */
  @SerializedName("heading") val heading: Int? = null,
  /** Device UTC time at report time; server keeps it as `created_at`. */
  @SerializedName("timestamp") val timestamp: String,
)

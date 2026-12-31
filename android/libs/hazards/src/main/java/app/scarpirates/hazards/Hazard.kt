package app.scarpirates.hazards

import com.google.gson.annotations.SerializedName

/**
 * One hazard, byte-compatible with the hazard API object (hazard-service/API.md v2).
 *
 * Time strings use the API's UTC format `YYYY-MM-DDTHH:MM:SSZ` and are kept as
 * strings on purpose: parsing them into epoch millis on every row load would be
 * wasted work for rows the UI never compares; [HazardTimes] converts on demand.
 */
data class Hazard @JvmOverloads constructor(
  @SerializedName("id") val id: String,
  @SerializedName("type") val type: HazardType,
  @SerializedName("lat") val lat: Double,
  @SerializedName("lon") val lon: Double,
  /** Degrees 0..359; null when the row has no direction (most imported cameras). */
  @SerializedName("heading") val heading: Int? = null,
  @SerializedName("created_at") val createdAt: String,
  /** Omitted for [HazardType.FIXED_CAMERA]; present for user reports. */
  @SerializedName("expires_at") val expiresAt: String? = null,
  @SerializedName("confirms") val confirms: Int = 0,
  @SerializedName("dismisses") val dismisses: Int = 0,
  /** OSM node id, only on OSM-imported fixed cameras. */
  @SerializedName("osm_id") val osmId: String? = null,
  /** Road name/number, only on imported cameras. */
  @SerializedName("road") val road: String? = null,
  /**
   * Stretch of road covered, `[[lat, lon], [lat, lon]]` in the direction of travel. Set on DGT
   * tramo (average-speed) camera sections and on linear live incidents such as jams.
   */
  @SerializedName("line") val line: List<List<Double>>? = null,
  /** Traffic-jam severity: "heavy" (stopped/queuing) or "moderate"; null otherwise. */
  @SerializedName("severity") val severity: String? = null,
  /** Set on a zone whose place is an estimate: how far off it may be, metres. Null: the place is confirmed. */
  @SerializedName("approx_m") val approxM: Int? = null,
  /**
   * On a live incident: true when it is for both directions of its road, false when it is only for who drives from
   * the first point of [line] to the last, null when the source does not say.
   */
  @SerializedName("both_ways") val isBothWays: Boolean? = null,
  /** An average-speed section placed at its entry to warn there ([CameraSection]); never stored. */
  @Transient val isSectionEntry: Boolean = false,
  /** A camera on a Spanish motorway, where its sign is blue ([MotorwayCameras]); never stored. */
  @Transient val isOnMotorway: Boolean = false,
) {
  /** A zone the driver is told is approximate. */
  val isApproximate: Boolean get() = approxM != null

  /** True when this row can expire (user report whose `expires_at` has passed at [nowUtc]). */
  fun isExpired(nowUtc: String): Boolean =
    expiresAt != null && HazardTimes.isExpired(expiresAt, nowUtc)
}

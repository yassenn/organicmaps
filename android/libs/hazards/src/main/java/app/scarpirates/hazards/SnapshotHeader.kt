package app.scarpirates.hazards

import com.google.gson.annotations.SerializedName

/** Header (line 1) of a `*.hazards` snapshot file, per hazard-service/API.md v2. */
data class SnapshotHeader(
  @SerializedName("format_version") val formatVersion: Int,
  @SerializedName("kind") val kind: String,
  /** Feeds `since=` for the first delta sync after this snapshot. */
  @SerializedName("server_time") val serverTime: String,
  /** `[minLat, minLon, maxLat, maxLon]` in degrees. */
  @SerializedName("bbox") val bbox: List<Double>,
  @SerializedName("count") val count: Int,
)

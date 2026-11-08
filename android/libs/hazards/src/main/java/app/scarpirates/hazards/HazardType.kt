package app.scarpirates.hazards

/**
 * Hazard types served by the hazard backend (hazard-service/API.md v2).
 *
 * `fixed_camera` comes from imported open data (OSM + DGT) and never expires.
 * All other types come from user reports and expire server-side, so the app
 * treats `isUserReport` rows as prunable when `expiresAt` has passed.
 */
enum class HazardType(val isUserReport: Boolean) {
  FIXED_CAMERA(false),
  MOBILE_CAMERA(true),
  POLICE(true),
  ACCIDENT(true),
  HAZARD(true),
  TRAFFIC_JAM(true),

  /** Red-light camera (imported open data; municipal — no national ES source). */
  RED_LIGHT_CAMERA(false);

  companion object {
    /** Parses the wire value; unknown values (future server types) fall back to HAZARD. */
    fun fromWire(value: String): HazardType =
      entries.firstOrNull { it.wireName == value } ?: HAZARD
  }
}

/** Wire name of this type, as used by the hazard API. */
@get:JvmName("wireName")
val HazardType.wireName: String
  get() = name.lowercase()

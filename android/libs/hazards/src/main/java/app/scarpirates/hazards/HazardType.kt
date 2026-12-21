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
  RED_LIGHT_CAMERA(false),

  // Live incidents imported from the DGT + SCT (Catalonia) DATEX II feeds by the
  // hazard service (import_dgt_live). They are open data, never user reports, and
  // carry `expiresAt` from the feed's validity window, so they prune like reports.
  /** Roadworks / road maintenance. */
  ROADWORKS(false),

  /** Road, carriageway or lane closure. */
  CLOSURE(false),

  /** Adverse weather affecting the road. */
  WEATHER(false),

  /** Obstacle on the road (debris, stopped vehicle, infrastructure damage). */
  OBSTACLE(false);

  companion object {
    /**
     * Server types the app shows as one of its own (hazard-service API.md): number-plate
     * readers and traffic CCTV warn like fixed cameras, DGT INVIVE speed-watch sections like
     * mobile cameras, and France's `danger_zone` as a generic hazard (never a camera).
     */
    private val ALIASES = mapOf(
      "alpr_camera" to FIXED_CAMERA,
      "traffic_surveillance" to FIXED_CAMERA,
      "speed_watch_section" to MOBILE_CAMERA,
      "danger_zone" to HAZARD,
    )

    /** Parses the wire value; unknown values (future server types) fall back to HAZARD. */
    fun fromWire(value: String): HazardType =
      entries.firstOrNull { it.wireName == value } ?: ALIASES[value] ?: HAZARD
  }
}

/** Wire name of this type, as used by the hazard API. */
@get:JvmName("wireName")
val HazardType.wireName: String
  get() = name.lowercase()

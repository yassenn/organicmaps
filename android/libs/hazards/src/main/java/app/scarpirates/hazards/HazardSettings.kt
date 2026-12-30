package app.scarpirates.hazards

import android.content.Context
import android.content.SharedPreferences

/**
 * Preference key of a hazard type switch, shared by the settings XML
 * (prefs_hazards.xml) and this store. Beware: the wire name alone
 * ("fixed_camera") collides with upstream OM camera settings keys.
 */
fun prefKey(type: HazardType): String = "hazards_" + type.wireName

/**
 * Preference key of the icon display-mode switch: shared by the settings XML
 * (prefs_hazards.xml) and [HazardSettings]. Kept here so the JVM key-contract
 * test can pin it (same SCA-26 class of bug as [prefKey]).
 */
const val ROUTE_ONLY_DISPLAY_KEY = "hazards_route_only_display"

/** Opt-in for traffic CCTV / ALPR alerts (prefs_hazards.xml). */
const val SURVEILLANCE_ALERTS_KEY = "hazards_surveillance_alerts"

/** Public backend URL for region radar bundles (prefs_hazards.xml). */
const val PUBLIC_URL_KEY = "hazards_public_url"

/**
 * User-facing hazard settings (SharedPreferences-backed, no Dagger in this fork).
 *
 * Keys are app-unique ("hazards_*"); defaults follow the hazard design doc:
 * every type on, voice on, Normal distance (1.0x), LAN sync off, empty URL.
 */
class HazardSettings(context: Context) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences("hazards_settings", Context.MODE_PRIVATE)

  /** Per-type switches filter icons and alerts together. */
  fun isTypeEnabled(type: HazardType): Boolean = prefs.getBoolean(prefKey(type), true)

  fun setTypeEnabled(type: HazardType, enabled: Boolean) {
    prefs.edit().putBoolean(prefKey(type), enabled).apply()
  }

  /**
   * Icon display mode.
   *
   *  - true  = "minimized / route only": hazard icons are drawn ONLY along an active
   *            route; with no route set only those near the user that may warn.
   *  - false = "always show": every hazard in view plus a radius around the user
   *            (the original behaviour, incl. the fixed-camera carpet).
   *
   * The proximity voice warning is unaffected by this mode — it keeps running either
   * way. Default is minimized (route only).
   */
  fun isRouteOnlyDisplay(): Boolean = prefs.getBoolean(ROUTE_ONLY_DISPLAY_KEY, true)

  fun setRouteOnlyDisplay(enabled: Boolean) {
    prefs.edit().putBoolean(ROUTE_ONLY_DISPLAY_KEY, enabled).apply()
  }

  /**
   * Warn (voice + banner) about traffic CCTV / ALPR cameras. Off by default: they are shown on
   * the map but do not enforce speed, so warning like a speed camera would be noise.
   */
  fun isSurveillanceAlertEnabled(): Boolean = prefs.getBoolean(SURVEILLANCE_ALERTS_KEY, false)

  fun setSurveillanceAlertEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(SURVEILLANCE_ALERTS_KEY, enabled).apply()
  }

  /** Whether [type] may raise a proximity alert (its map switch, plus the opt-in for CCTV). */
  fun isAlertEnabled(type: HazardType): Boolean =
    isTypeEnabled(type) && (type != HazardType.SURVEILLANCE_CAMERA || isSurveillanceAlertEnabled())

  /**
   * Public (internet) backend base URL, e.g. "https://radar.example.org". Region radar bundles
   * are fetched from it first, then from the LAN backend. Empty = not configured; the app works
   * fully without any backend.
   */
  fun publicBaseUrl(): String = prefs.getString(PUBLIC_URL_KEY, "") ?: ""

  fun setPublicBaseUrl(url: String) {
    prefs.edit().putString(PUBLIC_URL_KEY, url.trim()).apply()
  }

  /** Backends to fetch region bundles from, in order: public, then LAN (blank ones skipped). */
  fun bundleBaseUrls(): List<String> = listOf(publicBaseUrl(), lanBaseUrl()).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

  /** Master voice-alerts switch (independent of the route voice instructions). */
  /** Pull live DGT/SCT incidents straight from DGT whenever there is internet (default on). */
  /**
   * Query OpenStreetMap / the Catalan radar file directly when the backend has nothing fresh. Off by
   * default: the public Overpass servers ask apps with many users to run their own instance.
   */
  fun isOpenSourcesEnabled(): Boolean = prefs.getBoolean(KEY_OPEN_SOURCES, false)

  fun setOpenSourcesEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_OPEN_SOURCES, enabled).apply()
  }

  /**
   * API key of a key-based provider (see [KeyedProviders]); blank = off, the default. Keys stay on
   * the phone and data from those providers is never uploaded.
   */
  fun providerKey(providerId: String): String = prefs.getString(KEY_PROVIDER_PREFIX + providerId, "")?.trim() ?: ""

  fun setProviderKey(providerId: String, key: String) {
    prefs.edit().putString(KEY_PROVIDER_PREFIX + providerId, key.trim()).apply()
  }

  fun isLiveDgtEnabled(): Boolean = prefs.getBoolean(KEY_LIVE_DGT, true)

  fun setLiveDgtEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_LIVE_DGT, enabled).apply()
  }

  fun isVoiceEnabled(): Boolean = prefs.getBoolean(KEY_VOICE, true)

  fun setVoiceEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_VOICE, enabled).apply()
  }

  /** Distance multiplier: Near 0.6, Normal 1.0, Far 1.5 (SCA-2 §6). */
  fun distanceFactor(): Float = prefs.getFloat(KEY_DISTANCE_FACTOR, 1.0f)

  fun setDistanceFactor(factor: Float) {
    prefs.edit().putFloat(KEY_DISTANCE_FACTOR, factor).apply()
  }

  /** Opt-in LAN sync (plain HTTP, same Wi-Fi as the backend machine only). */
  fun isLanSyncEnabled(): Boolean = prefs.getBoolean(KEY_LAN_ENABLED, false)

  fun setLanSyncEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_LAN_ENABLED, enabled).apply()
  }

  /** Backend base URL, e.g. "http://192.168.1.23:8070". Empty = not configured. */
  fun lanBaseUrl(): String = prefs.getString(KEY_LAN_URL, "") ?: ""

  fun setLanBaseUrl(url: String) {
    prefs.edit().putString(KEY_LAN_URL, url).apply()
  }

  private companion object {
    const val KEY_VOICE = "hazards_voice"
    const val KEY_DISTANCE_FACTOR = "hazards_distance"
    const val KEY_LAN_ENABLED = "hazards_lan_enabled"
    const val KEY_LIVE_DGT = "hazards_live_dgt"
    const val KEY_OPEN_SOURCES = "hazards_open_sources"
    const val KEY_PROVIDER_PREFIX = "hazards_provider_key_"
    const val KEY_LAN_URL = "hazards_lan_url"
  }
}

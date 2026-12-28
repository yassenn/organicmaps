package app.scarpirates.hazards

import app.organicmaps.sdk.downloader.MapManager

/**
 * The map engine as the background jobs see it. WorkManager can start the process and run a job
 * before (or without) the app creating the engine, and a native call then aborts the whole
 * process, which no Kotlin catch can stop. So jobs ask here: without the engine the answer is null.
 */
internal object MapEngine {
  /** Set by [RegionBundleWatcher.attach], which the app calls once the engine is up; it stays up. */
  @Volatile
  var isReady = false

  // Replaced in tests: there is no native library there.
  var findCountry: (Double, Double) -> String? = { lat, lon -> MapManager.nativeFindCountry(lat, lon) }
  var leafRect: (String) -> DoubleArray? = { MapManager.nativeGetLeafRect(it) }

  /** Map region at a point, null when unknown or the engine isn't up. */
  fun countryAt(lat: Double, lon: Double): String? =
    if (isReady) runCatching { findCountry(lat, lon) }.getOrNull() else null

  /** [minLat, minLon, maxLat, maxLon] of a map region, null when unknown or the engine isn't up. */
  fun rectOf(regionId: String): DoubleArray? =
    if (isReady) runCatching { leafRect(regionId) }.getOrNull() else null
}

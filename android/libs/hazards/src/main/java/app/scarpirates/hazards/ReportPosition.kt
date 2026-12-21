package app.scarpirates.hazards

/**
 * Where a driver's report is placed. The last saved GPS location wins; the "my position" mark is
 * the fallback. With neither there is no position yet, and the report must not be sent: the
 * caller tells the driver to try again instead of closing the sheet silently.
 */
object ReportPosition {
  /** `[lat, lon]` to report at, or null when there is no position yet. */
  @JvmStatic
  fun pick(savedLat: Double?, savedLon: Double?, markLat: Double?, markLon: Double?): DoubleArray? {
    if (savedLat != null && savedLon != null) return doubleArrayOf(savedLat, savedLon)
    if (markLat != null && markLon != null) return doubleArrayOf(markLat, markLon)
    return null
  }
}

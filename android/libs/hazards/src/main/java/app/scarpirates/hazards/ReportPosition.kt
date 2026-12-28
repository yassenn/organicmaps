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

  /**
   * Where to report from when the sheet was opened at [openedAtMs]: `[lat, lon]` of then ([opened]), or null when
   * the position of now is the better one. That is so when the last fix was old already ([fixAtMs], null: age
   * unknown), and when the sheet has been open for long. Times are of the clock that runs since the phone was started.
   */
  @JvmStatic
  fun atOpening(opened: DoubleArray?, fixAtMs: Long?, openedAtMs: Long, nowMs: Long): DoubleArray? {
    if (opened == null || fixAtMs == null) return null
    val isFresh = openedAtMs - fixAtMs <= MAX_FIX_AGE_MS && nowMs - openedAtMs in 0..MAX_OPEN_MS
    return if (isFresh) opened else null
  }

  private const val MAX_FIX_AGE_MS = 10_000L
  private const val MAX_OPEN_MS = 120_000L
}

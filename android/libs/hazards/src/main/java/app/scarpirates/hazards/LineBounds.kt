package app.scarpirates.hazards

/**
 * Bounding box of a row that covers a stretch of road, so a search box finds the row wherever it
 * crosses the stretch and not only at the stored point (the midpoint of a watched zone, many
 * kilometres from both of its ends).
 */
internal object LineBounds {
  /** True when every point of [line] is a [lat, lon] pair: only such a line may be measured. */
  fun isUsable(line: List<List<Double>?>?): Boolean = line != null && line.all { it != null && it.size >= 2 }

  /**
   * [h] as the app may use it: a line with a broken point (a bundle or a server answer gone wrong)
   * is dropped, so the row is a plain point and no code that walks lines can trip over it.
   */
  fun sane(h: Hazard): Hazard = if (h.line == null || isUsable(h.line)) h else h.copy(line = null)

  /** `[minLat, maxLat, minLon, maxLon]` of the line and the stored point; null for a point row. */
  fun of(h: Hazard): DoubleArray? {
    val line: List<List<Double>?> = h.line ?: return null
    var minLat = h.lat
    var maxLat = h.lat
    var minLon = h.lon
    var maxLon = h.lon
    var points = 0
    for (p in line) {
      if (p == null || p.size < 2) continue
      points++
      minLat = minOf(minLat, p[0])
      maxLat = maxOf(maxLat, p[0])
      minLon = minOf(minLon, p[1])
      maxLon = maxOf(maxLon, p[1])
    }
    return if (points == 0) null else doubleArrayOf(minLat, maxLat, minLon, maxLon)
  }
}

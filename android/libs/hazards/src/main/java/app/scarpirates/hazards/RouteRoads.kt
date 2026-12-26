package app.scarpirates.hazards

/**
 * The road numbers along the active route, one per segment of its polyline: what
 * `Framework.nativeGetRouteRoadRefs()` returns, runs of equal neighbours as "count TAB refs LF".
 * An empty text is a road without a number (a slip road, a street), which says nothing.
 */
class RouteRoads private constructor(private val runEnds: IntArray, private val texts: List<String>, private val encoded: String) {
  /** Number of route segments covered. */
  val segments: Int get() = if (runEnds.isEmpty()) 0 else runEnds.last()

  /** The run that holds [segment] (an index into [text]), or -1 outside the route. */
  fun runOf(segment: Int): Int {
    if (segment < 0 || segment >= segments) return -1
    val i = java.util.Arrays.binarySearch(runEnds, segment)
    return if (i >= 0) i + 1 else -i - 1
  }

  val runs: Int get() = texts.size

  fun text(run: Int): String = texts[run]

  // Read once per route, not once per zone and repaint; equal texts share one set.
  private val spanish by lazy { read(WatchedZone::refsIn) }
  private val moroccan by lazy { read(WatchedZone::moroccanRefsIn) }

  private fun read(refs: (String) -> Set<String>): List<Set<String>> {
    val known = HashMap<String, Set<String>>()
    return texts.map { known.getOrPut(it) { refs(it) } }
  }

  /** The road numbers of every run, read the way [zone]'s country writes them ([WatchedZone.refsFor]). */
  internal fun refsFor(zone: Hazard): List<Set<String>> = if (WatchedZone.isRadarStretch(zone)) moroccan else spanish

  override fun equals(other: Any?) = other is RouteRoads && other.encoded == encoded

  override fun hashCode() = encoded.hashCode()

  companion object {
    @Volatile private var last: RouteRoads? = null

    /** Null when there is nothing usable, or when it does not belong to a route of [segments] segments. */
    @JvmStatic
    fun parse(encoded: String?, segments: Int): RouteRoads? {
      if (encoded.isNullOrEmpty() || segments <= 0) return null
      // The same route is asked about on every GPS fix and every map move.
      last?.let { if (it.segments == segments && it.encoded == encoded) return it }
      val ends = ArrayList<Int>()
      val texts = ArrayList<String>()
      var end = 0
      for (row in encoded.split('\n')) {
        if (row.isEmpty()) continue
        val tab = row.indexOf('\t')
        val count = (if (tab > 0) row.substring(0, tab).toIntOrNull() else null) ?: return null
        if (count <= 0) return null
        end += count
        ends.add(end)
        texts.add(row.substring(tab + 1))
      }
      return if (end == segments) RouteRoads(ends.toIntArray(), texts, encoded).also { last = it } else null
    }
  }
}

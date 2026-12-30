package app.scarpirates.hazards

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * One camera, one row. The DGT or Catalan (SCT) row and the OpenStreetMap row of the same fixed or
 * red-light camera reach the phone on three paths (trip pack, region bundle, the app's own
 * Overpass fetch); stored side by side they warn twice. [HazardStore] runs every write through
 * [plan], so whichever arrives first, the official row stays and the OSM twin is not kept.
 *
 * Twins: same type (fixed or red-light camera), both points (a row with a section line is never
 * merged away), at most [RADIUS_M] apart, and headings compatible (either unknown, or at most
 * [MAX_HEADING_DIFF] degrees apart: opposite carriageways stay two rows). Same rule as the
 * backend's dedupe.py, with a smaller radius.
 */
object CameraTwins {
  const val RADIUS_M = 50.0
  const val MAX_HEADING_DIFF = 30
  private val TYPES = setOf(HazardType.FIXED_CAMERA, HazardType.RED_LIGHT_CAMERA)

  /** Half-size of the box [plan]'s neighbour lookup must cover, in degrees of latitude. */
  const val SEARCH_DEG = RADIUS_M / 111_000.0

  /** DGT, Catalan (SCT) and Madrid city rows: the publishers whose cameras the trip pack carries. */
  fun isOfficial(h: Hazard) = h.id.startsWith("dgt-") || h.id.startsWith("sct-") || h.id.startsWith("madrid-")

  /** A camera or section of those publishers, not one of the DGT's live incidents ("dgt-live-"). */
  fun isOfficialCamera(h: Hazard) = h.type in TYPES && isOfficial(h)

  fun isOsm(h: Hazard) = h.id.startsWith("osm-")

  fun mergeable(h: Hazard) = h.type in TYPES && h.line == null

  fun areTwins(a: Hazard, b: Hazard, maxHeadingDiff: Int = MAX_HEADING_DIFF): Boolean {
    if (a.type != b.type || !mergeable(a) || !mergeable(b)) return false
    if (metres(a.lat, a.lon, b.lat, b.lon) > RADIUS_M) return false
    val ha = a.heading ?: return true
    val hb = b.heading ?: return true
    val d = abs(((ha - hb) % 360 + 540) % 360 - 180)
    return d <= maxHeadingDiff
  }

  data class Plan(val write: List<Hazard>, val deleteIds: Set<String>)

  /**
   * What to write of [incoming] and which stored rows to delete. [storedNear] returns stored rows
   * of the same type within [SEARCH_DEG] of a row (it may return more; twins are checked here).
   */
  fun plan(incoming: Collection<Hazard>, storedNear: (Hazard) -> List<Hazard>): Plan {
    val officials = Grid(incoming.filter { isOfficial(it) && mergeable(it) })
    val incomingIds = incoming.mapTo(HashSet()) { it.id }
    val deleteIds = HashSet<String>()
    for (o in officials.all) {
      for (s in storedNear(o)) if (isOsm(s) && areTwins(o, s)) deleteIds.add(s.id)
    }
    val write = incoming.filter { h ->
      if (!isOsm(h) || !mergeable(h)) return@filter true
      val coveredHere = officials.near(h).any { areTwins(it, h) }
      // A stored official row that this write replaces is judged as it will be (above), not as it
      // was: a pack that gives a camera its heading can show it is the other carriageway's.
      !coveredHere && storedNear(h).none { it.id !in incomingIds && isOfficial(it) && areTwins(it, h) }
    }
    val written = write.mapTo(HashSet()) { it.id }
    return Plan(write, deleteIds - written)
  }

  /** OSM rows of [rows] that an official row of [rows] covers (the store's one-time repair). */
  fun coveredOsmIds(rows: Collection<Hazard>): Set<String> {
    val officials = Grid(rows.filter { isOfficial(it) && mergeable(it) })
    return rows.filter { isOsm(it) && mergeable(it) && officials.near(it).any { o -> areTwins(o, it) } }
      .mapTo(HashSet()) { it.id }
  }

  private fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val dy = (aLat - bLat) * 111_132.0
    val dx = (aLon - bLon) * 111_320.0 * cos(Math.toRadians((aLat + bLat) / 2))
    return hypot(dx, dy)
  }

  /** ~110 m cells: a twin is always in the same or a neighbouring cell. */
  private class Grid(val all: List<Hazard>) {
    private val cells = HashMap<Long, MutableList<Hazard>>()

    init {
      for (h in all) cells.getOrPut(key(cell(h.lat), cell(h.lon))) { ArrayList() }.add(h)
    }

    fun near(h: Hazard): List<Hazard> {
      if (cells.isEmpty()) return emptyList()
      val i = cell(h.lat)
      val j = cell(h.lon)
      val out = ArrayList<Hazard>()
      for (di in -1..1) for (dj in -1..1) cells[key(i + di, j + dj)]?.let { out.addAll(it) }
      return out
    }

    private fun cell(v: Double) = floor(v / 0.001).toLong()

    private fun key(i: Long, j: Long) = i * 1_000_003L + j
  }
}

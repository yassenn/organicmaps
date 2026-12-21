package app.scarpirates.hazards

import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Parser for DGT's fixed speed-camera list ("Radares fijos DGT", DATEX II
 * PredefinedLocationsPublication, CC-BY), fetched by the app itself — no backend needed.
 *
 * Kotlin port of hazard-service/import_dgt.py `parse()`: same ids (`dgt-<guid>` for cabins,
 * `dgt-<guid>-mid` for average-speed sections), same midpoint, so rows converge with the
 * bundled snapshot. Sections also carry their entry -> exit `line`, which the app paints red
 * over the route (tramo).
 */
object DgtCameraFeed {
  const val URL = "https://nap.dgt.es/datex2/dgt/PredefinedLocationsPublication/radares/content.xml"

  private val REQUIRED_MARKERS = listOf("predefinedLocation", "pointCoordinates", "referencePoint")

  /** DATEX II predefined locations -> fixed-camera hazards. Throws [IllegalArgumentException] on an unexpected feed. */
  @JvmStatic
  fun parse(xml: ByteArray, nowUtc: String): List<Hazard> {
    val text = String(xml, Charsets.UTF_8)
    require("predefinedLocation" in text.take(8192) || "PredefinedLocationsPublication" in text.take(8192)) {
      "DGT camera feed does not look like a DATEX2 PredefinedLocationsPublication"
    }
    for (m in REQUIRED_MARKERS) require(m in text) { "DGT camera feed missing expected element: $m" }

    val root = try {
      val f = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        // Untrusted network input: no DTDs / external entities.
        trySet { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        trySet { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        isExpandEntityReferences = false
      }
      f.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
    } catch (e: Exception) {
      throw IllegalArgumentException("DGT camera feed is not valid XML: ${e.message}", e)
    }

    val out = ArrayList<Hazard>()
    for (blk in all(root, "predefinedLocation")) {
      val blkId = blk.getAttribute("id").takeIf { it.isNotBlank() } ?: continue
      val isLinear = all(blk, "tpeglinearLocation").isNotEmpty()

      var road: String? = null
      first(blk, "referencePoint")?.let { ref ->
        road = first(ref, "roadName")?.let { text(first(it, "value")) } ?: text(first(ref, "roadNumber"))
      }

      val pts = all(blk, "pointCoordinates").mapNotNull { point(it) }
      if (pts.isEmpty()) continue

      if (isLinear) {
        out.add(
          Hazard(
            id = "dgt-${blkId.lowercase()}-mid",
            type = HazardType.FIXED_CAMERA,
            lat = round7(pts.sumOf { it[0] } / pts.size),
            lon = round7(pts.sumOf { it[1] } / pts.size),
            createdAt = nowUtc,
            road = road,
            line = sectionLine(blk),
          )
        )
      } else {
        out.add(
          Hazard(
            id = "dgt-${blkId.lowercase()}",
            type = HazardType.FIXED_CAMERA,
            lat = round7(pts[0][0]),
            lon = round7(pts[0][1]),
            createdAt = nowUtc,
            road = road,
          )
        )
      }
    }
    return reverseSameDirectionTwins(out)
  }

  /**
   * Two sections on the same road whose entries and exits are both this close are the two
   * carriageways of one stretch (DGT lists both TF-5 ones north-east -> south-west).
   */
  private const val TWIN_MAX_END_GAP_M = 200.0

  /**
   * DGT sometimes lists both carriageways of a stretch in the same direction. For such a pair,
   * reverse the section on the left of travel: with right-hand traffic that one is the opposite
   * carriageway. Same rule as hazard-service/import_dgt.py `reverse_same_direction_twins`.
   */
  private fun reverseSameDirectionTwins(rows: List<Hazard>): List<Hazard> {
    val reversed = HashMap<String, Hazard>()
    val sections = rows.filter { it.line != null && it.road != null }
    for (i in sections.indices) {
      for (j in i + 1 until sections.size) {
        val a = sections[i]
        val b = sections[j]
        if (a.id in reversed || b.id in reversed || a.road != b.road) continue
        val (af, at) = a.line!!
        val (bf, bt) = b.line!!
        if (localM(af, bf).norm() > TWIN_MAX_END_GAP_M || localM(at, bt).norm() > TWIN_MAX_END_GAP_M) continue
        val d = localM(af, at)
        val p = localM(af, listOf((bf[0] + bt[0]) / 2, (bf[1] + bt[1]) / 2))
        // cross > 0: b is left of a.
        val left = if (d.first * p.second - d.second * p.first < 0) a else b
        reversed[left.id] = left.copy(line = left.line!!.reversed())
        reversed[if (left === a) b.id else a.id] = if (left === a) b else a
      }
    }
    return rows.map { reversed[it.id] ?: it }
  }

  /** (east, north) metres of [p] from [origin], equirectangular. */
  private fun localM(origin: List<Double>, p: List<Double>): Pair<Double, Double> {
    val k = Math.cos(Math.toRadians(origin[0]))
    return Pair((p[1] - origin[1]) * 111_320.0 * k, (p[0] - origin[0]) * 111_320.0)
  }

  private fun Pair<Double, Double>.norm() = Math.hypot(first, second)

  /**
   * Fresh rows keep what the device already knows about the same camera (creation time, the
   * driver's confirm/dismiss votes, heading, OSM id) and take position, road and line from DGT.
   */
  @JvmStatic
  fun merge(fresh: List<Hazard>, existing: (String) -> Hazard?): List<Hazard> = fresh.map { f ->
    val old = existing(f.id) ?: return@map f
    old.copy(lat = f.lat, lon = f.lon, road = f.road ?: old.road, line = f.line ?: old.line)
  }

  /** Section entry -> exit, `[[lat, lon], [lat, lon]]` (DATEX from -> to), or null. */
  private fun sectionLine(blk: Element): List<List<Double>>? {
    for (lin in all(blk, "tpeglinearLocation")) {
      var from: List<Double>? = null
      var to: List<Double>? = null
      var c = lin.firstChild
      while (c != null) {
        if (c is Element) {
          when (local(c)) {
            "from" -> from = all(c, "pointCoordinates").firstNotNullOfOrNull { point(it) }?.map(::round7)
            "to" -> to = all(c, "pointCoordinates").firstNotNullOfOrNull { point(it) }?.map(::round7)
          }
        }
        c = c.nextSibling
      }
      if (from != null && to != null && from != to) return listOf(from, to)
    }
    return null
  }

  private fun point(pc: Element): List<Double>? {
    val lat = text(first(pc, "latitude"))?.toDoubleOrNull() ?: return null
    val lon = text(first(pc, "longitude"))?.toDoubleOrNull() ?: return null
    return listOf(lat, lon)
  }

  private fun round7(v: Double): Double = Math.round(v * 1e7) / 1e7

  // --- DOM helpers (namespace-agnostic, exact local names like the backend) -----------------

  private fun local(n: Node): String = (n.localName ?: n.nodeName).substringAfterLast(':')

  private fun all(root: Element, name: String): List<Element> {
    val out = ArrayList<Element>()
    val nodes = root.getElementsByTagNameNS("*", "*")
    for (i in 0 until nodes.length) {
      val e = nodes.item(i) as Element
      if (local(e) == name) out.add(e)
    }
    return out
  }

  private fun first(root: Element, name: String): Element? = all(root, name).firstOrNull()

  private fun text(e: Element?): String? = e?.textContent?.trim()?.takeIf { it.isNotEmpty() }

  private inline fun trySet(block: () -> Unit) {
    try { block() } catch (_: Exception) {}
  }
}

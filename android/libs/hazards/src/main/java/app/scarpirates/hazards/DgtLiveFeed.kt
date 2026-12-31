package app.scarpirates.hazards

import java.io.ByteArrayInputStream
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Parser for the DGT National Access Point live incident feeds (DATEX II SituationPublication),
 * fetched by the app itself whenever it has internet — no LAN backend needed:
 *  - DGT, all Spain except Catalonia + Basque Country: DATEX II v3 ("levelC" profile)
 *  - SCT, Catalonia: DATEX II v1.0
 *
 * Kotlin port of hazard-service/import_dgt_live.py `parse()` (same ids, types and fields, so
 * rows from the LAN backend and from this direct fetch converge on the same store rows).
 * Pure JVM (javax DOM), so it is unit-testable against the backend's sample feeds.
 */
object DgtLiveFeed {
  const val DGT_URL = "https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v37.xml"
  const val SCT_URL = "https://nap.dgt.es/datex2/sct/SituationPublication/all/content.xml"

  /** Row-id prefix per source; the sync replaces exactly the rows under one prefix. */
  const val SOURCE_DGT = "dgt-live"
  const val SOURCE_SCT = "sct-live"

  private const val XSI = "http://www.w3.org/2001/XMLSchema-instance"
  private val UTC_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")

  /** tpegDirection compass text -> degrees (DGT v3 uses e.g. "southWestBound"). */
  private val DIR_DEG = mapOf(
    "northbound" to 0, "northeastbound" to 45, "eastbound" to 90, "southeastbound" to 135,
    "southbound" to 180, "southwestbound" to 225, "westbound" to 270, "northwestbound" to 315,
  )

  /** Older than this, a feed says nothing any more about what comes and goes within hours. */
  private const val MAX_PUBLICATION_AGE_MS = 3 * 60 * 60_000L

  /** Closures and roadworks last for days or months, everything else in the feeds passes. */
  private val LASTING_TYPES = setOf(HazardType.CLOSURE, HazardType.ROADWORKS)

  /** One read of a feed: when the source wrote it (null when it doesn't say) and what is in it. */
  class Publication(val publishedMs: Long?, val hazards: List<Hazard>) {
    /** The hazards to show at [nowMs]: a feed that stands still keeps only what lasts. */
    fun current(nowMs: Long): List<Hazard> =
      if (isStale(publishedMs, nowMs)) hazards.filter { it.type in LASTING_TYPES } else hazards
  }

  /** The source stopped writing its feed, although its server still answers. */
  fun isStale(publishedMs: Long?, nowMs: Long): Boolean =
    publishedMs != null && nowMs - publishedMs > MAX_PUBLICATION_AGE_MS

  /** DATEX II situations -> hazards. Throws [IllegalArgumentException] on an unexpected feed. */
  @JvmStatic
  fun parse(xml: ByteArray, source: String, nowUtc: String): List<Hazard> = read(xml, source, nowUtc).hazards

  /** [parse] with the time of the publication. */
  fun read(xml: ByteArray, source: String, nowUtc: String): Publication {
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
      throw IllegalArgumentException("$source feed is not valid XML: ${e.message}", e)
    }
    val records = all(root, "situationRecord")
    require(records.isNotEmpty()) { "$source feed has no situationRecord elements (format changed?)" }

    val out = ArrayList<Hazard>(records.size)
    for (rec in records) {
      val rid = rec.getAttribute("id").takeIf { it.isNotBlank() } ?: continue
      // Only currently-active situations; planned/defined ones are skipped.
      val status = childText(first(rec, "validity"), "validityStatus") ?: firstText(rec, "validityStatus")
      if (status != null && !status.equals("active", ignoreCase = true)) continue

      val coord = coordinates(rec) ?: continue

      val xsi = rec.getAttributeNS(XSI, "type").substringAfterLast(':')
      val cause = first(rec, "cause")
      val causeType = childText(cause, "causeType")
      val detail = cause?.let { first(it, "detailedCauseType") }
      val detailValue = detail?.let { firstElementChild(it) }?.let { text(it) }
      val type = HazardType.fromWire(classify(xsi, causeType, detailValue, firstText(rec, "roadOrCarriagewayOrLaneManagementType")))

      val vts = first(rec, "validityTimeSpecification")
      val start = toUtc(if (vts != null) childText(vts, "overallStartTime") else firstText(rec, "overallStartTime"))
      val end = toUtc(if (vts != null) childText(vts, "overallEndTime") else firstText(rec, "overallEndTime"))

      out.add(
        Hazard(
          id = "$source-${rid.lowercase()}",
          type = type,
          lat = coord.first,
          lon = coord.second,
          heading = heading(rec),
          createdAt = start ?: nowUtc,
          expiresAt = end,
          road = road(rec),
          line = line(rec),
          severity = if (type == HazardType.TRAFFIC_JAM) jamSeverity(rec) else null,
          isBothWays = isBothWays(rec),
        )
      )
    }
    return Publication(toUtc(firstText(root, "publicationTime"))?.let(HazardTimes::parseOrNull), out)
  }

  /** roadOrCarriagewayOrLaneManagementType values that close the road (lane closures only narrow it). */
  private val CLOSED_MANAGEMENT = setOf("roadclosed", "carriagewayclosures")

  /** Same mapping as import_dgt_live._classify (wire names). */
  @JvmStatic
  @JvmOverloads
  fun classify(recordType: String?, causeType: String?, detailValue: String?, managementType: String? = null): String {
    // DGT gives closures the cause of the closure (e.g. roadMaintenance): the management type
    // says whether the road is actually closed, so it is read first.
    if ((managementType ?: "").lowercase() in CLOSED_MANAGEMENT) return "closure"
    val ct = (causeType ?: "").lowercase()
    val rt = (recordType ?: "").lowercase()
    val dv = (detailValue ?: "").lowercase()
    if (ct.isNotEmpty()) {
      when (ct) {
        "accident" -> return "accident"
        "roadmaintenance" -> return "roadworks"
        "vehicleobstruction", "obstruction", "environmentalobstruction",
        "infrastructuredamageobstruction", "generalobstruction" -> return "obstacle"
        "abnormaltraffic" -> return "traffic_jam"
        "poorenvironment" -> return "weather"
        "roadorcarriagewayorlanemanagement" -> return if ("clos" in dv) "closure" else "roadworks"
        "speedmanagement" -> return "hazard"
      }
    }
    // SCT v1 has no causeType — the xsi:type discriminator is authoritative there.
    return when (rt) {
      "maintenanceworks", "roadworks", "roadorcarriagewayorlanemanagement" -> "roadworks"
      "accident" -> "accident"
      "networkmanagement" -> "closure"
      "abnormaltraffic" -> "traffic_jam"
      "generalobstruction", "obstruction", "vehicleobstruction", "roadsideassistance" -> "obstacle"
      "poorenvironmentconditions", "poorenvironment" -> "weather"
      else -> "hazard"
    }
  }

  // --- DATEX helpers (namespace-agnostic, case-insensitive local names) -------------------

  private fun local(n: Node): String = (n.localName ?: n.nodeName).substringAfterLast(':')

  private fun all(root: Element, name: String): List<Element> {
    val out = ArrayList<Element>()
    val nodes = root.getElementsByTagNameNS("*", "*")
    for (i in 0 until nodes.length) {
      val e = nodes.item(i) as Element
      if (local(e).equals(name, ignoreCase = true)) out.add(e)
    }
    return out
  }

  private fun first(root: Element, name: String): Element? {
    val nodes = root.getElementsByTagNameNS("*", "*")
    for (i in 0 until nodes.length) {
      val e = nodes.item(i) as Element
      if (local(e).equals(name, ignoreCase = true)) return e
    }
    return null
  }

  private fun text(e: Element?): String? = e?.textContent?.trim()?.takeIf { it.isNotEmpty() }

  private fun firstText(root: Element, name: String): String? = text(first(root, name))

  private fun childText(e: Element?, name: String): String? {
    if (e == null) return null
    var c = e.firstChild
    while (c != null) {
      if (c is Element && local(c).equals(name, ignoreCase = true)) return directText(c)
      c = c.nextSibling
    }
    return null
  }

  /** Text of [e] itself, or of its `value` child (DATEX multilingual wrappers). */
  private fun directText(e: Element): String? {
    var c = e.firstChild
    val sb = StringBuilder()
    while (c != null) {
      if (c.nodeType == Node.TEXT_NODE || c.nodeType == Node.CDATA_SECTION_NODE) sb.append(c.nodeValue)
      c = c.nextSibling
    }
    return sb.toString().trim().takeIf { it.isNotEmpty() } ?: text(e)
  }

  private fun firstElementChild(e: Element): Element? {
    var c = e.firstChild
    while (c != null) {
      if (c is Element) return c
      c = c.nextSibling
    }
    return null
  }

  /** Midpoint of the record's DATEX points, or null. */
  private fun coordinates(rec: Element): Pair<Double, Double>? {
    var sLat = 0.0
    var sLon = 0.0
    var n = 0
    for (pc in all(rec, "pointCoordinates")) {
      val lat = childText(pc, "latitude")?.toDoubleOrNull() ?: continue
      val lon = childText(pc, "longitude")?.toDoubleOrNull() ?: continue
      sLat += lat; sLon += lon; n++
    }
    if (n == 0) return null
    return Pair(Math.round(sLat / n * 1e7) / 1e7, Math.round(sLon / n * 1e7) / 1e7)
  }

  private fun firstPoint(e: Element): List<Double>? {
    for (pc in all(e, "pointCoordinates")) {
      val lat = childText(pc, "latitude")?.toDoubleOrNull() ?: continue
      val lon = childText(pc, "longitude")?.toDoubleOrNull() ?: continue
      return listOf(Math.round(lat * 1e7) / 1e7, Math.round(lon * 1e7) / 1e7)
    }
    return null
  }

  /** Linear location -> [from, to] in the direction of travel (DGT v3 and SCT v1 spellings). */
  private fun line(rec: Element): List<List<Double>>? {
    for (lin in all(rec, "tpegLinearLocation")) {
      var from: List<Double>? = null
      var to: List<Double>? = null
      var c = lin.firstChild
      while (c != null) {
        if (c is Element) {
          when (local(c).lowercase()) {
            "from" -> from = firstPoint(c)
            "to" -> to = firstPoint(c)
          }
        }
        c = c.nextSibling
      }
      if (from != null && to != null && from != to) return listOf(from, to)
    }
    return null
  }

  /**
   * Catalonia says "bothWays" or a compass direction. DGT says "both", "positive" (the kilometres go up) or "negative"
   * in a field of its own; one that does not fit the kilometres of the two ends leaves it open which side is meant.
   */
  private fun isBothWays(rec: Element): Boolean? {
    val onRoad = firstText(rec, "tpegDirectionRoad")?.lowercase()
    if (onRoad == "both" || firstText(rec, "tpegDirection").equals("bothWays", ignoreCase = true)) return true
    if (onRoad == "positive" || onRoad == "negative") {
      val from = all(rec, "from").firstNotNullOfOrNull { firstText(it, "kilometerPoint") }?.toDoubleOrNull()
      val to = all(rec, "to").firstNotNullOfOrNull { firstText(it, "kilometerPoint") }?.toDoubleOrNull()
      return if (from != null && to != null && from != to && (from < to) == (onRoad == "positive")) false else null
    }
    return if (heading(rec) != null) false else null
  }

  /** Same as import_dgt_live._severity: stopped/queuing traffic is "heavy", the rest "moderate". */
  private fun jamSeverity(rec: Element): String {
    val t = (firstText(rec, "abnormalTrafficType") ?: "").lowercase()
    return if (t == "stationarytraffic" || t == "queuingtraffic") "heavy" else "moderate"
  }

  private fun road(rec: Element): String? {
    for (el in all(rec, "roadName")) (childText(el, "value") ?: directText(el))?.let { return it }
    for (el in all(rec, "roadNumber")) (childText(el, "value") ?: directText(el))?.let { return it }
    return null
  }

  private fun heading(rec: Element): Int? {
    val d = firstText(rec, "tpegDirection") ?: return null
    return DIR_DEG[d.lowercase().replace("-", "").replace(" ", "")]
  }

  /** DATEX ISO time (offset, optional fraction) -> `YYYY-MM-DDTHH:MM:SSZ`, or null. */
  @JvmStatic
  fun toUtc(s: String?): String? {
    if (s.isNullOrBlank()) return null
    return try {
      OffsetDateTime.parse(s.trim()).withOffsetSameInstant(ZoneOffset.UTC).format(UTC_FMT)
    } catch (_: Exception) {
      // No offset: DATEX times without a zone are treated as UTC (as the backend does).
      try {
        java.time.LocalDateTime.parse(s.trim()).atOffset(ZoneOffset.UTC).format(UTC_FMT)
      } catch (_: Exception) {
        null
      }
    }
  }

  private inline fun trySet(block: () -> Unit) {
    try { block() } catch (_: Exception) {}
  }
}

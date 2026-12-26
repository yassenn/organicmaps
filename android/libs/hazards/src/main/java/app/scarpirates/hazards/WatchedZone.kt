package app.scarpirates.hazards

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Stretches of road with radar checks somewhere on them: DGT INVIVE zones and official radar zones
 * ([HazardType.POSSIBLE_RADAR], whose `line` follows the road itself).
 *
 * DGT INVIVE watched zones ("tramos INVIVE": stretches watched for speed by mobile radar,
 * helicopter or drone). Stored as [HazardType.MOBILE_CAMERA] rows whose `line` runs from one end
 * of the zone to the other; the row's lat/lon is the zone's midpoint, which on a bendy road can sit
 * far off the road, so the route filter and the alerts use the two ends instead. Never painted as
 * a section (the route highlights only paint FIXED_CAMERA lines).
 *
 * What a band-drawing layer would need from a row: [isZone], [ends] (the stored `line`, first and
 * last point), [lengthM], and `road` (the DGT road reference, e.g. "N-340").
 */
object WatchedZone {
  /** Both ends of a zone must lie this close to the route for the zone to be on it. */
  const val END_CORRIDOR_METERS = 150.0

  @JvmStatic
  fun isZone(h: Hazard): Boolean = ends(h) != null

  // A danger zone with a line is a stretch too (the official Moroccan motorway radar sections);
  // without a line it stays a point.
  private fun canBeZone(type: HazardType) =
    type == HazardType.MOBILE_CAMERA || type == HazardType.POSSIBLE_RADAR || type == HazardType.DANGER_ZONE

  /**
   * A zone that holds for one direction of travel only, the way its line runs. Danger-zone
   * stretches come as one row per direction (the same two ends, the line reversed), so each
   * carriageway gets its own row and a pass brings one warning, not two.
   */
  @JvmStatic
  fun isOneWay(h: Hazard): Boolean = h.type == HazardType.DANGER_ZONE

  /** A stretch the official Moroccan list names as holding a radar somewhere: spoken as a possible radar zone. */
  @JvmStatic
  fun isRadarStretch(h: Hazard): Boolean =
    h.type == HazardType.POSSIBLE_RADAR || isMotorwaySection(h)

  /** One of the official Moroccan list's sections "on the motorway axes" (its annex 2, part 2). */
  private fun isMotorwaySection(h: Hazard): Boolean =
    h.type == HazardType.DANGER_ZONE && h.id.startsWith("ma-bo") && isZone(h)

  /**
   * The type [h] is shown, switched and spoken as. The Moroccan motorway sections are stored as
   * danger zones, but that name is for France's zones: to the driver they are possible radar zones.
   */
  @JvmStatic
  fun shownType(h: Hazard): HazardType = if (isRadarStretch(h)) HazardType.POSSIBLE_RADAR else h.type

  /** First and last point of the zone line as [lat, lon], or null when the row has no usable line. */
  @JvmStatic
  fun ends(h: Hazard): Pair<List<Double>, List<Double>>? {
    if (!canBeZone(h.type)) return null
    val line = h.line ?: return null
    // Every point must be a pair: a row whose line has a broken point is never a zone.
    if (line.size < 2 || !LineBounds.isUsable(line)) return null
    val a = line.first()
    val b = line.last()
    if (a[0] == b[0] && a[1] == b[1]) return null
    return a to b
  }

  /** Length of the stored zone line, metres (a straight chord for DGT rows: a lower bound). */
  @JvmStatic
  fun lengthM(h: Hazard): Double {
    val line = h.line ?: return 0.0
    var sum = 0.0
    for (i in 1 until line.size) sum += meters(line[i - 1][0], line[i - 1][1], line[i][0], line[i][1])
    return sum
  }

  /** Where a position lies against a line: how far off it, how far along it and which way it runs there. */
  class Projection(@JvmField val distanceM: Double, @JvmField val alongM: Double, @JvmField val bearingDeg: Double)

  /** Nearest point of [line] to a position. */
  internal fun project(line: List<List<Double>>, lat: Double, lon: Double): Projection {
    var best = Projection(Double.MAX_VALUE, 0.0, 0.0)
    var before = 0.0
    for (i in 1 until line.size) {
      val a = line[i - 1]
      val b = line[i]
      val p = project(a[0], a[1], b[0], b[1], lat, lon)
      if (p.distanceM < best.distanceM) best = Projection(p.distanceM, before + p.alongM, p.bearingDeg)
      before += meters(a[0], a[1], b[0], b[1])
    }
    return best
  }

  internal fun project(aLat: Double, aLon: Double, bLat: Double, bLon: Double, lat: Double, lon: Double): Projection {
    val perLon = 111_320.0 * cos(Math.toRadians(lat))
    val ax = (aLon - lon) * perLon
    val ay = (aLat - lat) * 111_132.0
    val dx = (bLon - aLon) * perLon
    val dy = (bLat - aLat) * 111_132.0
    val len2 = dx * dx + dy * dy
    val t = if (len2 <= 1e-9) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
    return Projection(hypot(ax + t * dx, ay + t * dy), t * hypot(dx, dy), (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0)
  }

  /**
   * Whether a position lies on [zone], from one end to the other. A zone known by its two ends only
   * has a road that bends away from the straight line between them: [bend] metres off it are allowed
   * for each metre to the nearer end, up to 2 km. A drawn line follows the road and allows none.
   */
  internal fun holds(zone: Hazard, lat: Double, lon: Double, bend: Double = 0.0): Boolean =
    ends(zone) != null && isOnLine(zone.line!!, lat, lon, bend)

  internal fun isOnLine(line: List<List<Double>>, lat: Double, lon: Double, bend: Double): Boolean {
    val off = project(line, lat, lon).distanceM
    val toEnd = minOf(meters(lat, lon, line.first()[0], line.first()[1]), meters(lat, lon, line.last()[0], line.last()[1]))
    if (toEnd <= off + 1.0) return off <= PAST_END_M // nothing of the line is nearer than its end: beyond it
    return off <= END_CORRIDOR_METERS || (line.size == 2 && off <= minOf(END_CORRIDOR_METERS + bend * toEnd, MAX_BEND_M))
  }

  /** GPS slack at a zone's ends. */
  private const val PAST_END_M = 30.0
  private const val MAX_BEND_M = 2_000.0

  /** Metres from a position to the row: to the nearest point of its line, or to its point. */
  @JvmStatic
  fun distanceM(h: Hazard, lat: Double, lon: Double): Double =
    if (ends(h) != null) project(h.line!!, lat, lon).distanceM else meters(lat, lon, h.lat, h.lon)

  // Letters (a province's or an island's, some with a second part: SG-P-, RM-A), digits, an optional
  // letter (N-340a, N-121C, N-121-C, A-403R3).
  private val REF = Regex("""\b([A-Z]{1,3}|Ma|Me)(-[A-Z])?-?(\d{1,4}(?:\.\d{1,2})?)(?:-?([A-Za-z]\d?)(?![\w-])|(?!\w))""")

  // Kilometre posts, and the European numbers signed beside a road's own: they tell no road from another.
  private val NOT_A_ROAD = setOf("KM", "PK", "E")

  // The old national roads out of Madrid: N-I to N-VI, also written N-1 to N-6.
  private val ROMAN_REF = Regex("""\bN-(VI|IV|V|III|II|I)(?:-?([A-Za-z])(?![\w-])|(?!\w))""")
  private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI")

  /**
   * Spanish road references in a text, in one spelling whatever the source's: "AP-7" for AP7,
   * "MA-13" for Ma-13, "N-121c" for N-121-C, "N-6" for N-VI, "RMA-7" for RM-A7.
   */
  @JvmStatic
  fun refsIn(text: String?): Set<String> {
    if (text.isNullOrBlank()) return emptySet()
    val out = LinkedHashSet<String>()
    for (m in REF.findAll(text)) {
      val (letters, second, number, suffix) = m.destructured
      if (letters in NOT_A_ROAD && second.isEmpty()) continue
      out.add(letters.uppercase() + second.removePrefix("-") + "-" + number + suffix.lowercase())
    }
    for (m in ROMAN_REF.findAll(text)) out.add("N-${ROMAN.indexOf(m.groupValues[1]) + 1}${m.groupValues[2].lowercase()}")
    return out
  }

  private val MOROCCAN_REF = Regex("""\b(R?[NRP]|A)[ -]?0*(\d{1,4})\b""")

  /**
   * Moroccan road references in a text. The same road is written N1 or RN1, R322 or RR322, P3503 or
   * RP3503 (national, regional and provincial roads): all become the short form.
   */
  @JvmStatic
  fun moroccanRefsIn(text: String?): Set<String> =
    if (text.isNullOrBlank()) emptySet()
    else MOROCCAN_REF.findAll(text).map { it.groupValues[1].takeLast(1) + it.groupValues[2] }.toSet()

  /** What a road's number says about a zone. */
  enum class RoadMatch { SAME, OTHER, UNKNOWN }

  /** The road numbers in [text], read the way [zone]'s country writes them. */
  internal fun refsFor(zone: Hazard, text: String?): Set<String> = if (isRadarStretch(zone)) moroccanRefsIn(text) else refsIn(text)

  /**
   * Whether [road] (a name or reference, of the road driven or of a piece of the route) is the
   * zone's road: its number is the same, or another, or nothing can tell.
   */
  @JvmStatic
  fun roadMatch(zone: Hazard, road: String?): RoadMatch = roadMatch(zone, refsFor(zone, zone.road), refsFor(zone, road))

  /**
   * [roadMatch] on numbers already read. A Moroccan motorway section lies on a motorway whether or
   * not its number is known, so a road that has numbers and none of them a motorway's (A...) is
   * another road. A motorway with another number is no proof: they have been renumbered, and the
   * phone's map can be older than the row.
   */
  internal fun roadMatch(zone: Hazard, zoneRefs: Set<String>, here: Set<String>): RoadMatch = when {
    here.isEmpty() -> RoadMatch.UNKNOWN
    zoneRefs.any { it in here } -> RoadMatch.SAME
    isMotorwaySection(zone) -> if (here.none { it.startsWith("A") }) RoadMatch.OTHER else RoadMatch.UNKNOWN
    else -> if (zoneRefs.isEmpty()) RoadMatch.UNKNOWN else RoadMatch.OTHER
  }

  /**
   * True when the driver is known to be on another road than the zone's: the current road names a
   * reference and none of them is the zone's (route on the AP-7, zone on the N-340 beside it).
   * Unknown on either side -> false: a missed warning costs more than an extra one.
   */
  @JvmStatic
  fun onOtherRoad(zone: Hazard, currentRoad: String?): Boolean = roadMatch(zone, currentRoad) == RoadMatch.OTHER

  /**
   * In free driving: the driver is on another road than [zone]'s, by the number of the road under him
   * ([HazardFix.drivenNumber]). Only for a stretch of radar checks whose own number is known, when no number
   * matches. Never:
   *  - on the zone's own drawn line, going along it: its road has got another number since;
   *  - for a short stretch, over before a wrong silence would end.
   */
  internal fun isElsewhere(zone: Hazard, fix: HazardFix): Boolean {
    val line = zone.line
    if (fix.drivenNumber == null || line == null || !hasNumberedRoad(zone)) return false
    if (roadMatch(zone, fix.drivenNumber) != RoadMatch.OTHER || lengthM(zone) < MIN_ELSEWHERE_M) return false
    if (line.size == 2) return true
    val at = project(line, fix.lat, fix.lon)
    val off = fix.headingDeg?.let { HazardRouteFilter.headingDeltaDeg(it, at.bearingDeg) } ?: 0.0
    return at.distanceM > ON_LINE_M || (off > ON_LINE_DEG && off < 180 - ON_LINE_DEG)
  }

  /** A stretch of radar checks that the number of the road driven can say something about. */
  internal fun hasNumberedRoad(zone: Hazard): Boolean =
    (zone.type == HazardType.MOBILE_CAMERA || isRadarStretch(zone)) && isZone(zone) && refsFor(zone, zone.road).isNotEmpty()

  private const val MIN_ELSEWHERE_M = 700.0
  private const val ON_LINE_M = 100.0
  private const val ON_LINE_DEG = 50.0

  internal fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dy = (lat2 - lat1) * 111_132.0
    val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
    return hypot(dx, dy)
  }
}

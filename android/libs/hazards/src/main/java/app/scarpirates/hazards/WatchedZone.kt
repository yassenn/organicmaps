package app.scarpirates.hazards

import kotlin.math.cos
import kotlin.math.hypot

/**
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
  fun isZone(h: Hazard): Boolean = h.type == HazardType.MOBILE_CAMERA && ends(h) != null

  /** First and last point of the zone line as [lat, lon], or null when the row has no usable line. */
  @JvmStatic
  fun ends(h: Hazard): Pair<List<Double>, List<Double>>? {
    if (h.type != HazardType.MOBILE_CAMERA) return null
    val line = h.line ?: return null
    if (line.size < 2) return null
    val a = line.first()
    val b = line.last()
    if (a.size < 2 || b.size < 2 || (a[0] == b[0] && a[1] == b[1])) return null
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

  private val REF = Regex("""\b([A-Z]{1,3})-?(\d{1,4})([a-z]?)\b""")

  /** Road references in a text ("AP-7", "N-340a", "Autopista AP7"), normalised to "AP-7". */
  @JvmStatic
  fun refsIn(text: String?): Set<String> =
    if (text.isNullOrBlank()) emptySet()
    else REF.findAll(text).map { "${it.groupValues[1]}-${it.groupValues[2]}${it.groupValues[3]}" }.toSet()

  /**
   * True when the driver is known to be on another road than the zone's: the current road names a
   * reference and none of them is the zone's (route on the AP-7, zone on the N-340 beside it).
   * Unknown on either side -> false: a missed warning costs more than an extra one.
   */
  @JvmStatic
  fun onOtherRoad(zone: Hazard, currentRoad: String?): Boolean {
    val zoneRefs = refsIn(zone.road)
    val here = refsIn(currentRoad)
    if (zoneRefs.isEmpty() || here.isEmpty()) return false
    return zoneRefs.none { it in here }
  }

  internal fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dy = (lat2 - lat1) * 111_132.0
    val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
    return hypot(dx, dy)
  }
}

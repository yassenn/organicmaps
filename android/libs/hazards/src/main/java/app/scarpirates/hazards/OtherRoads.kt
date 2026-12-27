package app.scarpirates.hazards

/**
 * Free driving: which stretches of radar checks around are on another road than the driver's, by its number.
 * [numberLookup] is the number of the road under the car, [aroundLookup] every number the map has around a
 * place; both read the map. Whatever is not certain is not on another road: those stretches speak.
 *
 * For the one thread that checks the fixes; only [reset] may come from any other.
 */
internal class OtherRoads(
  private val numberLookup: (HazardFix) -> String?,
  private val aroundLookup: (Double, Double) -> String?,
) {
  private val road = DrivenRoad()

  @Volatile private var isResetAsked = false

  /**
   * Whether the map writes a stretch's number at both its ends, and when that was asked, by id. Only for those
   * around, and asked again after [ON_MAP_MS]: a map may have been downloaded or changed meanwhile.
   */
  private val isOnMap = HashMap<String, Pair<Boolean, Long>>()

  /** [fix] with the zones of [around] that are on another road, and those whose own number the map just gave. */
  fun at(fix: HazardFix, accuracyM: Float?, atMs: Long, around: List<Hazard>): HazardFix {
    if (isResetAsked) {
      isResetAsked = false
      road.reset()
      isOnMap.clear()
    }
    val zones = around.filter(::hasNumber)
    val ids = zones.mapTo(HashSet()) { it.id }
    isOnMap.entries.removeAll { it.key !in ids || atMs - it.value.second !in 0..ON_MAP_MS }
    val number = road.numberAt(fix, accuracyM, atMs, zones.isNotEmpty(), numberLookup)
    val seen = road.justSeenAt(atMs)
    if (number == null && seen == null) return fix
    return fix.copy(
      elsewhere = if (number == null) emptySet() else zones.filter { isElsewhere(it, fix, number) && isNumberOnMap(it, atMs) }.mapTo(HashSet()) { it.id },
      onItsRoad = if (seen == null) emptySet() else zones.filter { WatchedZone.roadMatch(it, seen) == WatchedZone.RoadMatch.SAME }.mapTo(HashSet()) { it.id },
    )
  }

  /** A stretch of radar checks that comes with its road's number. */
  private fun hasNumber(zone: Hazard) = (zone.type == HazardType.MOBILE_CAMERA || WatchedZone.isRadarStretch(zone)) &&
    WatchedZone.isZone(zone) && WatchedZone.refsFor(zone, zone.road).isNotEmpty()

  /**
   * No number of the road under the car is [zone]'s. Never:
   *  - when a number is not read wholly: what is left of it may be the zone's;
   *  - on the zone's own drawn line, going along it: its road has got another number since;
   *  - for a short stretch, over before a wrong silence would end.
   */
  private fun isElsewhere(zone: Hazard, fix: HazardFix, number: String): Boolean {
    val line = zone.line ?: return false
    if (!DrivenRoad.isRead(number) || WatchedZone.roadMatch(zone, number) != WatchedZone.RoadMatch.OTHER || WatchedZone.lengthM(zone) < MIN_LENGTH_M) return false
    if (line.size == 2) return true
    val at = WatchedZone.project(line, fix.lat, fix.lon)
    val off = fix.headingDeg?.let { HazardRouteFilter.headingDeltaDeg(it, at.bearingDeg) } ?: 0.0
    return at.distanceM > ON_LINE_M || (off > ON_LINE_DEG && off < 180 - ON_LINE_DEG)
  }

  /**
   * The map writes the zone's number at both its ends. Where it does not, the road is renumbered or written
   * another way in the map: its number under the car would be "another" on the very road of the zone.
   */
  private fun isNumberOnMap(zone: Hazard, atMs: Long): Boolean = isOnMap.getOrPut(zone.id) { isAtBothEnds(zone) to atMs }.first

  private fun isAtBothEnds(zone: Hazard): Boolean {
    val (a, b) = WatchedZone.ends(zone) ?: return false
    val refs = WatchedZone.refsFor(zone, zone.road)
    return listOf(a, b).all { end ->
      val around = try {
        aroundLookup(end[0], end[1])
      } catch (_: Throwable) { // no native library, or a map that cannot be read
        null
      }
      WatchedZone.refsFor(zone, DrivenRoad.spelled(around)).any { it in refs }
    }
  }

  /** The road is not known any more: a route tells it, or the warnings start afresh. */
  fun reset() {
    isResetAsked = true
  }

  private companion object {
    const val MIN_LENGTH_M = 700.0
    const val ON_MAP_MS = 5 * 60_000L
    const val ON_LINE_M = 100.0
    const val ON_LINE_DEG = 50.0
  }
}

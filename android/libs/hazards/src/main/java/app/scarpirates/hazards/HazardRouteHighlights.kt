package app.scarpirates.hazards

/**
 * Stretches painted over the active car route by recolouring the route line
 * (Framework.nativeSetRouteHighlights): tramo (average-speed) camera sections in red, traffic
 * jams in red (heavy) or yellow (moderate), roadworks in orange, official radar zones in purple. Native snaps each stretch onto
 * the route and drops the ones that are off it or (sections, jams) run against its direction.
 */
internal object HazardRouteHighlights {
  /** Mirrors RouteHighlight::Kind in libs/map/route_highlights.hpp. */
  const val KIND_SECTION_CAMERA = 0
  const val KIND_HEAVY_JAM = 1
  const val KIND_MODERATE_JAM = 2
  const val KIND_ROADWORKS = 3
  const val KIND_POSSIBLE_RADAR = 4

  /** 4 coordinates per stretch (fromLat, fromLon, toLat, toLon) + its kind. */
  class Result(@JvmField val latlons: DoubleArray, @JvmField val kinds: IntArray)

  @JvmStatic
  fun empty(): Result = Result(DoubleArray(0), IntArray(0))

  /**
   * Highlights for an active route: [inView] is every hazard queried around the route, [shown]
   * the ones that passed the route filter. Stretches with a line come from [inView]: a section
   * is stored at its midpoint, which on a bend lies far off the route, so the route filter would
   * drop it; native snaps the line itself onto the route. Point jams come from [shown]. Official
   * radar zones and speed-watch stretches ([WatchedZone]) come from [shown] too, cut to the stretch [route] drives, so a route that starts or
   * ends inside one is painted exactly as far as it goes; a zone that
   * nothing proves to be on this road ([RoutePath.stretchesOn]) is warned about but not painted.
   */
  @JvmStatic
  @JvmOverloads
  fun forRoute(inView: List<Hazard>, shown: List<Hazard>, route: DoubleArray, roads: RouteRoads? = null): Result {
    val byId = LinkedHashMap<String, Hazard>()
    for (h in inView) if (h.line != null && !WatchedZone.isZone(h)) byId[h.id] = h
    val path by lazy(LazyThreadSafetyMode.NONE) { RoutePath.of(route, roads) }
    for (h in shown) {
      if (!WatchedZone.isZone(h)) byId.putIfAbsent(h.id, h)
      // One stretch per part of the route on the zone.
      else path.stretchesOn(h).forEachIndexed { k, s -> if (s.sure) byId.putIfAbsent("${h.id}#$k", path.along(h, s)) }
    }
    return build(byId.values.toList())
  }

  @JvmStatic
  fun build(hazards: List<Hazard>): Result {
    val coords = ArrayList<Double>()
    val kinds = ArrayList<Int>()
    // Stable order: native redraws the route only when the list changes.
    for (h in hazards.sortedBy { it.id }) {
      val line = h.line?.takeIf { it.size >= 2 && LineBounds.isUsable(it) }
      val kind = when (h.type) {
        // Only DGT sections carry a line; a point camera has no stretch of its own.
        HazardType.FIXED_CAMERA -> if (line != null) KIND_SECTION_CAMERA else continue
        HazardType.TRAFFIC_JAM -> if (h.severity == "heavy") KIND_HEAVY_JAM else KIND_MODERATE_JAM
        // A stretch with known ends (DGT/SCT), or a point: native paints ~300 m around it.
        HazardType.ROADWORKS -> KIND_ROADWORKS
        // Every stretch where a radar is known to be but not where: the official possible-radar
        // zones, the speed-watch stretches (DGT) and danger zones that come as a stretch, one colour.
        HazardType.POSSIBLE_RADAR, HazardType.MOBILE_CAMERA, HazardType.DANGER_ZONE -> if (line != null && WatchedZone.isZone(h)) KIND_POSSIBLE_RADAR else continue
        else -> continue
      }
      if (line != null) {
        coords.add(line.first()[0]); coords.add(line.first()[1])
        coords.add(line.last()[0]); coords.add(line.last()[1])
      } else {
        // A point (reported jam, roadworks): native paints the stretch of route around it.
        coords.add(h.lat); coords.add(h.lon); coords.add(h.lat); coords.add(h.lon)
      }
      kinds.add(kind)
    }
    return Result(coords.toDoubleArray(), kinds.toIntArray())
  }
}

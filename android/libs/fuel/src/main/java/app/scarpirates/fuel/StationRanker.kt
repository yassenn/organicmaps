package app.scarpirates.fuel

/** Whether the car can get to a station on what is in the tank, keeping the reserve. */
enum class Reach { YES, NO, UNKNOWN }

/** Everything the ranking needs; all distances in kilometres unless the name says otherwise. */
class RankRequest(
  val lat: Double,
  val lon: Double,
  /** Route as flat `[lat, lon, ...]`, or null/short when there is no route. */
  val route: DoubleArray?,
  val stations: List<FuelStation>,
  val grade: FuelGrade,
  val nowMs: Long,
  /** Range left, or null when neither the car nor the manual estimate gives one. */
  val rangeKm: Double?,
  /** Kept in the tank: a station is reachable only within range minus this. */
  val reserveKm: Double = 20.0,
  /** Litres a fill-up would take. */
  val litresToFill: Double = 40.0,
  val consumptionLPer100: Double = 6.0,
  /** How far ahead along the route stations are looked for. */
  val maxAheadKm: Double = 150.0,
  /** How far from the route a station may be. */
  val maxOffRouteKm: Double = 3.0,
  /** Search radius when there is no route. */
  val radiusKm: Double = 25.0,
  /** Stations closer than this ahead are skipped: too late to leave the road safely. */
  val minAheadKm: Double = 0.0,
)

class RankedStation(
  val station: FuelStation,
  /** Price per litre of the asked grade, or null: "No price data". */
  val price: Double?,
  /** Along the route to the point nearest the station; straight-line based without a route. */
  val distanceKm: Double,
  /** Extra driving to visit the station and come back to the route (0 without a route). */
  val detourKm: Double,
  /** On the far side of the road being driven (right-hand traffic); only known with a route. */
  val otherSide: Boolean,
  val open: OpenState,
  val reach: Reach,
  /** Price of the fill-up plus the fuel burnt on the detour, or null without a price. */
  val cost: Double?,
  /** Money saved on this fill-up against the average of the priced candidates; may be negative. */
  val saving: Double?,
  /** The price is older than a day (feed) or a week (typed in). */
  val priceOld: Boolean,
)

class RankResult(
  /** Priced, open-or-unknown, reachable-or-unknown stations, cheapest total cost first. */
  val priced: List<RankedStation>,
  /** Same filter, no price for the grade, nearest first. Listed after the priced ones. */
  val unpriced: List<RankedStation>,
  /** Closed or out-of-range stations, nearest first: shown only when nothing else is left. */
  val excluded: List<RankedStation>,
  val usedRoute: Boolean,
  /** No range known: reachability was not checked. */
  val rangeUnknown: Boolean,
) {
  val isEmpty: Boolean get() = priced.isEmpty() && unpriced.isEmpty() && excluded.isEmpty()

  /** The suggestions: up to three cheapest, then unpriced ones to fill up to three. */
  fun top(count: Int = 3): List<RankedStation> {
    val best = priced.take(count)
    return if (best.size >= count) best else best + unpriced.take(count - best.size)
  }
}

/**
 * Picks the fuel stations worth stopping at.
 *
 * With a route: stations near the route ahead of the car. Cost = price x litres to fill + the
 * fuel burnt on the detour. Without a route: stations within a radius; the drive there counts
 * as the detour.
 *
 * Distances off the road network are estimates (straight line x [ROAD_FACTOR]); the lists say
 * "about". Side of road is geometric: a station just left of the route line in right-hand
 * traffic is on the other carriageway, which costs a turn-around.
 */
object StationRanker {
  /** Straight-line to road distance. */
  const val ROAD_FACTOR = 1.3

  /** A station this close to the route line is "at the roadside". */
  private const val ROADSIDE_M = 150.0

  /** Extra distance to reach a roadside station on the other carriageway and return. */
  const val OTHER_SIDE_EXTRA_KM = 5.0

  private const val CELL_DEG = 0.05
  private const val SAMPLE_M = 2000.0
  private const val M_PER_DEG_LAT = 111_320.0

  @JvmStatic
  fun rank(request: RankRequest): RankResult {
    val route = request.route
    val candidates = if (route != null && route.size >= 4) alongRoute(request, route) else aroundPoint(request)
    val usedRoute = route != null && route.size >= 4
    return build(request, candidates, usedRoute)
  }

  /** distanceM, lateralM (straight line off the route), left-of-route flag. */
  private class Candidate(val station: FuelStation, val alongM: Double, val offM: Double, val left: Boolean)

  private fun aroundPoint(request: RankRequest): List<Candidate> {
    val limitM = request.radiusKm * 1000.0
    val out = ArrayList<Candidate>()
    for (station in request.stations) {
      val d = FuelGeo.distanceM(request.lat, request.lon, station.lat, station.lon)
      if (d.isFinite() && d <= limitM) out.add(Candidate(station, d * ROAD_FACTOR, 0.0, false))
    }
    return out
  }

  private fun alongRoute(request: RankRequest, route: DoubleArray): List<Candidate> {
    val points = route.size / 2
    // Where the car is on the route: the nearest route point.
    var start = 0
    var best = Double.MAX_VALUE
    for (i in 0 until points) {
      val d = FuelGeo.distanceM(request.lat, request.lon, route[2 * i], route[2 * i + 1])
      if (d < best) {
        best = d
        start = i
      }
    }

    val grid = HashMap<Long, MutableList<FuelStation>>()
    for (station in request.stations) {
      if (!station.lat.isFinite() || !station.lon.isFinite()) continue
      grid.getOrPut(cell(station.lat, station.lon)) { ArrayList() }.add(station)
    }
    if (grid.isEmpty()) return emptyList()

    val maxOffM = request.maxOffRouteKm * 1000.0
    val maxAheadM = request.maxAheadKm * 1000.0
    val bestByStation = HashMap<FuelStation, Candidate>()
    var travelled = 0.0
    var i = start
    while (i + 1 < points && travelled <= maxAheadM) {
      val aLat = route[2 * i]
      val aLon = route[2 * i + 1]
      val bLat = route[2 * i + 2]
      val bLon = route[2 * i + 3]
      val mPerDegLon = M_PER_DEG_LAT * Math.cos(Math.toRadians((aLat + bLat) / 2))
      val bx = (bLon - aLon) * mPerDegLon
      val by = (bLat - aLat) * M_PER_DEG_LAT
      val length = Math.sqrt(bx * bx + by * by)
      val samples = Math.max(1, Math.ceil(length / SAMPLE_M).toInt())
      var lastCell = Long.MIN_VALUE
      for (s in 0..samples) {
        val t = s.toDouble() / samples
        val key = cell(aLat + (bLat - aLat) * t, aLon + (bLon - aLon) * t)
        if (key == lastCell) continue
        lastCell = key
        for (dLat in -1..1) for (dLon in -1..1) {
          val near = grid[key + dLat * CELL_SPAN + dLon] ?: continue
          for (station in near) {
            val sx = (station.lon - aLon) * mPerDegLon
            val sy = (station.lat - aLat) * M_PER_DEG_LAT
            val u = if (length > 0.0) ((sx * bx + sy * by) / (length * length)).coerceIn(0.0, 1.0) else 0.0
            val dx = sx - bx * u
            val dy = sy - by * u
            val off = Math.sqrt(dx * dx + dy * dy)
            if (off > maxOffM) continue
            val known = bestByStation[station]
            if (known == null || off < known.offM) {
              // Cross product of the direction of travel and the way to the station: > 0 is left.
              val left = bx * sy - by * sx > 0.0
              bestByStation[station] = Candidate(station, travelled + length * u, off, left)
            }
          }
        }
      }
      travelled += length
      i++
    }
    val minAheadM = request.minAheadKm * 1000.0
    return bestByStation.values.filter { it.alongM >= minAheadM && it.alongM <= maxAheadM }
  }

  private const val CELL_SPAN = 100_000L

  private fun cell(lat: Double, lon: Double): Long =
    Math.floor(lat / CELL_DEG).toLong() * CELL_SPAN + Math.floor(lon / CELL_DEG).toLong()

  private fun build(request: RankRequest, candidates: List<Candidate>, usedRoute: Boolean): RankResult {
    val range = request.rangeKm?.takeIf { it.isFinite() && it >= 0.0 }
    val reachableKm = range?.let { Math.max(0.0, it - request.reserveKm) }
    val litres = request.litresToFill.takeIf { it.isFinite() && it > 0.0 } ?: 40.0
    val consumption = request.consumptionLPer100.takeIf { it.isFinite() && it > 0.0 } ?: 6.0

    class Row(
      val c: Candidate, val price: Double?, val distanceKm: Double, val detourKm: Double, val otherSide: Boolean,
      val open: OpenState, val reach: Reach, val cost: Double?, val old: Boolean,
    )

    val rows = candidates.map { c ->
      val station = c.station
      val otherSide = usedRoute && c.left && c.offM < ROADSIDE_M
      val offKm = c.offM / 1000.0 * ROAD_FACTOR
      // With a route: off the road and back. Without: the drive there is the whole extra trip.
      val detourKm = if (usedRoute) 2 * offKm + (if (otherSide) OTHER_SIDE_EXTRA_KM else 0.0) else c.alongM / 1000.0
      val distanceKm = c.alongM / 1000.0
      val toStationKm = if (usedRoute) distanceKm + detourKm / 2 else distanceKm
      val reach = when {
        reachableKm == null -> Reach.UNKNOWN
        toStationKm <= reachableKm -> Reach.YES
        else -> Reach.NO
      }
      val open = station.mapOpenState ?: when (station.hoursFormat) {
        HoursFormat.SPAIN_FEED -> SpanishHours.stateAt(station.hours, request.nowMs, station.province)
        else -> OpenState.UNKNOWN
      }
      val price = station.priceFor(request.grade)?.takeIf { it.isFinite() && it > 0.0 }
      val cost = price?.let { it * litres + detourKm * consumption / 100.0 * it }
      val priceTime = station.priceTimeMs
      val oldAfter = if (station.userPrice) UserPrices.OLD_MS else PriceRepository.OLD_PRICE_MS
      val old = price != null && (priceTime == null || request.nowMs - priceTime > oldAfter)
      Row(c, price, distanceKm, detourKm, otherSide, open, reach, cost, old)
    }

    val usable = rows.filter { it.reach != Reach.NO && it.open != OpenState.CLOSED }
    // Savings only make sense inside one currency; near a border the commonest one is ranked.
    val currency = usable.filter { it.cost != null }.groupingBy { it.c.station.currency }.eachCount()
      .maxByOrNull { it.value }?.key
    val comparable = usable.filter { it.cost != null && it.c.station.currency == currency }
    val average = if (comparable.size >= 2) comparable.sumOf { it.cost!! } / comparable.size else null

    fun ranked(row: Row, withSaving: Boolean) = RankedStation(
      station = row.c.station, price = row.price, distanceKm = row.distanceKm, detourKm = row.detourKm,
      otherSide = row.otherSide, open = row.open, reach = row.reach, cost = row.cost,
      saving = if (withSaving && average != null && row.cost != null) average - row.cost else null,
      priceOld = row.old,
    )

    val priced = comparable.sortedWith(compareBy({ it.cost }, { it.distanceKm })).map { ranked(it, true) }
    // Stations priced in another currency cannot be compared: they follow, nearest first, with their price.
    val otherCurrency = usable.filter { it.cost != null && it.c.station.currency != currency }
    val unpriced = (otherCurrency + usable.filter { it.cost == null })
      .sortedBy { it.distanceKm }.map { ranked(it, false) }
    val excluded = rows.filter { it.reach == Reach.NO || it.open == OpenState.CLOSED }
      .sortedBy { it.distanceKm }.map { ranked(it, false) }
    return RankResult(priced, unpriced, excluded, usedRoute, reachableKm == null)
  }
}

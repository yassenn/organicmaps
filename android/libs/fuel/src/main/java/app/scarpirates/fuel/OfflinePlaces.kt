package app.scarpirates.fuel

import java.util.Locale

/** A place read from the downloaded map. Only what the map really holds: [phone] may be empty. */
data class MapPlace(
  val kind: Kind,
  val lat: Double,
  val lon: Double,
  val name: String,
  val phone: String,
  val hours: String,
  val brand: String,
  val open: OpenState,
) {
  enum class Kind(val key: String) {
    FUEL("fuel"),
    HOSPITAL("hospital"),
    CLINIC("clinic"),
    PHARMACY("pharmacy"),
    POLICE("police"),
  }
}

/** Turns the flat answer of the map lookup into places, and map fuel stations into [FuelStation]s. */
object OfflinePlaces {
  /** Strings per place; must match `OfflinePois.FIELDS`. */
  const val FIELDS = 8

  /** A map station this close to a priced station is the same forecourt. */
  const val SAME_STATION_M = 80.0

  @JvmStatic
  fun parse(flat: Array<String>?): List<MapPlace> {
    if (flat == null) return emptyList()
    val places = ArrayList<MapPlace>(flat.size / FIELDS)
    var i = 0
    while (i + FIELDS <= flat.size) {
      val kind = MapPlace.Kind.entries.firstOrNull { it.key == flat[i] }
      val lat = flat[i + 1].toDoubleOrNull()
      val lon = flat[i + 2].toDoubleOrNull()
      if (kind != null && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 &&
        !(lat == 0.0 && lon == 0.0)
      ) {
        val open = when (flat[i + 7]) {
          "open" -> OpenState.OPEN
          "closed" -> OpenState.CLOSED
          else -> OpenState.UNKNOWN
        }
        places.add(MapPlace(kind, lat, lon, flat[i + 3].trim(), flat[i + 4].trim(), flat[i + 5].trim(), flat[i + 6].trim(), open))
      }
      i += FIELDS
    }
    return places
  }

  /** A fuel station from the map: no price, ever. [currency] is only for a price the driver types in. */
  @JvmStatic
  fun toStation(place: MapPlace, currency: String): FuelStation = FuelStation(
    id = "map:" + String.format(Locale.ROOT, "%.5f,%.5f", place.lat, place.lon),
    name = place.name.ifEmpty { place.brand },
    address = "",
    town = "",
    province = "",
    lat = place.lat,
    lon = place.lon,
    prices = emptyMap(),
    currency = currency,
    priceTimeMs = null,
    hours = place.hours,
    hoursFormat = if (place.hours.isEmpty()) HoursFormat.NONE else HoursFormat.OSM,
    source = StationSource.OFFLINE_MAP,
    mapOpenState = place.open,
  )

  /** Priced stations first; a map station is added only where no priced station stands. */
  @JvmStatic
  fun merge(priced: List<FuelStation>, fromMap: List<FuelStation>): List<FuelStation> {
    if (priced.isEmpty()) return fromMap
    if (fromMap.isEmpty()) return priced
    val cells = HashMap<Long, MutableList<FuelStation>>()
    for (station in priced) cells.getOrPut(cell(station.lat, station.lon)) { ArrayList() }.add(station)
    val merged = ArrayList<FuelStation>(priced)
    for (station in fromMap) {
      var duplicate = false
      for (dLat in -1..1) for (dLon in -1..1) {
        val near = cells[cell(station.lat + dLat * CELL_DEG, station.lon + dLon * CELL_DEG)] ?: continue
        if (near.any { FuelGeo.distanceM(it.lat, it.lon, station.lat, station.lon) <= SAME_STATION_M }) duplicate = true
      }
      if (!duplicate) merged.add(station)
    }
    return merged
  }

  /**
   * The part of the route from the point nearest the position up to [maxAheadKm] further on,
   * as flat `[lat, lon, ...]`.
   */
  @JvmStatic
  fun routeAhead(lat: Double, lon: Double, route: DoubleArray, maxAheadKm: Double): DoubleArray {
    val points = route.size / 2
    if (points < 2) return route
    var nearest = 0
    var best = Double.MAX_VALUE
    for (i in 0 until points) {
      val d = FuelGeo.distanceM(lat, lon, route[2 * i], route[2 * i + 1])
      if (d < best) {
        best = d
        nearest = i
      }
    }
    var last = nearest
    var km = 0.0
    while (last + 1 < points && km < maxAheadKm) {
      km += FuelGeo.distanceM(route[2 * last], route[2 * last + 1], route[2 * last + 2], route[2 * last + 3]) / 1000.0
      last++
    }
    return route.copyOfRange(2 * nearest, 2 * last + 2)
  }

  /**
   * Boxes `[minLat, minLon, maxLat, maxLon]` covering the route from the point nearest the
   * position up to [maxAheadKm] ahead, widened by [padKm]; one box around the position when
   * there is no route. Short boxes keep the map lookup from reading a whole country for a
   * diagonal road.
   */
  @JvmStatic
  fun boxes(lat: Double, lon: Double, route: DoubleArray?, maxAheadKm: Double, padKm: Double, radiusKm: Double): List<DoubleArray> {
    if (route == null || route.size < 4) return listOf(FuelGeo.box(lat, lon, radiusKm * 1000.0))
    val ahead = routeAhead(lat, lon, route, maxAheadKm)
    val points = ahead.size / 2
    val boxes = ArrayList<DoubleArray>()
    var box = doubleArrayOf(ahead[0], ahead[1], ahead[0], ahead[1])
    var boxKm = 0.0
    for (i in 1 until points) {
      val pLat = ahead[2 * i]
      val pLon = ahead[2 * i + 1]
      box[0] = Math.min(box[0], pLat)
      box[1] = Math.min(box[1], pLon)
      box[2] = Math.max(box[2], pLat)
      box[3] = Math.max(box[3], pLon)
      boxKm += FuelGeo.distanceM(ahead[2 * i - 2], ahead[2 * i - 1], pLat, pLon) / 1000.0
      if (boxKm >= BOX_KM && i + 1 < points) {
        boxes.add(padded(box, padKm))
        // The next box starts where this one ended, so nothing between them is missed.
        box = doubleArrayOf(pLat, pLon, pLat, pLon)
        boxKm = 0.0
      }
    }
    boxes.add(padded(box, padKm))
    return boxes
  }

  private fun padded(box: DoubleArray, padKm: Double): DoubleArray {
    val padLat = padKm / 111.0
    val midLat = (box[0] + box[2]) / 2
    val padLon = padKm / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(midLat))))
    return doubleArrayOf(box[0] - padLat, box[1] - padLon, box[2] + padLat, box[3] + padLon)
  }

  private const val CELL_DEG = 0.002 // about 220 m: larger than SAME_STATION_M
  private const val BOX_KM = 20.0

  private fun cell(lat: Double, lon: Double): Long =
    Math.floor(lat / CELL_DEG).toLong() * 1_000_003L + Math.floor(lon / CELL_DEG).toLong()
}

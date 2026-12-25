package app.scarpirates.fuel

/** Station builder shared by the tests. */
internal fun station(
  id: String,
  lat: Double,
  lon: Double,
  diesel: Double? = null,
  hours: String = "L-D: 24H",
  province: String = "28",
  priceTimeMs: Long? = 0L,
  currency: String = "EUR",
  source: StationSource = StationSource.MINISTRY_REST,
  mapOpenState: OpenState? = null,
) = FuelStation(
  id = id, name = id, address = "", town = "", province = province, lat = lat, lon = lon,
  prices = if (diesel == null) emptyMap() else mapOf(FuelGrade.DIESEL to diesel),
  currency = currency, priceTimeMs = priceTimeMs, hours = hours,
  hoursFormat = if (hours.isEmpty()) HoursFormat.NONE else HoursFormat.SPAIN_FEED,
  source = source, mapOpenState = mapOpenState,
)

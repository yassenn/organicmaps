package app.scarpirates.fuel

/** Fuel the driver buys. [key] is the stored settings value and the cache file key. */
enum class FuelGrade(val key: String) {
  DIESEL("diesel"),
  DIESEL_PREMIUM("diesel_premium"),
  PETROL_95("petrol_95"),
  PETROL_98("petrol_98"),
  LPG("lpg"),
  CNG("cng");

  companion object {
    /** Unknown or missing keys fall back to diesel, the app default. */
    @JvmStatic
    fun fromKey(key: String?): FuelGrade = entries.firstOrNull { it.key == key } ?: DIESEL
  }
}

/** Where a station row came from. */
enum class StationSource(val key: String) {
  /** Ministry REST service, one province per request. */
  MINISTRY_REST("rest"),

  /** Geoportal Gasolineras spreadsheet, all Spain in one file. */
  GEOPORTAL_FILE("xls"),

  /** Fuel station of the offline map: no price feed. */
  OFFLINE_MAP("map");

  companion object {
    fun fromKey(key: String?): StationSource = entries.firstOrNull { it.key == key } ?: OFFLINE_MAP
  }
}

enum class OpenState { OPEN, CLOSED, UNKNOWN }

/** How [FuelStation.hours] is written. */
enum class HoursFormat { NONE, SPAIN_FEED, OSM }

/**
 * One fuel station. Prices are per litre in [currency]; a grade missing from [prices] has no
 * published price. [priceTimeMs] is when that price was reported (station report time when the
 * source has one, otherwise the time of the feed), never the time we downloaded it.
 */
data class FuelStation(
  val id: String,
  val name: String,
  val address: String,
  val town: String,
  /** Two-digit Spanish province code, or "" outside the Spanish feeds. */
  val province: String,
  val lat: Double,
  val lon: Double,
  val prices: Map<FuelGrade, Double>,
  val currency: String,
  val priceTimeMs: Long?,
  val hours: String,
  val hoursFormat: HoursFormat,
  val source: StationSource,
  /** Open state worked out by the map engine for offline-map stations; null: use [hours]. */
  val mapOpenState: OpenState? = null,
  /** True when the price was typed in by the driver. */
  val userPrice: Boolean = false,
) {
  fun priceFor(grade: FuelGrade): Double? = prices[grade]
}

/** Small distance helpers shared by the ranking and the lists. Plain maths, no Android. */
object FuelGeo {
  private const val EARTH_RADIUS_M = 6_371_000.0

  @JvmStatic
  fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dLat = p2 - p1
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(p1) * Math.cos(p2) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(a)))
  }

  /** `[minLat, minLon, maxLat, maxLon]` containing the circle of [radiusM] around the point. */
  @JvmStatic
  fun box(lat: Double, lon: Double, radiusM: Double): DoubleArray {
    val dLat = Math.toDegrees(radiusM / EARTH_RADIUS_M)
    val cos = Math.cos(Math.toRadians(lat))
    val dLon = if (cos < 1e-6) 180.0 else dLat / cos
    return doubleArrayOf(
      Math.max(-90.0, lat - dLat), Math.max(-180.0, lon - dLon),
      Math.min(90.0, lat + dLat), Math.min(180.0, lon + dLon),
    )
  }
}

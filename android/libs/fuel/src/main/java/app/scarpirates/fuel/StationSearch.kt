package app.scarpirates.fuel

import android.content.Context
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.scar.OfflinePois

/** Where the driver is and what the tank holds, read on the main thread before a search. */
class SearchInput(
  val lat: Double,
  val lon: Double,
  /** Flat `[lat, lon, ...]` of the active route, or null. */
  val route: DoubleArray?,
  val reading: FuelReading?,
  /** Offline map region at the position, such as "Morocco_Southern"; null when unknown. */
  val region: String?,
)

/** A ranked station list with everything the screens must say about it. */
class StationList(
  val rank: RankResult,
  val grade: FuelGrade,
  val lat: Double,
  val lon: Double,
  val region: String?,
  /** Official prices exist for this area, but none could be loaded and none is cached. */
  val pricesUnavailable: Boolean,
  /** No price source covers this area (outside Spain): stations come from the map only. */
  val noPriceSource: Boolean,
  /** The per-province service did not answer; the 8 MB file would need the driver's yes. */
  val largeFileNeeded: Boolean,
  /** A refresh was tried and brought nothing new; cached prices are shown. */
  val refreshFailed: Boolean,
  /** Publication time of the oldest official prices used; null when there are none. */
  val pricesAsOfMs: Long?,
  val rangeKm: Double?,
  val rangeEstimated: Boolean,
)

enum class Refresh { NONE, AUTO, MANUAL }

/** Builds the station list: official prices where there are any, the offline map everywhere. */
object StationSearch {
  private const val MAP_LIMIT_PER_BOX = 150
  private const val DEFAULT_FILL_LITRES = 40.0
  private const val DEFAULT_CONSUMPTION = 6.0

  /** Too close to leave the road calmly while being guided. */
  private const val MIN_AHEAD_KM = 0.5

  /** Main thread. Null when the phone has no position yet. */
  @JvmStatic
  fun input(): SearchInput? {
    if (!FuelCenter.isCoreReady()) return null
    val location = FuelCenter.lastLocation() ?: return null
    val region = try {
      MapManager.nativeFindCountry(location.latitude, location.longitude)
    } catch (_: Throwable) {
      null
    }
    return SearchInput(location.latitude, location.longitude, FuelCenter.routePolyline(), FuelCenter.currentReading(), region)
  }

  /** Blocking (network, files, map): call on [FuelCenter.worker]. Never throws. */
  @JvmStatic
  fun run(context: Context, input: SearchInput, refresh: Refresh, allowLargeFile: Boolean): StationList {
    val settings = FuelSettings(context)
    val grade = settings.grade
    val request = RankRequest(input.lat, input.lon, input.route, emptyList(), grade, 0L, null)
    val ahead = input.route?.let { OfflinePlaces.routeAhead(input.lat, input.lon, it, request.maxAheadKm) }

    val provinces = provinces(input.lat, input.lon, input.region, ahead)

    var report: RefreshReport? = null
    val repository = FuelCenter.repository()
    if (refresh != Refresh.NONE && provinces.isNotEmpty() && repository != null && FuelNet.isOnline(context)) {
      report = try {
        repository.refresh(provinces, refresh == Refresh.MANUAL, allowLargeFile || FuelNet.isUnmetered(context))
      } catch (_: RuntimeException) {
        null
      }
    }
    val cached = try {
      repository?.cached(provinces).orEmpty()
    } catch (_: RuntimeException) {
      emptyList()
    }
    val official = cached.flatMap { it.stations }

    val currency = EmergencyNumbers.currencyFor(input.region)
    val fromMap = mapStations(input, request, currency)
    var stations = OfflinePlaces.merge(official, fromMap)
    FuelCenter.userPrices()?.let { stations = it.applyTo(stations, grade) }

    val range = rangeKm(input.reading, settings)
    val rank = StationRanker.rank(
      RankRequest(
        lat = input.lat,
        lon = input.lon,
        route = input.route,
        stations = stations,
        grade = grade,
        nowMs = System.currentTimeMillis(),
        rangeKm = range,
        reserveKm = settings.reserveKm,
        litresToFill = litresToFill(input.reading, settings),
        consumptionLPer100 = settings.consumption ?: DEFAULT_CONSUMPTION,
        minAheadKm = if (input.route != null) MIN_AHEAD_KM else 0.0,
      ),
    )
    return StationList(
      rank = rank,
      grade = grade,
      lat = input.lat,
      lon = input.lon,
      region = input.region,
      pricesUnavailable = provinces.isNotEmpty() && official.isEmpty(),
      noPriceSource = provinces.isEmpty(),
      largeFileNeeded = report?.largeFileNeeded == true,
      // Also when a refresh the driver asked for could not even start (no network).
      refreshFailed = if (report != null) report.updated.isEmpty() && report.failed.isNotEmpty()
      else refresh == Refresh.MANUAL && provinces.isNotEmpty(),
      pricesAsOfMs = cached.minOfOrNull { it.pricesAsOfMs },
      rangeKm = range,
      rangeEstimated = input.reading?.estimated == true,
    )
  }

  @JvmStatic
  fun provinces(lat: Double, lon: Double, region: String?, routeAhead: DoubleArray?): Set<String> =
    SpainProvinces.codesFor(lat, lon, region, routeAhead)

  /** Range from the car or the estimate; worked out from percent when the tank is known. */
  @JvmStatic
  fun rangeKm(reading: FuelReading?, settings: FuelSettings): Double? {
    reading?.rangeKm?.let { return it }
    val percent = reading?.percent ?: return null
    val tank = settings.tankLitres ?: return null
    val use = settings.consumption ?: return null
    return percent / 100.0 * tank / use * 100.0
  }

  private fun litresToFill(reading: FuelReading?, settings: FuelSettings): Double {
    val tank = settings.tankLitres ?: return DEFAULT_FILL_LITRES
    val percent = reading?.percent ?: return DEFAULT_FILL_LITRES
    return (tank * (100.0 - percent) / 100.0).coerceIn(5.0, tank)
  }

  private fun mapStations(input: SearchInput, request: RankRequest, currency: String): List<FuelStation> {
    val boxes = OfflinePlaces.boxes(input.lat, input.lon, input.route, request.maxAheadKm, request.maxOffRouteKm, request.radiusKm)
    val seen = HashSet<String>()
    val stations = ArrayList<FuelStation>()
    for (box in boxes) {
      val flat = try {
        OfflinePois.nativeFind(box[0], box[1], box[2], box[3], OfflinePois.KIND_FUEL, MAP_LIMIT_PER_BOX)
      } catch (_: Throwable) {
        null
      }
      for (place in OfflinePlaces.parse(flat)) {
        val station = OfflinePlaces.toStation(place, currency)
        if (seen.add(station.id)) stations.add(station)
      }
    }
    return stations
  }
}

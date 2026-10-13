package app.scarpirates.nearby

import java.util.Locale

/** How the gas-station list is ordered (Waze has the same distance/price toggle). */
enum class FuelSort {
    DISTANCE,
    PRICE,
}

/** A station plus its distance from the search origin. */
data class FuelStationWithDistance(val station: FuelStation, val distanceMeters: Double) {
    /** Distance as the UI renders it: metres below 1 km, otherwise km with one decimal. */
    val distanceLabel: String
        get() = if (distanceMeters < 1000) "${distanceMeters.toInt()} m"
        else String.format(Locale.US, "%.1f km", distanceMeters / 1000)
}

/** An SOS provider plus its distance from the search origin. */
data class SosProviderWithDistance(val provider: SosProvider, val distanceMeters: Double) {
    val distanceLabel: String
        get() = if (distanceMeters < 1000) "${distanceMeters.toInt()} m"
        else String.format(Locale.US, "%.1f km", distanceMeters / 1000)
}

/**
 * The query rules of the nearby layer, as pure functions over a list of rows.
 *
 * Keeping this free of Android and of the store makes the ordering and the
 * "no price" rule unit-testable, and lets the map layer and the list screens
 * share exactly one implementation.
 */
object NearbySearch {
    /**
     * Fuel stations within [radiusMeters] of the origin.
     *
     * Sort rules:
     * - [FuelSort.DISTANCE] — nearest first.
     * - [FuelSort.PRICE] — cheapest [cheapestOf] first, then nearest; a station
     *   with no price for [cheapestOf] is *kept* and listed after the priced ones,
     *   because "no price data" is not "not a station".
     */
    @JvmStatic
    @JvmOverloads
    fun fuelNearby(
        stations: List<FuelStation>,
        originLat: Double,
        originLon: Double,
        radiusMeters: Double,
        sort: FuelSort = FuelSort.DISTANCE,
        cheapestOf: FuelType = FuelType.EURO95,
    ): List<FuelStationWithDistance> {
        val within = withFuelDistance(stations, originLat, originLon)
            .filter { it.distanceMeters <= radiusMeters }

        return when (sort) {
            FuelSort.DISTANCE -> within.sortedBy { it.distanceMeters }
            FuelSort.PRICE -> within.sortedWith(
                compareBy(
                    { it.station.priceFor(cheapestOf) == null },
                    { it.station.priceFor(cheapestOf) ?: 0.0 },
                    { it.distanceMeters },
                ),
            )
        }
    }

    /** SOS providers within [radiusMeters] of the origin, nearest first. */
    @JvmStatic
    fun sosNearby(
        providers: List<SosProvider>,
        originLat: Double,
        originLon: Double,
        radiusMeters: Double,
    ): List<SosProviderWithDistance> =
        withSosDistance(providers, originLat, originLon)
            .filter { it.distanceMeters <= radiusMeters }
            .sortedBy { it.distanceMeters }

    /**
     * Every valid station, nearest first, with no radius cut — the map layer paints
     * a viewport and then takes the closest [limit] of these.
     */
    @JvmStatic
    fun fuelByDistance(
        stations: List<FuelStation>,
        originLat: Double,
        originLon: Double,
    ): List<FuelStationWithDistance> = withFuelDistance(stations, originLat, originLon).sortedBy { it.distanceMeters }

    /** See [fuelByDistance]. */
    @JvmStatic
    fun sosByDistance(
        providers: List<SosProvider>,
        originLat: Double,
        originLon: Double,
    ): List<SosProviderWithDistance> =
        withSosDistance(providers, originLat, originLon).sortedBy { it.distanceMeters }

    private fun withFuelDistance(
        stations: List<FuelStation>,
        originLat: Double,
        originLon: Double,
    ): List<FuelStationWithDistance> {
        if (!originLat.isFinite() || !originLon.isFinite()) return emptyList()
        return stations.asSequence()
            .filter { it.isValid && it.lat.isFinite() && it.lon.isFinite() }
            .map { FuelStationWithDistance(it, Geo.distanceMeters(originLat, originLon, it.lat, it.lon)) }
            .filter { it.distanceMeters.isFinite() }
            .toList()
    }

    private fun withSosDistance(
        providers: List<SosProvider>,
        originLat: Double,
        originLon: Double,
    ): List<SosProviderWithDistance> {
        if (!originLat.isFinite() || !originLon.isFinite()) return emptyList()
        return providers.asSequence()
            .filter { it.isValid && it.lat.isFinite() && it.lon.isFinite() }
            .map { SosProviderWithDistance(it, Geo.distanceMeters(originLat, originLon, it.lat, it.lon)) }
            .filter { it.distanceMeters.isFinite() }
            .toList()
    }
}
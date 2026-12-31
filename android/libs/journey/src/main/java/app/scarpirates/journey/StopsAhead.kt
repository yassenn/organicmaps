package app.scarpirates.journey

import app.organicmaps.sdk.scar.OfflinePois
import kotlin.math.abs

/** What a stop on the way has. The order is the one the icons are shown in. */
enum class Service(val kind: Int) {
    FUEL(OfflinePois.KIND_FUEL),
    CHARGING(OfflinePois.KIND_CHARGING),
    RESTAURANT(OfflinePois.KIND_RESTAURANT),
    FAST_FOOD(OfflinePois.KIND_FAST_FOOD),
    CAFE(OfflinePois.KIND_CAFE),
    PARKING(OfflinePois.KIND_PARKING),
}

/** One place of the offline map. */
data class MapPlace(
    val kind: Int,
    val lat: Double,
    val lon: Double,
    val name: String,
    val isClosedNow: Boolean = false,
)

/** A place to stop at beside the route, with everything that is there together. */
data class RouteStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val alongM: Double,
    val services: Set<Service>,
    /** A service or rest area of a motorway, with an exit of its own. */
    val isServiceArea: Boolean,
    val isRestArea: Boolean,
    /** On the side of the oncoming traffic. */
    val isOtherSide: Boolean,
    val isClosedNow: Boolean,
) {
    fun matches(filter: StopFilter) = filter.services.isEmpty() || services.any { it in filter.services } ||
        filter == StopFilter.PARKING && (isServiceArea || isRestArea)
}

enum class StopFilter(val services: Set<Service>) {
    ALL(emptySet()),
    FUEL(setOf(Service.FUEL, Service.CHARGING)),
    FOOD(setOf(Service.RESTAURANT, Service.FAST_FOOD, Service.CAFE)),
    PARKING(setOf(Service.PARKING)),
}

/** Finds the places to stop at on the next stretch of the route in the maps on the phone. */
object StopsAhead {
    const val AHEAD_M = 60_000.0
    const val PARKING_AHEAD_M = 1_500.0
    private const val BOX_M = 5_000.0
    private const val MAX_OFFSET_M = 400.0
    private const val MAX_PER_BOX = 200

    /** What belongs to a service area lies within this distance of its middle. */
    private const val AREA_M = 400.0
    private const val SAME_PLACE_M = 80.0

    /** Closer than this the map cannot tell the side of the road. */
    private const val SIDE_KNOWN_M = 8.0
    private const val JUST_PASSED_M = 150.0

    private const val AREAS = OfflinePois.KIND_MOTORWAY_SERVICES or OfflinePois.KIND_REST_AREA
    private val ALL_KINDS = Service.entries.fold(AREAS) { mask, service -> mask or service.kind }
    private val GROUPS = listOf(
        AREAS,
        OfflinePois.KIND_FUEL or OfflinePois.KIND_CHARGING,
        OfflinePois.KIND_RESTAURANT or OfflinePois.KIND_FAST_FOOD or OfflinePois.KIND_CAFE,
        OfflinePois.KIND_PARKING,
    )

    /** The words of kKinds in OfflinePoisJni.cpp. */
    private val KINDS = mapOf(
        "fuel" to OfflinePois.KIND_FUEL,
        "charging_station" to OfflinePois.KIND_CHARGING,
        "restaurant" to OfflinePois.KIND_RESTAURANT,
        "fast_food" to OfflinePois.KIND_FAST_FOOD,
        "cafe" to OfflinePois.KIND_CAFE,
        "parking" to OfflinePois.KIND_PARKING,
        "services" to OfflinePois.KIND_MOTORWAY_SERVICES,
        "rest_area" to OfflinePois.KIND_REST_AREA,
    )

    /** Countries and islands that drive on the left, as the map regions are named. */
    private val LEFT_HAND = setOf(
        "UK", "United Kingdom", "Ireland", "Malta", "Cyprus", "Isle of Man", "Jersey", "Guernsey", "Australia",
        "New Zealand", "Japan", "India", "Pakistan", "Bangladesh", "Sri Lanka", "Nepal", "Thailand", "Malaysia",
        "Singapore", "Indonesia", "South Africa", "Namibia", "Botswana", "Zimbabwe", "Zambia", "Mozambique",
        "Malawi", "Tanzania", "Kenya", "Uganda", "Mauritius", "Jamaica",
    )

    fun isLeftHandTraffic(region: String?): Boolean = region != null && region.substringBefore('_') in LEFT_HAND

    /** Reads the maps: not for the main thread. */
    fun find(route: RouteLine, currentM: Double, aheadM: Double, isLeftHandTraffic: Boolean): List<RouteStop> =
        group(read(route, currentM, aheadM, ALL_KINDS), route, currentM, aheadM, isLeftHandTraffic)

    /** Public parkings around the destination, the closest to it first. Reads the maps: not for the main thread. */
    fun parkingsNear(lat: Double, lon: Double, radiusM: Double): List<MapPlace> {
        val box = RouteLine.Box().apply {
            add(lat, lon)
            grow(radiusM)
        }
        val at = RouteLine(doubleArrayOf(lat, lon, lat, lon))
        return places(box, OfflinePois.KIND_PARKING)
            .mapNotNull { place -> at.project(place.lat, place.lon, radiusM)?.let { place to it.offsetM } }
            .sortedBy { it.second }
            .map { it.first }
    }

    private fun read(route: RouteLine, currentM: Double, aheadM: Double, kinds: Int): List<MapPlace> =
        route.boxes(currentM, currentM + aheadM, BOX_M, MAX_OFFSET_M).flatMap { places(it, kinds) }.distinct()

    private fun places(box: RouteLine.Box, kinds: Int): List<MapPlace> {
        // Each group has its own limit: in a town the restaurants alone would leave out the fuel stations.
        return GROUPS.map { it and kinds }.filter { it != 0 }.flatMap { mask ->
            parse(OfflinePois.nativeFind(box.minLat, box.minLon, box.maxLat, box.maxLon, mask, MAX_PER_BOX))
        }
    }

    internal fun parse(values: Array<String>): List<MapPlace> =
        (0..values.size - OfflinePois.FIELDS step OfflinePois.FIELDS).mapNotNull { i ->
            val kind = KINDS[values[i]] ?: return@mapNotNull null
            val lat = values[i + 1].toDoubleOrNull() ?: return@mapNotNull null
            val lon = values[i + 2].toDoubleOrNull() ?: return@mapNotNull null
            val name = values[i + 3].ifBlank { values[i + 6] }
            MapPlace(kind, lat, lon, name.trim(), values[i + 7] == "closed")
        }

    /** How far off the route a place of this kind may be to be on the way. */
    private fun reachM(kind: Int) = when (kind) {
        OfflinePois.KIND_MOTORWAY_SERVICES, OfflinePois.KIND_REST_AREA -> MAX_OFFSET_M
        OfflinePois.KIND_FUEL, OfflinePois.KIND_CHARGING -> 200.0
        else -> 120.0
    }

    private class Found(val place: MapPlace, val at: RouteLine.Place)

    internal fun group(
        places: List<MapPlace>,
        route: RouteLine,
        currentM: Double,
        aheadM: Double,
        isLeftHandTraffic: Boolean,
    ): List<RouteStop> {
        val found = places.mapNotNull { place ->
            route.project(place.lat, place.lon, MAX_OFFSET_M, currentM - JUST_PASSED_M, currentM + aheadM)
                ?.let { Found(place, it) }
        }
        val areas = found.filter { it.place.kind and AREAS != 0 }
        val rest = found.filterTo(ArrayList()) { it.place.kind and AREAS == 0 }
        val stops = ArrayList<RouteStop>()

        fun isOtherSide(at: RouteLine.Place) = at.offsetM > SIDE_KNOWN_M && at.isLeft != isLeftHandTraffic

        fun add(anchor: Found, members: List<Found>) {
            if (anchor.at.alongM <= currentM) return
            val all = members + anchor
            stops += RouteStop(
                name = anchor.place.name.ifEmpty { members.firstOrNull { it.place.name.isNotEmpty() }?.place?.name.orEmpty() },
                lat = anchor.place.lat,
                lon = anchor.place.lon,
                alongM = anchor.at.alongM,
                services = Service.entries.filterTo(LinkedHashSet()) { s -> all.any { it.place.kind == s.kind } },
                isServiceArea = anchor.place.kind == OfflinePois.KIND_MOTORWAY_SERVICES,
                isRestArea = anchor.place.kind == OfflinePois.KIND_REST_AREA,
                isOtherSide = isOtherSide(anchor.at),
                isClosedNow = anchor.place.isClosedNow,
            )
        }

        // Every place goes to the closest area. An area often lies on both sides of a motorway, and only one of the
        // two can be reached: what belongs to the other one goes with it.
        val members = areas.associateWith { ArrayList<Found>() }
        rest.removeAll { place ->
            val area = areas.filter { near(it, place, AREA_M) && it.at.isLeft == place.at.isLeft }
                .minByOrNull { abs(it.at.alongM - place.at.alongM) }
            if (area != null) members.getValue(area) += place
            area != null
        }
        for ((area, inside) in members) if (!isOtherSide(area.at)) add(area, inside)

        rest.removeAll { it.at.offsetM > reachM(it.place.kind) }
        rest.sortWith(compareBy({ Service.entries.first { s -> s.kind == it.place.kind }.anchorOrder() }, { it.at.alongM }))
        while (rest.isNotEmpty()) {
            val anchor = rest.removeAt(0)
            // The café of a fuel station is one stop with it; two restaurants side by side are two.
            val together = if (anchor.place.kind == OfflinePois.KIND_FUEL || anchor.place.kind == OfflinePois.KIND_CHARGING) {
                rest.filter { near(anchor, it, SAME_PLACE_M) && it.at.isLeft == anchor.at.isLeft }
            } else {
                emptyList()
            }
            rest.removeAll(together.toSet())
            add(anchor, together)
        }
        return stops.sortedBy { it.alongM }
    }

    private fun Service.anchorOrder() = if (this == Service.FUEL) 0 else if (this == Service.CHARGING) 1 else 2

    private fun near(a: Found, b: Found, meters: Double) =
        abs(a.at.alongM - b.at.alongM) <= meters && abs(a.at.offsetM - b.at.offsetM) <= meters
}

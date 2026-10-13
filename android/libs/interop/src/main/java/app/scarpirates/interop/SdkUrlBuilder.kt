package app.scarpirates.interop

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Builds the `om://` API URLs the app's native parser (`libs/map/mwm_url.cpp`) understands, for the
 * automation surface (SCA-149 wave 2).
 *
 * Pure (String out, no `android.net.Uri`) so it is unit-testable on the JVM. Route URLs use the
 * parser's fixed, mandatory key order `sll,saddr,dll,daddr,type` — all five keys must be present in
 * that order, so the builder always emits them.
 */
object SdkUrlBuilder {
    /** Zoom applied to a point shown via [point], mirroring the deep-link/shared-location zoom. */
    const val DEFAULT_VIEW_ZOOM: Int = 16

    /**
     * Placeholder origin for a destination-only route. Matches the wave-1 `WazeInterop` convention:
     * `0,0` in `sll` means "start from the user's position".
     */
    const val CURRENT_LOCATION: String = "0,0"

    /**
     * @return an `om://route` URL, or `null` when either coordinate is out of range.
     */
    fun route(originLat: Double, originLon: Double, destLat: Double, destLon: Double, destinationName: String?): String? {
        if (!isValidLatLon(originLat, originLon) || !isValidLatLon(destLat, destLon))
            return null
        return routeUrl("$originLat,$originLon", destLat, destLon, destinationName)
    }

    /**
     * @return an `om://route` URL starting at the user's position, or `null` when the destination is
     *         out of range.
     */
    fun routeFromCurrentLocation(destLat: Double, destLon: Double, destinationName: String?): String? {
        if (!isValidLatLon(destLat, destLon))
            return null
        return routeUrl(CURRENT_LOCATION, destLat, destLon, destinationName)
    }

    /**
     * @return an `om://search` URL, or `null` when [query] is blank.
     */
    fun search(query: String?): String? {
        val trimmed = query?.trim().orEmpty()
        if (trimmed.isEmpty())
            return null
        return "om://search?query=" + encode(trimmed)
    }

    /**
     * @return an `om://map` URL for a single point, or `null` when the coordinate is out of range.
     */
    fun point(lat: Double, lon: Double, name: String?): String? {
        if (!isValidLatLon(lat, lon))
            return null
        val sb = StringBuilder("om://map?ll=").append(lat).append(',').append(lon)
        if (!name.isNullOrBlank())
            sb.append("&n=").append(encode(name))
        return sb.append("&z=").append(DEFAULT_VIEW_ZOOM).toString()
    }

    private fun routeUrl(sourceLatLon: String, destLat: Double, destLon: Double, destinationName: String?): String =
        "om://route?sll=$sourceLatLon&saddr=&dll=$destLat,$destLon&daddr=" +
            encode(destinationName.orEmpty()) + "&type=vehicle"

    private fun isValidLatLon(lat: Double, lon: Double): Boolean =
        !lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
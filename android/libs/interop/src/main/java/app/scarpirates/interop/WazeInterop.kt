package app.scarpirates.interop

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Clean-room normalizer for the inbound Waze/Google deep-link surface (SCA-138 §4.3) into Organic
 * Maps' own API URL grammar (`om://…`, parsed by `libs/map/mwm_url.cpp`).
 *
 * Only the *public link contract* is matched so that a shared Waze/Google link can open in this
 * app. No Waze code, assets, strings, icons or resources are used, and no `*.waze.com` endpoint is
 * ever contacted. See the SCA-149 `plan` document for the full deep-link matrix and rationale.
 *
 * The API is deliberately pure (String in / String out, no `android.net.Uri`) so it is unit-testable
 * on the JVM and reusable from Java call sites via [WazeInterop.INSTANCE].
 */
object WazeInterop {
    /** Default zoom applied to a shared point/`ll` link, mirroring Waze's location-preview zoom. */
    private const val DEFAULT_VIEW_ZOOM = 16

    /** Placeholder origin for a destination-only navigation link; OM snaps it to the user position. */
    private const val PLACEHOLDER_ORIGIN = "0,0"

    /** Web hosts whose links carry the Waze/Google "open in maps" contract. */
    private val WEB_HOSTS = setOf(
        "waze.com",
        "www.waze.com",
        "beta.waze.com",
        "maps.google.com",
        "www.google.com",
        "google.com",
    )

    /**
     * @return an `om://` API URL for a recognized Waze/Google link, or `null` when [rawUri] is not
     * part of the parity surface (callers keep their existing handling in that case).
     */
    @JvmStatic
    fun normalize(rawUri: String?): String? {
        val uri = rawUri?.trim().orEmpty()
        val colon = uri.indexOf(':')
        if (colon <= 0)
            return null

        val scheme = uri.substring(0, colon).lowercase()
        val rest = uri.substring(colon + 1).removePrefix("//")

        return when (scheme) {
            "waze" -> normalizeWazeStyle(queryOf(rest))
            "google.navigation" -> normalizeGoogleNavigation(queryOf(rest))
            "google.maps" -> normalizeGoogleMaps(queryOf(rest))
            "http", "https" -> normalizeWeb(rest)
            else -> null
        }
    }

    /** `waze://?q=…`, `waze://?ll=lat,lon[&n=NAME][&navigate=yes]`. */
    private fun normalizeWazeStyle(query: String): String? {
        val params = parseParams(query)
        val navigate = params["navigate"]?.equals("yes", ignoreCase = true) == true
        val name = params["n"] ?: params["name"]

        params["ll"]?.let { ll ->
            val coords = parseLatLon(ll) ?: return null
            return if (navigate) routeUrl(coords, name) else mapUrl(coords, name)
        }

        val q = params["q"] ?: return null
        if (navigate) {
            val coords = parseLatLon(q)
            if (coords != null)
                return routeUrl(coords, name)
        }
        return searchUrl(q)
    }

    /** `google.navigation:q=lat,lon` (navigate) or `google.navigation:q=address` (search). */
    private fun normalizeGoogleNavigation(query: String): String? {
        val q = parseParams(query)["q"] ?: return null
        val coords = parseLatLon(q)
        return if (coords != null) routeUrl(coords, null) else searchUrl(q)
    }

    /** `google.maps:…`, `maps.google.com/maps…`, `google.com/maps/dir…`. */
    private fun normalizeGoogleMaps(query: String): String? {
        val params = parseParams(query)
        params["daddr"]?.let { daddr ->
            val coords = parseLatLon(daddr)
            return if (coords != null) routeUrl(coords, params["dname"]) else searchUrl(daddr)
        }
        params["q"]?.let { return searchUrl(it) }
        params["ll"]?.let { ll ->
            val coords = parseLatLon(ll) ?: return null
            return mapUrl(coords, params["n"])
        }
        return null
    }

    /** `https://<host>/…` — only the Waze/Google map hosts are part of the contract. */
    private fun normalizeWeb(rest: String): String? {
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        if (host !in WEB_HOSTS)
            return null
        return when {
            host.endsWith("google.com") -> normalizeGoogleMaps(queryOf(rest))
            else -> normalizeWazeStyle(queryOf(rest))
        }
    }

    /** Extracts the `k=v&…` query string from a URI remainder that may or may not start with `?`. */
    private fun queryOf(rest: String): String {
        val q = rest.indexOf('?')
        if (q >= 0)
            return rest.substring(q + 1).substringBefore('#')
        // No '?' separator (e.g. `google.navigation:q=…`): the remainder *is* the query, unless it
        // is a path (contains '/') in which case there is no query.
        return if (rest.contains('/')) "" else rest
    }

    private fun parseParams(query: String): Map<String, String> {
        if (query.isEmpty())
            return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty())
                continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) pair.substring(0, eq) else pair
            val value = if (eq >= 0) pair.substring(eq + 1) else ""
            out[decode(key).lowercase()] = decode(value)
        }
        return out
    }

    private fun parseLatLon(value: String): Pair<Double, Double>? {
        val comma = value.indexOf(',')
        if (comma <= 0)
            return null
        val lat = value.substring(0, comma).trim().toDoubleOrNull() ?: return null
        val lon = value.substring(comma + 1).trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0)
            return null
        return lat to lon
    }

    private fun mapUrl(coords: Pair<Double, Double>, name: String?): String {
        val (lat, lon) = coords
        val sb = StringBuilder("om://map?ll=").append(lat).append(',').append(lon)
        if (!name.isNullOrBlank())
            sb.append("&n=").append(encode(name))
        return sb.append("&z=").append(DEFAULT_VIEW_ZOOM).toString()
    }

    private fun searchUrl(query: String): String = "om://search?query=" + encode(query)

    /**
     * True when a parsed route origin is the placeholder emitted by [routeUrl] for a
     * destination-only navigation link (Waze/Google carry no origin). Callers must resolve such an
     * origin to the user's current position — routing from `(0,0)` fails as an open-ocean start
     * (SCA-151 QA finding).
     */
    @JvmStatic
    fun isPlaceholderOrigin(lat: Double, lon: Double): Boolean = lat == 0.0 && lon == 0.0

    private fun routeUrl(coords: Pair<Double, Double>, name: String?): String {
        val (lat, lon) = coords
        // Param order is fixed and all five keys are required by the native parser:
        // sll,saddr,dll,daddr,type (libs/map/mwm_url.cpp).
        return "om://route?sll=$PLACEHOLDER_ORIGIN&saddr=&dll=$lat,$lon&daddr=" +
            encode(name.orEmpty()) + "&type=vehicle"
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    /** Any app or web page can send a link: a '%' that is no escape stands for itself instead of throwing. */
    private fun decode(value: String): String =
        URLDecoder.decode(value.replace(STRAY_PERCENT, "%25"), StandardCharsets.UTF_8.name())

    private val STRAY_PERCENT = Regex("%(?![0-9a-fA-F]{2})")
}

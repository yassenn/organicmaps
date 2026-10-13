package app.scarpirates.interop

/**
 * Executes the automation surface requests: validate, build the `om://` API URL, hand it to the
 * [SdkLauncher]. Deliberately free of Android types so every capability is unit-testable on the JVM;
 * [SdkService] supplies the real launcher.
 */
class SdkRequestHandler(private val launcher: SdkLauncher) {
    /** Receives a ready-to-open `om://` URL. In production this starts the deep-link activity. */
    fun interface SdkLauncher {
        fun launch(url: String)
    }

    fun openRoute(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        destinationName: String?,
    ): Int {
        val url = SdkUrlBuilder.route(originLat, originLon, destLat, destLon, destinationName)
            ?: return SdkContract.STATUS_INVALID_ARGUMENTS
        launcher.launch(url)
        return SdkContract.STATUS_OK
    }

    fun openRouteFromCurrentLocation(destLat: Double, destLon: Double, destinationName: String?): Int {
        val url = SdkUrlBuilder.routeFromCurrentLocation(destLat, destLon, destinationName)
            ?: return SdkContract.STATUS_INVALID_ARGUMENTS
        launcher.launch(url)
        return SdkContract.STATUS_OK
    }

    fun search(query: String?): Int {
        val url = SdkUrlBuilder.search(query) ?: return SdkContract.STATUS_INVALID_ARGUMENTS
        launcher.launch(url)
        return SdkContract.STATUS_OK
    }

    fun showPoint(lat: Double, lon: Double, name: String?): Int {
        val url = SdkUrlBuilder.point(lat, lon, name) ?: return SdkContract.STATUS_INVALID_ARGUMENTS
        launcher.launch(url)
        return SdkContract.STATUS_OK
    }
}
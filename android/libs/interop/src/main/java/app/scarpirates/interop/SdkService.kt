package app.scarpirates.interop

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder

/**
 * Exported bound service implementing [ISdkService] (SCA-149 wave 2).
 *
 * Guarded by `app.scarpirates.interop.permission.BIND_SDK_SERVICE` (see the module manifest and
 * INTEROP-SDK.md). Requests are turned into `om://` API URLs and opened through the app's existing
 * deep-link path (`Factory.UrlProcessor`), so offline behaviour and all rendering/routing logic are
 * exactly the ones the app already uses — this class never talks to the network.
 */
class SdkService : Service() {
    private val handler = SdkRequestHandler { url -> launchDeepLink(url) }

    private val binder = object : ISdkService.Stub() {
        override fun getApiVersion(): Int = SdkContract.API_VERSION

        override fun openRoute(
            originLat: Double,
            originLon: Double,
            destLat: Double,
            destLon: Double,
            destinationName: String?,
        ): Int = handler.openRoute(originLat, originLon, destLat, destLon, destinationName)

        override fun openRouteFromCurrentLocation(destLat: Double, destLon: Double, destinationName: String?): Int =
            handler.openRouteFromCurrentLocation(destLat, destLon, destinationName)

        override fun search(query: String?): Int = handler.search(query)

        override fun showPoint(lat: Double, lon: Double, name: String?): Int = handler.showPoint(lat, lon, name)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun launchDeepLink(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }
}
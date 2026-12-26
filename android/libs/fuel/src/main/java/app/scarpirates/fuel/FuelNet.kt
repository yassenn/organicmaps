package app.scarpirates.fuel

import android.content.Context
import android.net.ConnectivityManager
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Plain HTTPS GET with short time-outs. Sends nothing about the driver: no position, no ids. */
class AndroidFuelHttp : FuelHttp {
  override fun get(url: String, accept: String?, maxBytes: Int): ByteArray? {
    var connection: HttpURLConnection? = null
    return try {
      connection = URL(url).openConnection() as HttpURLConnection
      connection.connectTimeout = CONNECT_MS
      connection.readTimeout = READ_MS
      connection.instanceFollowRedirects = true
      connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) FuelPrices")
      if (accept != null) connection.setRequestProperty("Accept", accept)
      if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
      if (connection.contentLength > maxBytes) return null
      connection.inputStream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
          val n = input.read(buffer)
          if (n < 0) break
          if (out.size() + n > maxBytes) return null
          out.write(buffer, 0, n)
        }
        out.toByteArray()
      }
    } catch (_: Exception) {
      null
    } catch (_: OutOfMemoryError) {
      null
    } finally {
      connection?.disconnect()
    }
  }

  private companion object {
    const val CONNECT_MS = 10_000
    const val READ_MS = 20_000
  }
}

object FuelNet {
  @JvmStatic
  @Suppress("DEPRECATION") // activeNetworkInfo is the one call that works from API 21 up.
  fun isOnline(context: Context): Boolean = try {
    manager(context)?.activeNetworkInfo?.isConnected == true
  } catch (_: RuntimeException) {
    false
  }

  /** Wi-Fi or another connection the phone does not count as metered. */
  @JvmStatic
  fun isUnmetered(context: Context): Boolean = try {
    isOnline(context) && manager(context)?.isActiveNetworkMetered == false
  } catch (_: RuntimeException) {
    false
  }

  private fun manager(context: Context): ConnectivityManager? =
    context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
}

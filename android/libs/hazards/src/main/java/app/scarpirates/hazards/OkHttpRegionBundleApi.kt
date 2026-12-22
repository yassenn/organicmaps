package app.scarpirates.hazards

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * `GET /bundles/{region_id}` on the hazard backend (API.md), conditional on the cached
 * ETag. Every failure is a typed result: the app never depends on the backend.
 */
class OkHttpRegionBundleApi(private val baseUrl: String) : RegionBundleApi {
  private val client = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build()

  override fun fetch(regionId: String, etag: String?): BundleFetchResult {
    val url = baseUrl.trimEnd('/').toHttpUrlOrNull()?.newBuilder()
      ?.addPathSegment("bundles")
      ?.addPathSegment(regionId) // encodes spaces and apostrophes in region ids
      ?.build()
      ?: return BundleFetchResult.Failure("bad backend URL")
    val request = Request.Builder().url(url).apply { if (etag != null) header("If-None-Match", etag) }.build()
    val response = try {
      client.newCall(request).execute()
    } catch (e: Exception) {
      return BundleFetchResult.Failure("bundle fetch failed: ${e.message}")
    }
    response.use { resp ->
      return when {
        resp.code == 304 -> BundleFetchResult.NotModified
        resp.code == 404 -> BundleFetchResult.NotFound
        !resp.isSuccessful -> BundleFetchResult.Failure("bundle fetch HTTP ${resp.code}")
        else -> try {
          val bytes = resp.body?.bytes() ?: return BundleFetchResult.Failure("bundle fetch: empty body")
          BundleFetchResult.Downloaded(bytes, resp.header("ETag"), resp.header("X-Bundle-Version"))
        } catch (e: IOException) {
          BundleFetchResult.Failure("bundle fetch: connection lost while reading (${e.message})")
        }
      }
    }
  }
}

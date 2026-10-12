package app.scarpirates.hazards

import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * OkHttp client for the hazard backend on the LAN (plain HTTP, no auth —
 * API.md v2). The base URL comes from settings, e.g. `http://192.168.1.23:8070`.
 * The whole class is a thin mapper: every failure becomes a typed result —
 * the app must never crash because the backend is unreachable.
 */
class OkHttpHazardApi(private val baseUrl: String) : HazardApi {
  private val gson = HazardGson.create()
  private val client = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .writeTimeout(20, TimeUnit.SECONDS)
    .build()

  override fun syncRegion(
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
    since: String?,
  ): RegionSyncResult {
    val url = StringBuilder(baseUrl.trimEnd('/'))
      .append("/hazards/region?bbox=")
      .append(formatDouble(minLat)).append(',').append(formatDouble(minLon))
      .append(',').append(formatDouble(maxLat)).append(',').append(formatDouble(maxLon))
    if (since != null) url.append("&since=").append(since)

    val response = try {
      client.newCall(Request.Builder().url(url.toString()).build()).execute()
    } catch (e: Exception) {
      // Transport failure or a malformed user-entered base URL: both are just
      // "backend unreachable" to the app — a typed failure, never a throw.
      return RegionSyncResult.Failure("region sync failed: ${e.message}")
    }
    response.use { resp ->
      if (!resp.isSuccessful) return RegionSyncResult.Failure("region sync HTTP ${resp.code}")
      // Reading the body rides on the same connection and can fail mid-read.
      val body = try {
        resp.body?.string()
      } catch (e: IOException) {
        return RegionSyncResult.Failure("region sync: connection lost while reading (${e.message})")
      } ?: return RegionSyncResult.Failure("region sync: empty body")
      return parseRegionResponse(body)
    }
  }

  override fun uploadReports(reports: List<QueuedReport>): BatchUploadResult {
    if (reports.isEmpty()) return BatchUploadResult.Success(emptySet(), emptySet())
    val json = gson.toJson(reports)
    val request = try {
      Request.Builder()
        .url(baseUrl.trimEnd('/') + "/reports/batch")
        .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    } catch (e: Exception) {
      // Malformed user-entered base URL: queued reports stay queued and the
      // next sync retries; the app itself never sees an exception.
      return BatchUploadResult.NetworkError("batch upload failed: ${e.message}")
    }
    val response = try {
      client.newCall(request).execute()
    } catch (e: Exception) {
      return BatchUploadResult.NetworkError("batch upload failed: ${e.message}")
    }
    response.use { resp ->
      if (!resp.isSuccessful) return BatchUploadResult.NetworkError("batch upload HTTP ${resp.code}")
      // Reading the body rides on the same connection and can fail mid-read.
      val body = try {
        resp.body?.string()
      } catch (e: IOException) {
        return BatchUploadResult.NetworkError("batch upload: connection lost while reading (${e.message})")
      } ?: return BatchUploadResult.NetworkError("batch upload: empty body")
      return parseBatchResponse(body)
    }
  }

  private fun parseRegionResponse(body: String): RegionSyncResult = try {
    val root = JsonParser.parseString(body).asJsonObject
    val serverTime = root.get("server_time")?.takeIf { !it.isJsonNull }?.asString
    val hazardsJson = root.getAsJsonArray("hazards")
    if (serverTime == null || hazardsJson == null) {
      RegionSyncResult.Failure("region sync: malformed response")
    } else {
      val hazards = ArrayList<Hazard>(hazardsJson.size())
      hazardsJson.forEach { el ->
        val hazard = gson.fromJson(el, Hazard::class.java)
        if (hazard != null && hazard.id.isNotBlank()) hazards.add(hazard)
      }
      RegionSyncResult.Success(serverTime, hazards)
    }
  } catch (e: Exception) {
    RegionSyncResult.Failure("region sync: bad JSON (${e.message})")
  }

  private fun parseBatchResponse(body: String): BatchUploadResult = try {
    val root = JsonParser.parseString(body).asJsonObject
    val results = root.getAsJsonArray("results")
      ?: return BatchUploadResult.NetworkError("batch upload: malformed response")
    val uploaded = HashSet<String>()
    val errored = HashSet<String>()
    results.forEach { el ->
      val obj = el.asJsonObject
      val clientId = obj.get("client_id")?.takeIf { !it.isJsonNull }?.asString ?: return@forEach
      when (obj.get("status")?.takeIf { !it.isJsonNull }?.asString) {
        "created", "duplicate" -> uploaded.add(clientId)
        else -> errored.add(clientId)
      }
    }
    BatchUploadResult.Success(uploaded, errored)
  } catch (e: Exception) {
    BatchUploadResult.NetworkError("batch upload: bad JSON (${e.message})")
  }

  private fun formatDouble(d: Double): String =
    if (d == Math.floor(d)) d.toLong().toString() else d.toString()
}

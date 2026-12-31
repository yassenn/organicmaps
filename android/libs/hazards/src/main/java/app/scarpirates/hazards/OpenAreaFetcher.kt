package app.scarpirates.hazards

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.concurrent.TimeUnit

/** Where fetched tiles go: one replaceable group of rows per (source, tile). */
interface OpenAreaStore {
  fun applyOpenArea(areaId: String, hazards: List<Hazard>)
}

/**
 * When each (source, tile) was last fetched, and when a failed one may be tried again, in one
 * small JSON file. A tile fetched within [ttlMs] is not asked for again: Overpass is a shared
 * free service and this data changes over weeks, not hours.
 */
class OpenAreaCache(private val file: File, private val ttlMs: Long = TimeUnit.DAYS.toMillis(7)) {
  private data class Entry(var okAt: Long = 0, var retryAt: Long = 0, var failures: Int = 0)

  private val gson = Gson()
  private val entries: MutableMap<String, Entry> = load()

  private fun load(): MutableMap<String, Entry> = runCatching {
    gson.fromJson<MutableMap<String, Entry>>(file.readText(), object : TypeToken<MutableMap<String, Entry>>() {}.type)
  }.getOrNull() ?: HashMap()

  private fun k(source: String, tile: GeoBox) = "$source|${tile.key}"

  /** True when this tile needs no request now: fetched recently, or backing off after failures. */
  fun skip(source: String, tile: GeoBox, now: Long): Boolean {
    val e = entries[k(source, tile)] ?: return false
    // A time later than now was noted before the clock was set back: it tells nothing. No backoff is longer than a day.
    return now - e.okAt in 0 until ttlMs || e.retryAt - now in 1..TimeUnit.DAYS.toMillis(1)
  }

  fun markOk(source: String, tile: GeoBox, now: Long) {
    entries[k(source, tile)] = Entry(okAt = now)
    save()
  }

  /** Exponential backoff from [minMs] (or the source's Retry-After), capped at a day. */
  fun markFailed(source: String, tile: GeoBox, now: Long, minMs: Long) {
    val e = entries.getOrPut(k(source, tile)) { Entry() }
    e.failures++
    val backoff = (minMs shl (e.failures - 1).coerceAtMost(10)).coerceAtMost(TimeUnit.DAYS.toMillis(1))
    e.retryAt = now + backoff
    save()
  }

  private fun save() {
    file.parentFile?.mkdirs()
    val tmp = File(file.path + ".tmp")
    tmp.writeText(gson.toJson(entries))
    if (!tmp.renameTo(file)) file.writeText(tmp.readText())
  }
}

/**
 * Uploads to our backend (`POST /contributions`). The body is the area, the source, its licence,
 * the fetch time and the points: no user or device identifier, no location, no route. An upload
 * that cannot go now waits on disk ([pendingDir]) and goes with the next run.
 */
class ContributionUploader(
  private val http: OpenHttp,
  private val baseUrls: List<String>,
  private val pendingDir: File,
) {
  private val gson = Gson()

  /** Queue one tile's points of [source] (only licences that allow sharing) and try to send everything queued. */
  fun enqueue(source: OpenHazardSource, tile: GeoBox, points: List<OpenPoint>, fetchedAtUtc: String) {
    if (!source.redistributable) return
    pendingDir.mkdirs()
    // Big tiles are split so no body passes the backend's 5,000-point cap.
    points.chunked(MAX_POINTS).ifEmpty { listOf(emptyList()) }.forEachIndexed { i, chunk ->
      File(pendingDir, "${source.id}_${tile.key.replace(',', '_')}_$i.json")
        .writeText(gson.toJson(body(source, tile, chunk, fetchedAtUtc)))
    }
  }

  /**
   * Sends what is queued. Accepted or refused for good (4xx) -> dropped; backend down or busy
   * -> kept. Returns the number sent. With no backend configured nothing is sent and the queue
   * is left alone, so it goes once one is set.
   */
  fun flush(): Int {
    if (baseUrls.isEmpty()) return 0
    val files = pendingDir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return 0
    var sent = 0
    val silent = HashSet<String>() // a server that doesn't answer is left alone for the rest of the run
    for (f in files) {
      val bytes = f.readBytes()
      var done = false
      for (base in baseUrls) {
        if (base in silent) continue
        val code = try {
          http.post(base.trimEnd('/') + "/contributions", "application/json", bytes).code
        } catch (_: java.io.IOException) {
          silent.add(base)
          if (silent.containsAll(baseUrls)) return sent
          continue
        }
        if (code in 200..299) sent++
        // 2xx sent; 4xx other than 429 will never be accepted: drop it either way.
        if (code in 200..299 || (code in 400..499 && code != 429)) {
          done = true
          break
        }
        if (code == 429) return sent // stop for now, keep the rest queued
      }
      if (done) f.delete()
    }
    return sent
  }

  private fun body(source: OpenHazardSource, tile: GeoBox, points: List<OpenPoint>, fetchedAtUtc: String): JsonObject {
    val area = JsonObject().apply {
      addProperty("min_lat", tile.minLat)
      addProperty("min_lon", tile.minLon)
      addProperty("max_lat", tile.maxLat)
      addProperty("max_lon", tile.maxLon)
    }
    val arr = JsonArray()
    val slack = GeoBox(tile.minLat - 0.01, tile.minLon - 0.01, tile.maxLat + 0.01, tile.maxLon + 0.01)
    val lineBox = GeoBox(tile.minLat - 0.09, tile.minLon - 0.09, tile.maxLat + 0.09, tile.maxLon + 0.09)
    for (p in points) {
      val h = p.hazard
      // Overpass also returns relation members beyond the tile; the backend refuses those.
      if (!slack.contains(h.lat, h.lon)) continue
      val line = h.line?.takeIf { l -> l.size == 2 && l.all { it.size == 2 && lineBox.contains(it[0], it[1]) } }
      arr.add(
        JsonObject().apply {
          addProperty("external_id", p.externalId)
          addProperty("type", p.wireType)
          addProperty("lat", h.lat)
          addProperty("lon", h.lon)
          h.heading?.let { addProperty("heading", it) }
          h.road?.takeIf { ROAD.matches(it) }?.let { addProperty("road", it) }
          p.maxspeed?.takeIf { SPEED.matches(it) }?.let { addProperty("maxspeed", it) }
          line?.let { add("line", gson.toJsonTree(it)) }
        },
      )
    }
    return JsonObject().apply {
      addProperty("source", source.id)
      addProperty("licence", source.licence)
      add("area", area)
      addProperty("fetched_at", fetchedAtUtc)
      add("points", arr)
    }
  }

  companion object {
    const val MAX_POINTS = 5000
    private val ROAD = Regex("""^[\p{L}\p{N}_ .,'()/+-]{1,40}$""")
    private val SPEED = Regex("""^\d{1,3}( mph)?$""")
  }
}

/** What one run did. */
data class OpenAreaSummary(val fetched: Int, val skipped: Int, val failed: Int, val points: Int, val uploaded: Int)

/**
 * Fetches the tiles of an area from every open source that covers them, stores the points on
 * the phone (so the app works with no backend at all), and hands them to [uploader] when a
 * backend is set. France: camera positions are never kept or sent (decree 2012-3).
 */
class OpenAreaFetcher(
  private val sources: List<OpenHazardSource>,
  private val cache: OpenAreaCache,
  private val store: OpenAreaStore,
  private val uploader: ContributionUploader?,
  /** Map region id at a point ("France_Ile-de-France"), null when unknown. */
  private val regionAt: (Double, Double) -> String?,
  private val clock: () -> Long = System::currentTimeMillis,
  private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
  /** [maxRequests] bounds one run, so a country download cannot hammer Overpass. */
  fun fetch(tiles: List<GeoBox>, maxRequests: Int = 40): OpenAreaSummary {
    var fetched = 0
    var skipped = 0
    var failed = 0
    var points = 0
    var requests = 0
    val busy = HashSet<String>() // a source that said "busy" is left alone for the rest of the run
    outer@ for (tile in tiles) {
      for (src in sources) {
        if (!src.covers(tile) || src.id in busy) continue
        val now = clock()
        if (cache.skip(src.id, tile, now)) {
          skipped++
          continue
        }
        if (requests >= maxRequests) break@outer
        if (requests > 0 && src is OverpassSource) pause(PAUSE_MS)
        requests++
        val nowUtc = HazardTimes.nowUtc(now)
        val got = try {
          src.fetch(tile, nowUtc)
        } catch (e: SourceBusyException) {
          cache.markFailed(src.id, tile, now, e.retryAfterMs)
          busy.add(src.id)
          failed++
          continue
        } catch (e: Exception) {
          cache.markFailed(src.id, tile, now, OpenDataHttp.MIN_BACKOFF_MS)
          failed++
          continue
        }
        val kept = got.filter { allowed(it) }
        store.applyOpenArea("open:${src.id}:${tile.key}", kept.map { it.hazard })
        cache.markOk(src.id, tile, now)
        uploader?.enqueue(src, tile, kept, nowUtc)
        fetched++
        points += kept.size
      }
    }
    val uploaded = uploader?.flush() ?: 0
    return OpenAreaSummary(fetched, skipped, failed, points, uploaded)
  }

  private fun allowed(p: OpenPoint): Boolean {
    if (p.hazard.type !in CAMERA_TYPES) return true
    val region = regionAt(p.hazard.lat, p.hazard.lon)
    if (region != null) return !RegionBundlePolicy.isFrance(region)
    // Region unknown: be safe inside France's outline box.
    return !FRANCE_BOX.contains(p.hazard.lat, p.hazard.lon) || SPAIN_NORTH.contains(p.hazard.lat, p.hazard.lon)
  }

  companion object {
    const val PAUSE_MS = 2000L
    private val CAMERA_TYPES = setOf(
      HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA, HazardType.RED_LIGHT_CAMERA, HazardType.SURVEILLANCE_CAMERA,
    )
    private val FRANCE_BOX = GeoBox(41.3, -5.2, 51.1, 9.6)

    /** Catalonia, Aragon, Navarre and the Basque Country inside that box: Spain, not France. */
    private val SPAIN_NORTH = GeoBox(41.3, -5.2, 42.3, 3.35)

    /** True when [allowed] may need to know the map region for points of this tile. */
    fun needsRegion(tile: GeoBox): Boolean = tile.intersects(FRANCE_BOX)
  }
}

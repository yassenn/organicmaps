package app.scarpirates.hazards

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.nio.charset.Charset
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Open radar and surveillance sources the app queries itself when our backend has nothing fresh
 * for an area, or none is reachable: OpenStreetMap through Overpass and the Catalan traffic
 * service's radar file. (DGT's camera feed already has its own client, [DgtCameraSync].)
 *
 * Everything here is plain JVM so it is unit-tested without a device; HTTP goes through
 * [OpenHttp] so tests hand in canned answers.
 */

/** A lat/lon box. [key] names it in caches and uploads. */
data class GeoBox(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double) {
  init {
    require(minLat <= maxLat && minLon <= maxLon) { "box must be min..max" }
  }

  val key: String get() = "%.2f,%.2f,%.2f,%.2f".format(java.util.Locale.ROOT, minLat, minLon, maxLat, maxLon)

  fun intersects(o: GeoBox): Boolean = minLat < o.maxLat && o.minLat < maxLat && minLon < o.maxLon && o.minLon < maxLon

  fun contains(lat: Double, lon: Double): Boolean = lat in minLat..maxLat && lon in minLon..maxLon
}

/** Fixed 0.5-degree grid: the unit of fetching, caching and uploading. */
object OpenAreaTiles {
  const val TILE_DEG = 0.5

  /** Grid tiles touching [box]. */
  fun tilesFor(box: GeoBox): List<GeoBox> {
    val out = ArrayList<GeoBox>()
    var lat = floor(box.minLat / TILE_DEG) * TILE_DEG
    while (lat < box.maxLat) {
      var lon = floor(box.minLon / TILE_DEG) * TILE_DEG
      while (lon < box.maxLon) {
        out.add(tile(lat, lon))
        lon += TILE_DEG
      }
      lat += TILE_DEG
    }
    return out
  }

  /**
   * Tiles within [marginM] of a route given as `[lat, lon, lat, lon, ...]`
   * (`Framework.nativeGetRoutePolyline()`), in driving order, each once.
   */
  fun corridorTiles(route: DoubleArray, marginM: Double = 2000.0): List<GeoBox> {
    val seen = LinkedHashMap<String, GeoBox>()
    val dLat = marginM / 111_000.0
    var i = 0
    while (i + 1 < route.size) {
      val lat = route[i]
      val lon = route[i + 1]
      val dLon = dLat / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
      for (t in tilesFor(GeoBox(lat - dLat, lon - dLon, lat + dLat, lon + dLon))) seen.putIfAbsent(t.key, t)
      i += 2
    }
    return seen.values.toList()
  }

  private fun tile(lat: Double, lon: Double): GeoBox {
    // Round so 35.5 + 0.5 is exactly 36.0 and keys stay stable.
    val a = Math.round(lat * 2) / 2.0
    val b = Math.round(lon * 2) / 2.0
    return GeoBox(a, b, a + TILE_DEG, b + TILE_DEG)
  }
}

/** One HTTP answer: [retryAfterSec] from a `Retry-After` header, when there was one. */
class OpenHttpResponse(val code: Int, val body: ByteArray?, val retryAfterSec: Long? = null)

/** GET/POST seam: OkHttp in the app, canned answers in tests. Throws on network errors. */
interface OpenHttp {
  fun get(url: String): OpenHttpResponse

  fun post(url: String, contentType: String, body: ByteArray): OpenHttpResponse
}

/** The source is rate-limiting or down: try again no sooner than [retryAfterMs]. */
class SourceBusyException(message: String, val retryAfterMs: Long) : Exception(message)

/** A point from an open source, with what an upload to our backend needs besides the [hazard]. */
data class OpenPoint(
  val hazard: Hazard,
  /** Backend type name ("alpr_camera" and "traffic_surveillance" both read as SURVEILLANCE_CAMERA). */
  val wireType: String,
  /** The source's own id: "node/123" for OSM, "AP-7@164.000" for SCT. */
  val externalId: String,
  val maxspeed: String? = null,
)

/** An open source the app may query directly. */
interface OpenHazardSource {
  /** Backend source name: "osm", "sct". */
  val id: String

  /** Licence name the backend expects on an upload of this source's points. */
  val licence: String

  /**
   * True when the licence lets us store and share the data, so it may be uploaded to our backend.
   * Key-based commercial providers and the Catalan list are false: their data stays on the phone.
   */
  val redistributable: Boolean

  fun covers(tile: GeoBox): Boolean

  /** Blocking. Throws [SourceBusyException] on 429/5xx, IOException when offline. */
  fun fetch(tile: GeoBox, nowUtc: String): List<OpenPoint>
}

object OpenDataHttp {
  /** Names the app, nothing about the user or device. */
  const val USER_AGENT = "ScarHazardMaps/1.0 (open radar data; https://www.openstreetmap.org/copyright)"
  const val MIN_BACKOFF_MS = 60_000L
}

/**
 * OpenStreetMap through Overpass: speed cameras, enforcement devices and relations (with their
 * from -> to stretch and maxspeed), plate readers and traffic CCTV. Same query, ids and types as the
 * backend's tile ingest (`hazard-service/import_osm.py`, rule in its DATA-SOURCES.md: "One OSM
 * device, one id, one type"), so a camera fetched here is the same row as in the pack and bundles.
 */
class OverpassSource(
  private val http: OpenHttp,
  private val endpoints: List<String> = DEFAULT_ENDPOINTS,
) : OpenHazardSource {
  override val id = "osm"
  override val licence = "ODbL-1.0"
  override val redistributable = true

  override fun covers(tile: GeoBox) = true

  override fun fetch(tile: GeoBox, nowUtc: String): List<OpenPoint> {
    val form = "data=" + URLEncoder.encode(query(tile), "UTF-8")
    var retryAfterMs = OpenDataHttp.MIN_BACKOFF_MS
    var lastError = "no endpoint"
    for (url in endpoints) {
      val resp = try {
        http.post(url, "application/x-www-form-urlencoded", form.toByteArray())
      } catch (e: java.io.IOException) {
        lastError = "${e.javaClass.simpleName}: ${e.message}"
        continue
      }
      if (resp.code == 200 && resp.body != null) {
        val parsed = runCatching { parse(String(resp.body, Charsets.UTF_8), nowUtc) }
        parsed.getOrNull()?.let { return it }
        lastError = "unreadable answer from $url"
        continue
      }
      lastError = "HTTP ${resp.code} from $url"
      resp.retryAfterSec?.let { retryAfterMs = maxOf(retryAfterMs, it * 1000) }
      // 4xx other than 429 means our query is wrong: another mirror will say the same.
      if (resp.code in 400..499 && resp.code != 429) throw IllegalStateException(lastError)
    }
    throw SourceBusyException(lastError, retryAfterMs)
  }

  companion object {
    val DEFAULT_ENDPOINTS = listOf(
      "https://overpass-api.de/api/interpreter",
      "https://overpass.private.coffee/api/interpreter",
      // Third public mirror: on 2026-12-22 the first two were down at the same time.
      "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    )

    private val ENFORCEMENT = setOf("maxspeed", "average_speed", "traffic_signals", "section_control")

    fun query(t: GeoBox): String {
      val b = "%.6f,%.6f,%.6f,%.6f".format(java.util.Locale.ROOT, t.minLat, t.minLon, t.maxLat, t.maxLon)
      return """
        [out:json][timeout:120];
        (
          node["highway"="speed_camera"]($b);
          way["highway"="speed_camera"]($b);
          node["enforcement"]["enforcement"~"maxspeed|average_speed|traffic_signals|section_control"]($b);
          way["enforcement"]["enforcement"~"maxspeed|average_speed|traffic_signals|section_control"]($b);
          node["man_made"="surveillance"]["surveillance:type"~"^(ALPR|alpr)$"]($b);
          node["man_made"="surveillance"]["surveillance:zone"="traffic"]($b);
        )->.devices;
        relation["type"="enforcement"]($b)->.rels;
        node(r.rels)->.members;
        (.devices; .members;);
        out center tags;
        .rels out body;
      """.trimIndent()
    }

    /** Enforcement kinds that only watch a red light; the others of [ENFORCEMENT] measure speed. */
    private val RED_KINDS = setOf("traffic_signals", "red_light_camera")
    private val CAMERA_WIRES = setOf("fixed_camera", "red_light_camera")
    private val NOT_A_CAMERA_MAN_MADE = setOf("gantry", "mast", "street_cabinet", "column", "tower", "pole")

    /**
     * The one type rule of the backend (hazard-service DATA-SOURCES.md, "One OSM device, one id, one
     * type"): a camera is red-light only when it has at least one enforcement kind, every kind is a
     * red-light one, and no speed limit is on it or on its relations. [kinds]: the element's own
     * enforcement tag plus the kind of every enforcement relation it is a device of.
     */
    fun cameraKind(kinds: Set<String>, maxspeed: String?): String =
      if (kinds.isNotEmpty() && RED_KINDS.containsAll(kinds) && maxspeed.isNullOrBlank()) "red_light_camera" else "fixed_camera"

    private fun ownKinds(tags: Map<String, String>): Set<String> =
      tags["enforcement"].orEmpty().split(';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    /**
     * Backend type of an OSM element by its own tags, or null when it is not one of ours
     * (import_osm.classify). A camera's relations can still make it the other camera kind ([parse]).
     */
    fun classify(tags: Map<String, String>): String? {
      if (tags["highway"] == "speed_camera" || tags["enforcement"] in ENFORCEMENT) return cameraKind(ownKinds(tags), tags["maxspeed"])
      if (tags["man_made"] == "surveillance") {
        if (tags["surveillance:type"]?.uppercase() == "ALPR") return "alpr_camera"
        if (tags["surveillance:zone"] == "traffic") return "traffic_surveillance"
      }
      return null
    }

    /**
     * Whether a relation's "device" member is the camera itself: an untagged node, a camera or a
     * surveillance node. A traffic light, a crossing, a sign, a gantry or a mast is where the camera
     * looks or hangs, not the device (import_world_osm.is_camera_device).
     */
    fun isCameraDevice(tags: Map<String, String>): Boolean {
      if (tags.isEmpty()) return true
      if (tags["man_made"] == "surveillance" || tags["highway"] == "speed_camera" || tags["highway"] == "red_light_camera") return true
      if ("crossing" in tags || !tags["railway"].isNullOrEmpty() || !tags["barrier"].isNullOrEmpty()) return false
      if (!tags["highway"].isNullOrEmpty()) return false
      if (tags["man_made"] in NOT_A_CAMERA_MAN_MADE) return false
      return true
    }

    private fun heading(v: String?): Int? = v?.toDoubleOrNull()?.let { (it.toInt() % 360 + 360) % 360 }

    private fun tags(o: JsonObject): Map<String, String> =
      o.getAsJsonObject("tags")?.entrySet()?.associate { it.key to it.value.asString }.orEmpty()

    /**
     * Overpass JSON -> points. One row per device, under the id the backend gives it:
     * - the device node's (osm-n) when that node is a camera, a surveillance node or untagged;
     * - the relation's (osm-r, at the first device, else at "from") only when no device is a camera;
     *   several relations of one type on the same node share the row of the lowest relation id.
     * A row holds one line: that of the lowest relation id with exactly one "from" and one "to".
     * A red-light relation's row beside a red-light camera node is the same junction and is dropped.
     */
    fun parse(json: String, nowUtc: String): List<OpenPoint> {
      val root = JsonParser.parseString(json).asJsonObject
      // A query that ran out of time or memory still answers HTTP 200, with what it had so far or nothing.
      val remark = root.get("remark")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
      check(!remark.contains("runtime error", ignoreCase = true)) { remark }
      val els = root.getAsJsonArray("elements")
        ?: error("no elements")
      val nodes = HashMap<Long, JsonObject>()
      val out = LinkedHashMap<String, OpenPoint>()
      // Enforcement kinds of every row that is an element of its own (not a relation's row).
      val kinds = HashMap<String, MutableSet<String>>()
      val relations = ArrayList<JsonObject>()
      for (e in els) {
        val o = e.asJsonObject
        val type = o.get("type").asString
        if (type == "node") nodes[o.get("id").asLong] = o
        if (type == "relation") relations.add(o)
        if (type != "node" && type != "way") continue
        val t = tags(o)
        val wire = classify(t) ?: continue
        val lat = o.get("lat")?.asDouble ?: o.getAsJsonObject("center")?.get("lat")?.asDouble ?: continue
        val lon = o.get("lon")?.asDouble ?: o.getAsJsonObject("center")?.get("lon")?.asDouble ?: continue
        val ext = "$type/${o.get("id").asLong}"
        out[ext] = point(ext, wire, lat, lon, heading(t["direction"]), t["ref"], t["maxspeed"], null, nowUtc)
        kinds[ext] = ownKinds(t).toMutableSet()
      }
      // (anchor node, type) -> the relation row there: two relations on one crossing are one camera.
      val anchored = HashMap<Pair<Long, String>, String>()
      relations.sortBy { it.get("id").asLong }
      for (o in relations) {
        val t = tags(o)
        val kind = t["enforcement"] ?: continue
        if (kind !in ENFORCEMENT) continue
        val roles = HashMap<String, MutableList<JsonObject>>()
        for (m in o.getAsJsonArray("members") ?: continue) {
          val mo = m.asJsonObject
          if (mo.get("type").asString != "node") continue
          val n = nodes[mo.get("ref").asLong] ?: continue
          roles.getOrPut(mo.get("role")?.asString.orEmpty()) { ArrayList() }.add(n)
        }
        val from = roles["from"]?.firstOrNull()
        val to = roles["to"]?.firstOrNull()
        // Only an average-speed section is a stretch: a maxspeed relation's from/to marks where
        // a point radar applies, and a line there would paint a red section that does not exist.
        val section = kind == "average_speed" || kind == "section_control"
        // One entry and one exit only: a relation listing several (a network of cameras) has no
        // single stretch, and pairing its first 'from' with its first 'to' draws a false section.
        val single = roles["from"]?.size == 1 && roles["to"]?.size == 1
        val line = if (section && single && from != null && to != null) {
          listOf(listOf(from.get("lat").asDouble, from.get("lon").asDouble), listOf(to.get("lat").asDouble, to.get("lon").asDouble))
            .takeIf { it[0] != it[1] }
        } else {
          null
        }
        val relHeading = heading(t["direction"])
        val relSpeed = t["maxspeed"]
        var attached = false
        for (d in roles["device"].orEmpty()) {
          val ext = "node/${d.get("id").asLong}"
          var p = out[ext]
          if (p == null) {
            val dt = tags(d)
            // A crossing, a traffic light, a road node: the relation stands for it below.
            if (!isCameraDevice(dt)) continue
            p = point(ext, "fixed_camera", d.get("lat").asDouble, d.get("lon").asDouble, heading(dt["direction"]), dt["ref"], dt["maxspeed"], null, nowUtc)
            kinds[ext] = HashSet()
          }
          val h = p.hazard
          out[ext] = p.copy(
            hazard = h.copy(heading = h.heading ?: relHeading, line = h.line ?: line),
            maxspeed = p.maxspeed?.takeIf { it.isNotBlank() } ?: relSpeed,
          )
          kinds.getValue(ext).add(kind)
          attached = true
        }
        if (attached) continue
        val anchor = roles["device"]?.firstOrNull() ?: from ?: continue
        val relType = cameraKind(setOf(kind), relSpeed)
        val key = anchor.get("id").asLong to relType
        val first = anchored[key]
        if (first != null) { // relations come in id order: the lowest id keeps the row
          val p = out.getValue(first)
          val h = p.hazard
          out[first] = p.copy(
            hazard = h.copy(heading = h.heading ?: relHeading, line = h.line ?: line),
            maxspeed = p.maxspeed?.takeIf { it.isNotBlank() } ?: relSpeed,
          )
          continue
        }
        val ext = "relation/${o.get("id").asLong}"
        anchored[key] = ext
        out[ext] = point(ext, relType, anchor.get("lat").asDouble, anchor.get("lon").asDouble, relHeading, t["ref"], relSpeed, line, nowUtc)
      }
      // The kinds are complete only now: a speed_camera node whose relations are all red-light ones is a red-light camera.
      for ((ext, k) in kinds) {
        val p = out.getValue(ext)
        if (p.wireType !in CAMERA_WIRES) continue
        val wire = cameraKind(k, p.maxspeed)
        if (wire != p.wireType) out[ext] = p.copy(hazard = p.hazard.copy(type = HazardType.fromWire(wire)), wireType = wire)
      }
      // A junction mapped twice: an older red-light relation hung on the traffic light or crossing,
      // and a camera node of its own. The node is the camera; the relation's row within 50 m of it
      // goes, unless both give a direction and the directions differ (another approach of the
      // junction). Speed cameras are left alone. Same rule as the backend's import_osm.py.
      val redNodes = out.filter { (ext, p) -> p.wireType == "red_light_camera" && !ext.startsWith("relation/") }.values
      val twice = out.filter { (ext, p) ->
        ext.startsWith("relation/") && p.wireType == "red_light_camera" && redNodes.any { CameraTwins.areTwins(it.hazard, p.hazard) }
      }.keys
      for (ext in twice) out.remove(ext)
      return out.values.toList()
    }

    private fun point(
      ext: String,
      wire: String,
      lat: Double,
      lon: Double,
      heading: Int?,
      road: String?,
      maxspeed: String?,
      line: List<List<Double>>?,
      nowUtc: String,
    ): OpenPoint {
      val (kind, num) = ext.split("/")
      return OpenPoint(
        Hazard(
          id = "osm-${kind[0]}$num", type = HazardType.fromWire(wire), lat = lat, lon = lon, heading = heading,
          createdAt = nowUtc, osmId = ext, road = road, line = line,
        ),
        wire, ext, maxspeed,
      )
    }
  }
}

/**
 * Catalonia's fixed radars, published by the Servei Català de Trànsit (DGT's feed leaves
 * Catalonia out). One small text file for all of Catalonia, so it is fetched once per run and
 * cut per tile. Same parsing and ids as the backend's `import_sct_radars.py`.
 */
class SctRadarSource(private val http: OpenHttp) : OpenHazardSource {
  override val id = "sct"
  override val licence = "LOUI-Catalunya"
  override val redistributable = false // its licence allows reuse, not sublicensing: the points stay on the phone
  private var cached: List<OpenPoint>? = null

  override fun covers(tile: GeoBox) = tile.intersects(CATALONIA)

  override fun fetch(tile: GeoBox, nowUtc: String): List<OpenPoint> {
    val all = cached ?: run {
      val resp = http.get(URL)
      if (resp.code == 429 || resp.code >= 500) {
        throw SourceBusyException("HTTP ${resp.code}", maxOf(OpenDataHttp.MIN_BACKOFF_MS, (resp.retryAfterSec ?: 0) * 1000))
      }
      check(resp.code == 200 && resp.body != null && resp.body.size >= 1000) { "SCT radar file: HTTP ${resp.code}" }
      parse(resp.body, nowUtc).also { cached = it }
    }
    return all.filter { tile.contains(it.hazard.lat, it.hazard.lon) }
  }

  companion object {
    const val URL = "http://transit.gencat.cat/web/.content/documents/seguretat_viaria/radars.txt"
    val CATALONIA = GeoBox(40.4, 0.1, 42.95, 3.4)
    private val ROW = Regex("""^(\S+)\s+([\d.,]+)(?:-([\d.,]+))?\s+(\d+)\s+([\d.,]+)\s+([\d.,]+)\s*$""")

    private fun num(s: String) = s.replace(',', '.').toDouble()

    fun parse(bytes: ByteArray, nowUtc: String): List<OpenPoint> {
      val text = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
        .getOrElse { String(bytes, Charset.forName("ISO-8859-1")) }
      check("Velocitat" in text && "ETRS89" in text) { "SCT radar file lacks its header (format changed?)" }
      val seen = HashMap<String, Int>()
      val out = ArrayList<OpenPoint>()
      for (line in text.lines()) {
        val m = ROW.matchEntire(line.trim()) ?: continue
        val (road, pk, pkTo, speed, xs, ys) = m.destructured
        val x = num(xs)
        val y = num(ys)
        if (x !in 200_000.0..600_000.0 || y !in 4_400_000.0..4_800_000.0) continue // garbled at source
        val (lat, lon) = utmToLatLon(x, y)
        if (!CATALONIA.contains(lat, lon)) continue
        var key = "$road@" + "%.3f".format(java.util.Locale.ROOT, num(pk))
        var label = road
        if (pkTo.isNotEmpty()) {
          key += "-" + "%.3f".format(java.util.Locale.ROOT, num(pkTo))
          label = "$road (tram PK $pk-$pkTo)"
        }
        val n = (seen[key] ?: 0) + 1
        seen[key] = n
        if (n > 1) key += "#$n"
        val r7 = { v: Double -> Math.round(v * 1e7) / 1e7 }
        out.add(
          OpenPoint(
            Hazard(id = "sct-$key", type = HazardType.FIXED_CAMERA, lat = r7(lat), lon = r7(lon), createdAt = nowUtc, road = label),
            "fixed_camera", key, speed,
          ),
        )
      }
      return out
    }

    /** UTM zone 31N (ETRS89, which is WGS84 to within a metre) -> lat, lon in degrees. */
    fun utmToLatLon(easting: Double, northing: Double, zone: Int = 31): Pair<Double, Double> {
      val a = 6378137.0
      val f = 1 / 298.257222101
      val k0 = 0.9996
      val e2 = f * (2 - f)
      val ep2 = e2 / (1 - e2)
      val x = easting - 500000.0
      val mu = northing / k0 / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2.pow(3) / 256))
      val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
      val phi1 = mu + (3 * e1 / 2 - 27 * e1.pow(3) / 32) * sin(2 * mu) +
        (21 * e1 * e1 / 16 - 55 * e1.pow(4) / 32) * sin(4 * mu) +
        (151 * e1.pow(3) / 96) * sin(6 * mu) + (1097 * e1.pow(4) / 512) * sin(8 * mu)
      val s = sin(phi1)
      val c = cos(phi1)
      val t = tan(phi1)
      val n1 = a / sqrt(1 - e2 * s * s)
      val t1 = t * t
      val c1 = ep2 * c * c
      val r1 = a * (1 - e2) / (1 - e2 * s * s).pow(1.5)
      val d = x / (n1 * k0)
      val lat = phi1 - (n1 * t / r1) * (
        d * d / 2 - (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * d.pow(4) / 24 +
          (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * d.pow(6) / 720
        )
      val lon = (d - (1 + 2 * t1 + c1) * d.pow(3) / 6 + (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * d.pow(5) / 120) / c
      return Math.toDegrees(lat) to ((zone - 1) * 6 - 180 + 3 + Math.toDegrees(lon))
    }
  }
}

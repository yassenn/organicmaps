package app.scarpirates.hazards

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OpenDataTest {
  private val now = "2026-12-21T06:00:00Z"
  private val tile = GeoBox(35.0, -6.0, 35.5, -5.5)

  /** Canned HTTP: answers are taken in order; every request is recorded. */
  private class FakeHttp(vararg answers: Any) : OpenHttp {
    val queue = ArrayDeque(answers.toList())
    val requests = ArrayList<Pair<String, String>>()

    private fun next(url: String, body: String): OpenHttpResponse {
      requests.add(url to body)
      return when (val a = queue.removeFirstOrNull() ?: OpenHttpResponse(500, null)) {
        is IOException -> throw a
        is OpenHttpResponse -> a
        is String -> OpenHttpResponse(200, a.toByteArray())
        else -> error("bad answer $a")
      }
    }

    override fun get(url: String) = next(url, "")

    override fun post(url: String, contentType: String, body: ByteArray) = next(url, String(body))
  }

  private class MemStore : OpenAreaStore {
    val areas = HashMap<String, List<Hazard>>()

    override fun applyOpenArea(areaId: String, hazards: List<Hazard>) {
      areas[areaId] = hazards
    }
  }

  private val overpassJson = """
    {"elements": [
      {"type": "node", "id": 11, "lat": 35.1, "lon": -5.9, "tags": {"highway": "speed_camera", "maxspeed": "100", "ref": "A1"}},
      {"type": "node", "id": 12, "lat": 35.2, "lon": -5.8, "tags": {"man_made": "surveillance", "surveillance:type": "ALPR"}},
      {"type": "node", "id": 13, "lat": 35.3, "lon": -5.7, "tags": {"man_made": "surveillance", "surveillance:zone": "traffic"}},
      {"type": "node", "id": 14, "lat": 35.4, "lon": -5.6, "tags": {"amenity": "bench"}},
      {"type": "node", "id": 21, "lat": 35.11, "lon": -5.91},
      {"type": "node", "id": 22, "lat": 35.12, "lon": -5.92},
      {"type": "node", "id": 31, "lat": 35.21, "lon": -5.81},
      {"type": "node", "id": 32, "lat": 35.22, "lon": -5.82},
      {"type": "relation", "id": 101, "tags": {"type": "enforcement", "enforcement": "maxspeed", "maxspeed": "80", "direction": "90"},
       "members": [{"type": "node", "ref": 11, "role": "device"}, {"type": "node", "ref": 21, "role": "from"},
                   {"type": "node", "ref": 22, "role": "to"}]},
      {"type": "relation", "id": 102, "tags": {"type": "enforcement", "enforcement": "average_speed"},
       "members": [{"type": "node", "ref": 31, "role": "from"}, {"type": "node", "ref": 32, "role": "to"}]},
      {"type": "relation", "id": 103, "tags": {"type": "enforcement", "enforcement": "average_speed"},
       "members": [{"type": "node", "ref": 11, "role": "device"},
                   {"type": "node", "ref": 21, "role": "from"}, {"type": "node", "ref": 31, "role": "from"},
                   {"type": "node", "ref": 22, "role": "to"}]}
    ]}
  """.trimIndent()

  @Test
  fun overpassParseFoldsRelationsAndKeepsBackendIds() {
    val pts = OverpassSource.parse(overpassJson, now).associateBy { it.externalId }
    assertEquals(setOf("node/11", "node/12", "node/13", "relation/102"), pts.keys)
    val cam = pts.getValue("node/11")
    assertEquals("osm-n11", cam.hazard.id)
    assertEquals(HazardType.FIXED_CAMERA, cam.hazard.type)
    assertEquals(90, cam.hazard.heading) // from the relation
    // A maxspeed relation's from/to marks where a point radar applies, and relation 103 (several
    // entries: a camera network) has no single stretch: neither gives node 11 a section line.
    assertEquals(null, cam.hazard.line)
    assertEquals(listOf(listOf(35.21, -5.81), listOf(35.22, -5.82)), pts.getValue("relation/102").hazard.line)
    assertEquals("100", cam.maxspeed) // the device's own tag wins
    assertEquals("A1", cam.hazard.road)
    assertEquals("alpr_camera", pts.getValue("node/12").wireType)
    assertEquals(HazardType.SURVEILLANCE_CAMERA, pts.getValue("node/12").hazard.type)
    assertEquals("traffic_surveillance", pts.getValue("node/13").wireType)
    assertEquals("osm-r102", pts.getValue("relation/102").hazard.id) // section with no device: at its start
  }

  @Test
  fun overpassMovesToNextMirrorOnBusyAndBacksOffWhenAllAre() {
    val http = FakeHttp(OpenHttpResponse(429, null, retryAfterSec = 120), overpassJson)
    assertEquals(4, OverpassSource(http, listOf("https://a/api", "https://b/api")).fetch(tile, now).size)
    assertEquals(listOf("https://a/api", "https://b/api"), http.requests.map { it.first })
    assertTrue(http.requests[0].second.startsWith("data=")) // the query only: no user data

    val down = FakeHttp(OpenHttpResponse(429, null, retryAfterSec = 300), OpenHttpResponse(504, null))
    try {
      OverpassSource(down, listOf("https://a/api", "https://b/api")).fetch(tile, now)
      fail("expected busy")
    } catch (e: SourceBusyException) {
      assertEquals(300_000L, e.retryAfterMs)
    }
  }

  @Test
  fun userAgentNamesOnlyTheApp() {
    assertTrue(OpenDataHttp.USER_AGENT.startsWith("ScarHazardMaps/"))
    assertFalse(Regex("@|device|user", RegexOption.IGNORE_CASE).containsMatchIn(OpenDataHttp.USER_AGENT))
  }

  private fun tmp(): File = Files.createTempDirectory("open").toFile()

  @Test
  fun sameAreaIsNotQueriedAgainForDaysAndFailuresBackOff() {
    val dir = tmp()
    var clock = 1_000_000_000L
    val http = FakeHttp(overpassJson)
    val store = MemStore()
    val cache = OpenAreaCache(File(dir, "tiles.json"))
    val f = OpenAreaFetcher(listOf(OverpassSource(http, listOf("https://a"))), cache, store, null, { _, _ -> "Morocco_North" }, { clock }, {})
    assertEquals(1, f.fetch(listOf(tile)).fetched)
    assertEquals(4, store.areas.getValue("open:osm:${tile.key}").size)
    clock += 3 * 86_400_000L
    assertEquals(1, f.fetch(listOf(tile)).skipped)
    assertEquals(1, http.requests.size) // cached: nothing asked
    // the cache survives a restart
    val f2 = OpenAreaFetcher(listOf(OverpassSource(http, listOf("https://a"))), OpenAreaCache(File(dir, "tiles.json")),
      store, null, { _, _ -> null }, { clock }, {})
    assertEquals(1, f2.fetch(listOf(tile)).skipped)

    // failure: backed off, not retried at once
    val other = GeoBox(36.0, -6.0, 36.5, -5.5)
    val busy = FakeHttp(OpenHttpResponse(503, null))
    val f3 = OpenAreaFetcher(listOf(OverpassSource(busy, listOf("https://a"))), cache, store, null, { _, _ -> null }, { clock }, {})
    assertEquals(1, f3.fetch(listOf(other)).failed)
    assertEquals(1, f3.fetch(listOf(other)).skipped)
    clock += 2 * 60_000L
    assertEquals(1, f3.fetch(listOf(other)).failed) // retried after the backoff
  }

  @Test
  fun franceCamerasAreNeitherKeptNorUploaded() {
    val dir = tmp()
    val store = MemStore()
    val http = FakeHttp(overpassJson, OpenHttpResponse(200, "{}".toByteArray()))
    val up = ContributionUploader(http, listOf("https://backend"), File(dir, "pending"))
    val f = OpenAreaFetcher(listOf(OverpassSource(http, listOf("https://a"))), OpenAreaCache(File(dir, "t.json")), store, up,
      { _, _ -> "France_Ile-de-France" }, { 1L }, {})
    f.fetch(listOf(tile))
    assertTrue(store.areas.getValue("open:osm:${tile.key}").isEmpty())
    val sent = JsonParser.parseString(http.requests.last().second).asJsonObject
    assertEquals(0, sent.getAsJsonArray("points").size())
  }

  @Test
  fun unknownRegionInsideFranceBoxIsDroppedButCataloniaKept() {
    val store = MemStore()
    val paris = """{"elements": [{"type": "node", "id": 1, "lat": 48.85, "lon": 2.35, "tags": {"highway": "speed_camera"}},
      {"type": "node", "id": 2, "lat": 41.4, "lon": 2.1, "tags": {"highway": "speed_camera"}}]}"""
    val f = OpenAreaFetcher(listOf(OverpassSource(FakeHttp(paris), listOf("https://a"))), OpenAreaCache(File(tmp(), "t.json")),
      store, null, { _, _ -> null }, { 1L }, {})
    f.fetch(listOf(GeoBox(41.0, 2.0, 49.0, 2.5)))
    assertEquals(listOf("osm-n2"), store.areas.values.single().map { it.id })
  }

  @Test
  fun worksWithNoBackendThenUploadsOnceOneIsSet() {
    val dir = tmp()
    val store = MemStore()
    val http = FakeHttp(overpassJson)
    val noBackend = ContributionUploader(http, emptyList(), File(dir, "pending"))
    val s = OpenAreaFetcher(listOf(OverpassSource(http, listOf("https://a"))), OpenAreaCache(File(dir, "t.json")), store,
      noBackend, { _, _ -> "Morocco_North" }, { 1L }, {}).fetch(listOf(tile))
    assertEquals(4, s.points)
    assertEquals(0, s.uploaded)
    assertEquals(4, store.areas.values.single().size) // usable offline
    assertEquals(1, File(dir, "pending").listFiles()!!.size) // waits for a backend

    // backend down: kept; backend refuses (4xx): dropped; accepted: dropped
    val down = FakeHttp(IOException("no route to host"))
    assertEquals(0, ContributionUploader(down, listOf("https://backend"), File(dir, "pending")).flush())
    assertEquals(1, File(dir, "pending").listFiles()!!.size)
    val ok = FakeHttp(OpenHttpResponse(200, "{}".toByteArray()))
    assertEquals(1, ContributionUploader(ok, listOf("https://backend/"), File(dir, "pending")).flush())
    assertEquals("https://backend/contributions", ok.requests.single().first)
    assertEquals(0, File(dir, "pending").listFiles()!!.size)
  }

  @Test
  fun aServerThatDoesNotAnswerIsAskedOncePerRun() {
    val pending = File(tmp(), "pending").apply { mkdirs() }
    repeat(5) { File(pending, "osm_$it.json").writeText("{}") }
    val down = FakeHttp(*Array(5) { IOException("timeout") })
    assertEquals(0, ContributionUploader(down, listOf("https://a"), pending).flush())
    assertEquals(1, down.requests.size)
    assertEquals(5, pending.listFiles()!!.size)

    // the second server still gets everything
    val ok = OpenHttpResponse(200, "{}".toByteArray())
    val one = FakeHttp(IOException("timeout"), ok, ok, ok, ok, ok)
    assertEquals(5, ContributionUploader(one, listOf("https://a", "https://b"), pending).flush())
    assertEquals(1, one.requests.count { it.first.startsWith("https://a") })
    assertEquals(0, pending.listFiles()!!.size)
  }

  @Test
  fun uploadCarriesOnlyTheDataNoIdentifiers() {
    val dir = tmp()
    val http = FakeHttp(OpenHttpResponse(200, "{}".toByteArray()))
    val up = ContributionUploader(http, listOf("https://backend"), File(dir, "pending"))
    val pts = OverpassSource.parse(overpassJson, now) + OpenPoint(
      Hazard(id = "osm-n99", type = HazardType.FIXED_CAMERA, lat = 40.0, lon = 0.0, createdAt = now), "fixed_camera", "node/99",
    ) // outside the tile: left out, the backend would refuse the whole body
    up.enqueue(OverpassSource(http), tile, pts, now)
    up.flush()
    val body = JsonParser.parseString(http.requests.single().second).asJsonObject
    assertEquals(setOf("source", "licence", "area", "fetched_at", "points"), body.keySet())
    assertEquals("osm", body.get("source").asString)
    assertEquals("ODbL-1.0", body.get("licence").asString)
    val allowed = setOf("external_id", "type", "lat", "lon", "heading", "road", "maxspeed", "line")
    val points = body.getAsJsonArray("points").map { it.asJsonObject }
    assertEquals(4, points.size)
    points.forEach { assertTrue(it.keySet().toString(), allowed.containsAll(it.keySet())) }
    assertEquals("alpr_camera", points.first { it.get("external_id").asString == "node/12" }.get("type").asString)

    // a key-based provider's data never goes in the queue
    val keyed = object : OpenHazardSource {
      override val id = "here"
      override val licence = "proprietary"
      override val redistributable = false

      override fun covers(tile: GeoBox) = true

      override fun fetch(tile: GeoBox, nowUtc: String) = pts
    }
    up.enqueue(keyed, tile, pts, now)
    assertEquals(0, File(dir, "pending").listFiles()!!.size)
  }

  @Test
  fun rateLimitedBackendKeepsTheRestQueued() {
    val dir = tmp()
    val pending = File(dir, "pending")
    val up = ContributionUploader(FakeHttp(), listOf("https://backend"), pending)
    up.enqueue(OverpassSource(FakeHttp()), tile, OverpassSource.parse(overpassJson, now), now)
    up.enqueue(OverpassSource(FakeHttp()), GeoBox(35.5, -6.0, 36.0, -5.5), emptyList(), now)
    val http = FakeHttp(OpenHttpResponse(429, null, 600))
    assertEquals(0, ContributionUploader(http, listOf("https://backend"), pending).flush())
    assertEquals(1, http.requests.size) // stopped at the first 429
    assertEquals(2, pending.listFiles()!!.size)
  }

  private val sctText = """
    (ETRS89)

    Via         PK          Velocitat   X           Y
    A-2         445,35      120         288075,4643 4601625,063
    A-2         539,2-545,1 120         372486,608  4609908,13
    A-2         501,5-506,5 120         3401992,722 4612186,153
    AP-7        164         120         415032,9514 4589797,3114
  """.trimIndent() + "\n".repeat(1000)

  @Test
  fun sctRadarsParseLikeTheBackend() {
    val pts = SctRadarSource.parse(sctText.toByteArray(Charsets.ISO_8859_1), now)
    assertEquals(listOf("A-2@445.350", "A-2@539.200-545.100", "AP-7@164.000"), pts.map { it.externalId })
    val a2 = pts[0].hazard
    assertEquals(41.5382, a2.lat, 1e-3) // hazard-service/test_route_tools.py pins the same point
    assertEquals(0.4595, a2.lon, 1e-3)
    assertEquals("sct-A-2@445.350", a2.id)
    assertEquals("120", pts[0].maxspeed)
    assertEquals("A-2 (tram PK 539,2-545,1)", pts[1].hazard.road)
  }

  @Test
  fun sctOnlyAsksForCataloniaAndOnce() {
    val http = FakeHttp(sctText)
    val src = SctRadarSource(http)
    assertFalse("no sublicensing: stays on the phone", src.redistributable)
    assertFalse(src.covers(tile))
    val cat = GeoBox(41.0, 1.5, 42.0, 2.5)
    assertTrue(src.covers(cat))
    assertEquals(listOf("AP-7@164.000"), src.fetch(cat, now).map { it.externalId })
    src.fetch(GeoBox(41.5, 0.0, 42.0, 0.5), now)
    assertEquals(1, http.requests.size)
  }

  @Test
  fun corridorTilesFollowTheRouteOnce() {
    // a route going south from Barcelona-ish 41.4,2.1 to 40.8,0.9
    val route = doubleArrayOf(41.4, 2.1, 41.2, 1.7, 41.0, 1.2, 40.8, 0.9)
    val keys = OpenAreaTiles.corridorTiles(route, marginM = 500.0).map { it.key }
    assertEquals(keys.distinct(), keys)
    assertEquals("41.00,2.00,41.50,2.50", keys.first())
    assertTrue("40.50,0.50,41.00,1.00" in keys)
    assertTrue(OpenAreaTiles.tilesFor(GeoBox(35.1, -5.9, 35.2, -5.8)).single().key == "35.00,-6.00,35.50,-5.50")
  }

  @Test
  fun keyedProvidersAreOffWithoutKeyAndNeverRedistributable() {
    assertTrue(KeyedProviders.enabled({ "" }, FakeHttp()).isEmpty())
    assertTrue(KeyedProviders.enabled({ "some-key" }, FakeHttp()).isEmpty()) // no client written yet
    assertNull(KeyedProviders.ALL.firstOrNull { it.factory != null })
  }
}

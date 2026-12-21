package app.scarpirates.hazards

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionBundlesTest {
  private val cache = RegionBundleCache(Files.createTempDirectory("bundles").toFile())
  private val store = FakeStore()
  private val api = FakeApi()
  private val sync = RegionBundleSync(api, cache, store, clock = { 1000L })

  @Test
  fun downloadAppliesAndCachesThenFetchesConditionally() {
    api.next = downloaded("v1", "\"e1\"", row("osm-n1", "fixed_camera"), row("osm-n2", "alpr_camera"))
    assertEquals(BundleSyncOutcome.UPDATED, sync.onMapReady(MADRID))
    assertEquals(setOf("osm-n1", "osm-n2"), store.hazards.keys)
    // ALPR is its own surveillance category, never a speed-camera warning.
    assertEquals(HazardType.SURVEILLANCE_CAMERA, store.hazards["osm-n2"]!!.type)
    assertEquals("\"e1\"", cache.meta(MADRID)!!.etag)
    assertEquals("v1", cache.meta(MADRID)!!.version)

    api.next = BundleFetchResult.NotModified
    assertEquals(BundleSyncOutcome.UP_TO_DATE, sync.onMapReady(MADRID))
    assertEquals("\"e1\"", api.lastEtag)
  }

  @Test
  fun mapUpdateReplacesOnlyTheRegionsOwnRows() {
    store.seed(row("dgt-1", "fixed_camera")) // bundled snapshot row
    api.next = downloaded("v1", "e1", row("dgt-1", "fixed_camera"), row("osm-n1", "fixed_camera"))
    sync.onMapReady(MADRID)
    api.next = downloaded("v2", "e2", row("osm-n2", "fixed_camera"))
    assertEquals(BundleSyncOutcome.UPDATED, sync.onMapReady(MADRID))
    // osm-n1 came only with the old bundle -> gone; the seed row stays (offline fallback).
    assertEquals(setOf("dgt-1", "osm-n2"), store.hazards.keys)
  }

  @Test
  fun deletingTheMapDropsBundleAndOwnedRowsOnly() {
    store.seed(row("dgt-1", "fixed_camera"))
    api.next = downloaded("v1", "e1", row("dgt-1", "fixed_camera"), row("osm-n1", "fixed_camera"),
      row("osm-n9", "fixed_camera"))
    sync.onMapReady(MADRID)
    // A neighbouring region's bundle shares the border camera osm-n9.
    api.next = downloaded("v1", "e9", row("osm-n9", "fixed_camera"))
    sync.onMapReady(TOLEDO)

    sync.onMapDeleted(MADRID)
    assertNull(cache.meta(MADRID))
    assertEquals(setOf("dgt-1", "osm-n9"), store.hazards.keys)
    assertFalse(store.hasRegionBundle(MADRID))
    // osm-n9 was handed over to Toledo: deleting Toledo now removes it.
    sync.onMapDeleted(TOLEDO)
    assertEquals(setOf("dgt-1"), store.hazards.keys)
  }

  @Test
  fun backendDownFallsBackToCachedBundle() {
    api.next = downloaded("v1", "e1", row("osm-n1", "fixed_camera"))
    sync.onMapReady(MADRID)
    store.clear() // e.g. app data store reset

    api.next = BundleFetchResult.Failure("timeout")
    assertEquals(BundleSyncOutcome.OFFLINE, sync.onMapReady(MADRID))
    assertEquals(setOf("osm-n1"), store.hazards.keys)

    // No backend configured at all: same fallback, never a crash.
    store.clear()
    RegionBundleSync(null, cache, store).onMapReady(MADRID)
    assertEquals(setOf("osm-n1"), store.hazards.keys)
  }

  @Test
  fun noBundleOrBadBundleKeepsLocalData() {
    store.seed(row("dgt-1", "fixed_camera"))
    api.next = BundleFetchResult.NotFound
    assertEquals(BundleSyncOutcome.NO_BUNDLE, sync.onMapReady(MADRID))
    api.next = BundleFetchResult.Downloaded("not gzip".toByteArray(), "e", "v")
    assertEquals(BundleSyncOutcome.OFFLINE, sync.onMapReady(MADRID))
    assertEquals(setOf("dgt-1"), store.hazards.keys)
    assertNull(cache.meta(MADRID))
  }

  @Test
  fun franceNeverGetsCameraPoints() {
    api.next = downloaded("v1", "e1", row("fr-dz-2000-1-2", "danger_zone"), row("osm-n5", "fixed_camera"),
      row("osm-n6", "mobile_camera"), row("osm-n7", "red_light_camera"))
    sync.onMapReady("France_Ile-de-France_Paris")
    assertEquals(setOf("fr-dz-2000-1-2"), store.hazards.keys)
    assertEquals(HazardType.DANGER_ZONE, store.hazards["fr-dz-2000-1-2"]!!.type)
    assertTrue(RegionBundlePolicy.isFrance("France"))
    assertFalse(RegionBundlePolicy.isFrance("French Polynesia"))
  }

  @Test
  fun cacheRoundTripsRegionIdsWithSpaces() {
    cache.write("Spain_Community of Madrid", byteArrayOf(1, 2), "e", "v", 5L)
    assertEquals(listOf("Spain_Community of Madrid"), cache.regions())
    assertArrayEquals(byteArrayOf(1, 2), cache.read("Spain_Community of Madrid"))
    assertEquals(5L, cache.meta("Spain_Community of Madrid")!!.fetchedAtMillis)
  }

  @Test
  fun serverOnlyTypesMapToAppTypes() {
    assertEquals(HazardType.SURVEILLANCE_CAMERA, HazardType.fromWire("traffic_surveillance"))
    assertEquals(HazardType.SURVEILLANCE_CAMERA, HazardType.fromWire("alpr_camera"))
    assertEquals(HazardType.DANGER_ZONE, HazardType.fromWire("danger_zone"))
    assertEquals(HazardType.MOBILE_CAMERA, HazardType.fromWire("speed_watch_section"))
    assertEquals(HazardType.HAZARD, HazardType.fromWire("something_new"))
  }

  @Test
  fun publicServerFirstThenLan() {
    val public = FakeApi()
    val lan = FakeApi()
    val both = FallbackRegionBundleApi(listOf(public, lan))
    public.next = BundleFetchResult.NotModified
    lan.next = BundleFetchResult.Failure("unused")
    assertEquals(BundleFetchResult.NotModified, both.fetch(MADRID, "e"))
    assertEquals(null, lan.lastEtag) // LAN never asked
    public.next = BundleFetchResult.Failure("offline")
    lan.next = BundleFetchResult.NotModified
    assertEquals(BundleFetchResult.NotModified, both.fetch(MADRID, "e"))
    assertEquals("e", lan.lastEtag)
    lan.next = BundleFetchResult.NotFound
    assertTrue(both.fetch(MADRID, null) is BundleFetchResult.Failure) // retry later
    public.next = BundleFetchResult.NotFound
    assertEquals(BundleFetchResult.NotFound, both.fetch(MADRID, null))
  }

  @Test
  fun surveillanceAndDangerZoneHaveTheirOwnAlertDistance() {
    val d = HazardAlertThresholds()
    assertEquals(d.surveillanceM, d.forType(HazardType.SURVEILLANCE_CAMERA, 30.0), 0.0)
    assertEquals(d.dangerZoneM, d.forType(HazardType.DANGER_ZONE, 30.0), 0.0)
    assertFalse(HazardRouteFilter.isCamera(HazardType.SURVEILLANCE_CAMERA))
    assertEquals("hazards_surveillance_alerts", SURVEILLANCE_ALERTS_KEY)
    assertEquals("hazards_public_url", PUBLIC_URL_KEY)
  }

  private class FakeApi : RegionBundleApi {
    var next: BundleFetchResult = BundleFetchResult.NotFound
    var lastEtag: String? = null

    override fun fetch(regionId: String, etag: String?): BundleFetchResult {
      lastEtag = etag
      return next
    }
  }

  /** Mirrors HazardStore's region bookkeeping through the same RegionBundlePolicy. */
  private class FakeStore : RegionBundleStore {
    val hazards = LinkedHashMap<String, Hazard>()
    private val links = HashMap<String, MutableMap<String, Boolean>>()

    fun seed(vararg rows: Hazard) = rows.forEach { hazards[it.id] = it }

    fun clear() {
      hazards.clear()
      links.clear()
    }

    override fun hasRegionBundle(regionId: String) = regionId in links

    override fun applyRegionBundle(regionId: String, hazards: List<Hazard>) = replace(regionId, hazards, true)

    override fun removeRegionBundle(regionId: String) = replace(regionId, emptyList(), false)

    private fun replace(regionId: String, rows: List<Hazard>, keep: Boolean) {
      val plan = RegionBundlePolicy.plan(
        rows.map { it.id },
        links[regionId].orEmpty(),
        existsInStore = { it in hazards },
        linkedElsewhere = { id -> links.any { (r, l) -> r != regionId && id in l } },
      )
      rows.forEach { hazards[it.id] = it }
      plan.delete.forEach { hazards.remove(it) }
      plan.handOver.forEach { id -> links.entries.first { (r, l) -> r != regionId && id in l }.value[id] = true }
      if (keep) links[regionId] = plan.links.toMutableMap() else links.remove(regionId)
    }
  }

  private companion object {
    const val MADRID = "Spain_Community of Madrid"
    const val TOLEDO = "Spain_Castile-La Mancha"

    fun row(id: String, type: String) =
      HazardGson.create().fromJson(
        """{"id":"$id","type":"$type","lat":40.4,"lon":-3.7,"created_at":"2026-01-01T00:00:00Z"}""",
        Hazard::class.java,
      )

    fun downloaded(version: String, etag: String, vararg rows: Hazard): BundleFetchResult {
      val gson = HazardGson.create()
      val text = StringBuilder(
        """{"format_version":1,"kind":"hazard_snapshot","server_time":"2026-12-21T00:00:00Z",""" +
          """"bbox":[40,-4,41,-3],"count":${rows.size},"region_id":"x","version":"$version"}""" + "\n",
      )
      rows.forEach { text.append(gson.toJson(it)).append('\n') }
      val bytes = ByteArrayOutputStream()
      GZIPOutputStream(bytes).use { it.write(text.toString().toByteArray()) }
      return BundleFetchResult.Downloaded(bytes.toByteArray(), etag, version)
    }
  }
}

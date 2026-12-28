package app.scarpirates.hazards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Bugs found in the hunt of 2026-12-28 (BUGHUNT.md). All places are invented. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class BugHunt20261228Test {
  private val context get() = RuntimeEnvironment.getApplication()
  private val created = "2026-12-27T00:00:00Z"
  private val t0 = 1_798_400_000_000L

  @Before
  fun freshEngine() = HazardAlertService.applyDistanceFactor(1f)

  private fun camera(id: String, lat: Double, lon: Double = -3.0, heading: Int? = null) =
    Hazard(id = id, type = HazardType.FIXED_CAMERA, lat = lat, lon = lon, heading = heading, createdAt = created)

  private fun store(vararg hazards: Hazard) = HazardStore(context).run {
    upsert(hazards.toList())
    close()
  }

  private fun north(lat: Double, speed: Double = 25.0) = HazardFix(lat, -3.0, 0.0, speed)

  // BUG-001: Near / Normal / Far was stored and never used.

  @Test
  fun theWarningDistanceSettingChangesTheWarningDistance() {
    store(camera("far", 40.0060)) // 667 m ahead
    assertNull(HazardAlertService.nextAlert(context, north(40.0), null, t0))
    HazardSettings(context).setDistanceFactor(1.5f)
    assertEquals("far", HazardAlertService.nextAlert(context, north(40.0), null, t0 + 1_000)?.hazard?.id)
  }

  @Test
  fun changingTheWarningDistanceDoesNotRepeatAWarning() {
    store(camera("near", 40.0040)) // 445 m ahead
    assertNotNull(HazardAlertService.nextAlert(context, north(40.0), null, t0))
    HazardSettings(context).setDistanceFactor(1.5f)
    assertNull(HazardAlertService.nextAlert(context, north(40.0003), null, t0 + 1_000))
  }

  // BUG-002: on a road driven out and back only the first way counted.

  /** North 4 km and back on the other carriageway, 12 m to the west. */
  private val outAndBack = (0..40).flatMap { listOf(40.0 + it * 0.0009, -3.0) }.plus(
    (40 downTo 0).flatMap { listOf(40.0 + it * 0.0009, -3.00014) },
  ).toDoubleArray()

  @Test
  fun aCameraForTheWayBackIsKeptAndWarnsOnlyThere() {
    // It watches southbound traffic and stands nearest to the northbound side.
    val back = camera("back", 40.018, -2.9999, heading = 180)
    assertEquals(listOf(back), HazardRouteFilter.filter(listOf(back), outAndBack))
    store(back)
    var clock = t0
    val out = (0..38).mapNotNull {
      clock += 4_000
      HazardAlertService.nextAlert(context, HazardFix(40.0 + it * 0.0009, -3.0, 0.0, 25.0), outAndBack, clock)
    }
    assertEquals("not on the way out", 0, out.size)
    val home = (40 downTo 0).mapNotNull {
      clock += 4_000
      HazardAlertService.nextAlert(context, HazardFix(40.0 + it * 0.0009, -3.00014, 180.0, 25.0), outAndBack, clock)
    }
    assertEquals(listOf("back"), home.map { it.hazard.id })
  }

  @Test
  fun aCameraForTheOtherSideOfAOneWayDriveIsStillLeftOut() {
    val oneWay = (0..40).flatMap { listOf(40.0 + it * 0.0009, -3.0) }.toDoubleArray()
    assertTrue(HazardRouteFilter.filter(listOf(camera("back", 40.018, -2.9999, heading = 180)), oneWay).isEmpty())
  }

  // BUG-003: a server that gave up half way answers HTTP 200, and that emptied the area for a week.

  @Test
  fun anOverpassTimeoutIsNoAnswer() {
    val timedOut = """{"elements": [], "remark": "runtime error: Query timed out in \"query\" at line 3 after 121 seconds."}"""
    val asked = ArrayList<String>()
    val http = object : OpenHttp {
      override fun get(url: String) = error("not used")

      override fun post(url: String, contentType: String, body: ByteArray): OpenHttpResponse {
        asked.add(url)
        return OpenHttpResponse(200, timedOut.toByteArray())
      }
    }
    try {
      OverpassSource(http, listOf("a", "b")).fetch(GeoBox(35.0, -6.0, 35.5, -5.5), created)
      fail("an unfinished query was taken for an empty area")
    } catch (_: SourceBusyException) {
      assertEquals("the next server is asked", listOf("a", "b"), asked)
    }
  }

  // BUG-004: braking made the same police warning come again.

  @Test
  fun slowingDownDoesNotRepeatAWarning() {
    val engine = HazardAlertEngine()
    val police = listOf(Hazard(id = "p", type = HazardType.POLICE, lat = 40.0045, lon = -3.0, createdAt = created))
    assertNotNull(engine.onLocation(north(40.0, speed = 28.0), t0, police)) // 500 m ahead
    assertNull(engine.onLocation(north(40.0005, speed = 8.0), t0 + 3_000, police)) // 445 m, now 160 m is near
    assertNull(engine.onLocation(north(40.0031, speed = 8.0), t0 + 40_000, police)) // 155 m
  }

  // BUG-005: rows added while a sync ran were never fetched.

  @Test
  fun aSyncGoesOnFromTheTimeOfItsFirstRequest() {
    var asked = 0
    val api = object : HazardApi {
      override fun syncRegion(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, since: String?) =
        RegionSyncResult.Success("2026-12-28T00:00:%02dZ".format(asked++), emptyList())

      override fun uploadReports(reports: List<QueuedReport>) = error("not used")
    }
    val state = object : HazardSyncStateStore {
      override var lastServerTime: String? = null
      override var lastSyncAtMillis = 0L
    }
    val rows = HazardStore(context)
    assertTrue(HazardSync(api, rows, state).fullSync(HazardRegions.SPAIN))
    rows.close()
    assertTrue(asked > 1)
    assertEquals("2026-12-28T00:00:00Z", state.lastServerTime)
  }

  // BUG-006: the middle of a closed stretch, off the road, could close another road.

  @Test
  fun aClosedStretchIsClosedAtItsEndsOnly() {
    val closed = Hazard(id = "dgt-1", type = HazardType.CLOSURE, lat = 40.1, lon = -3.1, createdAt = created,
      line = listOf(listOf(40.0, -3.0), listOf(40.2, -3.2)))
    assertArrayEquals(doubleArrayOf(40.0, -3.0, 40.2, -3.2), RoadClosures.of(listOf(closed), enabled = true).latLons, 0.0)
  }

  // PERF-001: the route was measured anew for every repaint of the map.

  @Test
  fun repaintingTheMapMeasuresTheRouteOnce() {
    val zone = Hazard(id = "dgt-invive-1", type = HazardType.MOBILE_CAMERA, lat = 40.009, lon = -3.0, createdAt = created,
      line = listOf(listOf(40.0, -3.0), listOf(40.018, -3.0)))
    val reads = java.util.concurrent.Semaphore(0)
    val reader = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HazardStoreReader::class.java)) { _, method, _ ->
      if (method.name == "marks") reads.release()
      if (method.name == "marks") emptyList<Hazard>() else listOf(zone)
    } as HazardStoreReader
    val layer = HazardLayerController(reader, HazardSettings(context), HazardDirectionStore(context), null)
    val before = RoutePath.builds.get()
    repeat(3) {
      layer.renderViewport(39.9, -3.1, 40.1, -2.9, outAndBack.clone())
      assertTrue(reads.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS))
      Thread.sleep(300)
    }
    assertEquals(1, RoutePath.builds.get() - before)
  }

  @Test
  fun afterTheClockIsSetBackAreasAreFetchedAgain() {
    val file = java.io.File.createTempFile("tiles", ".json").apply { delete() }
    val cache = OpenAreaCache(file)
    val tile = GeoBox(40.0, -3.0, 40.1, -2.9)
    cache.markOk("osm", tile, t0)
    assertTrue(cache.skip("osm", tile, t0 + 1_000))
    assertTrue(!cache.skip("osm", tile, t0 - 30 * 86_400_000L))
    cache.markFailed("dgt", tile, t0, 60_000)
    assertTrue(cache.skip("dgt", tile, t0 + 1_000))
    assertTrue(!cache.skip("dgt", tile, t0 - 30 * 86_400_000L))
    file.delete()
  }
}

package app.scarpirates.hazards

import app.scarpirates.voice.CustomPromptKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * "Possible radar" zones ([HazardType.POSSIBLE_RADAR]): a stretch of road with its own line, warned
 * once per pass in either direction, never spoken or drawn as a camera at a known place. Through the
 * real path: database, search around the fix, route filter, alert engine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class PossibleRadarTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_766_400_000_000L

  /** Km north of the zone's south end, on the road (lon -6.0). */
  private fun at(northKm: Double, eastKm: Double = 0.0) =
    listOf(34.0 + northKm / KM_PER_DEG, -6.0 + eastKm / (KM_PER_DEG * Math.cos(Math.toRadians(34.0))))

  // 5 km of the N8, one point every 500 m, stored at its midpoint like every zone row.
  private val zone = Hazard(
    id = "ma-bo7052-row-test", type = HazardType.POSSIBLE_RADAR, lat = at(2.5)[0], lon = -6.0,
    createdAt = "2026-12-25T00:00:00Z", road = "N8", line = (0..10).map { at(it * 0.5) },
  )

  private fun camera(northKm: Double, heading: Int? = null, eastKm: Double = 0.0, road: String? = null) = Hazard(
    id = "osm-n1", type = HazardType.FIXED_CAMERA, lat = at(northKm, eastKm)[0], lon = at(northKm, eastKm)[1],
    heading = heading, createdAt = "2026-12-25T00:00:00Z", road = road,
  )

  @Before
  fun freshEngine() {
    HazardAlertService.applyDistanceFactor(1f)
  }

  private fun store(vararg rows: Hazard) {
    val store = HazardStore(context)
    try {
      store.upsert(rows.toList())
    } finally {
      store.close()
    }
  }

  /** Drives along the road from [fromKm] to [toKm] in 100 m steps at 25 m/s; every warning with its km. */
  private fun drive(
    fromKm: Double,
    toKm: Double,
    route: DoubleArray? = null,
    road: String? = null,
    answers: Map<String, UserDirection> = emptyMap(),
  ): List<Pair<Double, HazardAlert>> {
    val out = ArrayList<Pair<Double, HazardAlert>>()
    val heading = if (toKm > fromKm) 0.0 else 180.0
    val steps = Math.round(Math.abs(toKm - fromKm) / 0.1).toInt()
    for (i in 0..steps) {
      val km = fromKm + (toKm - fromKm) * i / steps
      val p = at(km)
      clock += 4_000
      HazardAlertService.nextAlert(context, HazardFix(p[0], p[1], heading, 25.0, road), route, clock, answers)?.let { out.add(km to it) }
    }
    return out
  }

  private fun route(fromKm: Double, toKm: Double): DoubleArray {
    val n = 100
    return DoubleArray(2 * (n + 1)) { i -> at(fromKm + (toKm - fromKm) * (i / 2) / n)[i % 2] }
  }

  @Test
  fun warnsOnceBeforeTheEntryInBothDirections() {
    store(zone)
    val north = drive(-3.0, 8.0)
    assertEquals(1, north.size)
    assertEquals(HazardType.POSSIBLE_RADAR, north[0].second.hazard.type)
    assertTrue("before the south end: ${north[0].first}", north[0].first in -0.8..0.0)
    assertEquals(5_000.0, north[0].second.zoneLengthM!!, 30.0)
    assertEquals(5, north[0].second.zoneKm)
    assertTrue(north[0].second.zoneForward)

    val south = drive(8.0, -3.0)
    assertEquals(1, south.size)
    assertTrue("before the north end: ${south[0].first}", south[0].first in 5.0..5.8)
    assertEquals(5_000.0, south[0].second.zoneLengthM!!, 30.0)
    assertFalse(south[0].second.zoneForward)
  }

  @Test
  fun joinedMidwayWarnsWithWhatIsLeftEitherWay() {
    store(zone)
    val north = drive(2.0, 8.0)
    assertEquals(1, north.size)
    assertEquals(0.0, north[0].second.distanceM, 0.0)
    assertEquals(3_000.0, north[0].second.zoneLengthM!!, 150.0)
    freshEngine()
    val south = drive(4.0, -3.0)
    assertEquals(1, south.size)
    assertEquals(4_000.0, south[0].second.zoneLengthM!!, 150.0)
    assertFalse(south[0].second.zoneForward)
  }

  @Test
  fun anotherRoadBesideTheZoneDoesNotWarn() {
    store(zone)
    for (other in listOf("N1", "RN1", "A1", "R408", "P6204", "N80")) {
      freshEngine()
      assertEquals(other, 0, drive(-3.0, 8.0, road = other).size)
    }
    // The same road, however it is written, and a road with no reference at all.
    for (same in listOf("N8", "RN8", "N 8", "RN 8", "Route Nationale N8", "Avenue Hassan II", null)) {
      freshEngine()
      assertEquals("$same", 1, drive(-3.0, 8.0, road = same).size)
    }
  }

  @Test
  fun moroccanRoadReferencesInBothSpellings() {
    assertEquals(setOf("N8"), WatchedZone.moroccanRefsIn("RN8"))
    assertEquals(setOf("N8"), WatchedZone.moroccanRefsIn("N8"))
    assertEquals(setOf("R408"), WatchedZone.moroccanRefsIn("RR408"))
    assertEquals(setOf("R408"), WatchedZone.moroccanRefsIn("R408"))
    assertEquals(setOf("P6204"), WatchedZone.moroccanRefsIn("RP6204"))
    assertEquals(setOf("P6204"), WatchedZone.moroccanRefsIn("P6204"))
    assertEquals(setOf("N8", "R417"), WatchedZone.moroccanRefsIn("N8;RR417"))
    assertEquals(setOf("N9"), WatchedZone.moroccanRefsIn("RN 09"))
    assertEquals(emptySet<String>(), WatchedZone.moroccanRefsIn("Avenue Mohammed V"))
    assertEquals(emptySet<String>(), WatchedZone.moroccanRefsIn(null))
    for ((zoneRoad, here) in listOf("R408" to "RR408", "RR408" to "R408", "P6204" to "RP6204", "N9" to "RN9")) {
      assertFalse("$zoneRoad / $here", WatchedZone.onOtherRoad(zone.copy(road = zoneRoad), here))
    }
    assertTrue(WatchedZone.onOtherRoad(zone, "N9"))
    assertTrue(WatchedZone.onOtherRoad(zone.copy(road = "R408"), "R418"))
  }

  @Test
  fun aCameraAheadInsideTheZoneSpeaksAndTheZoneStaysSilent() {
    store(zone, camera(3.0))
    for ((from, to) in listOf(-3.0 to 8.0, 8.0 to -3.0)) {
      freshEngine()
      val alerts = drive(from, to)
      assertEquals("$from -> $to: ${alerts.map { it.second.hazard.type }}", 1, alerts.size)
      assertEquals(HazardType.FIXED_CAMERA, alerts[0].second.hazard.type)
      assertNull("a camera is a place, not a zone", alerts[0].second.zoneKm)
      assertTrue(alerts[0].second.distanceM in 300.0..500.0)
    }
  }

  @Test
  fun aCameraBehindOrOnTheOtherSideDoesNotSilenceTheZone() {
    // Joined at km 4, northbound: the camera at km 3 is behind.
    store(zone, camera(3.0))
    val behind = drive(4.0, 8.0)
    assertEquals(listOf(HazardType.POSSIBLE_RADAR), behind.map { it.second.hazard.type })

    // The camera watches southbound traffic only: northbound it does not warn, so the zone must.
    freshEngine()
    store(camera(3.0, heading = 180))
    assertEquals(listOf(HazardType.POSSIBLE_RADAR), drive(-3.0, 8.0).map { it.second.hazard.type })
    freshEngine()
    assertEquals(listOf(HazardType.FIXED_CAMERA), drive(8.0, -3.0).map { it.second.hazard.type })

    // The driver said "other side": that camera is not spoken, so the zone is.
    freshEngine()
    store(camera(3.0))
    val answered = drive(-3.0, 8.0, answers = mapOf("osm-n1" to UserDirection.OPPOSITE))
    assertEquals(HazardType.POSSIBLE_RADAR, answered.first().second.hazard.type)
  }

  @Test
  fun aZoneWithACameraInsideIsStillPaintedPurpleAndWarnsWhenEnteredPastTheCamera() {
    val cam = camera(3.0)
    store(zone, cam)
    // Whole zone on the route, camera ahead: the camera speaks, the zone is silent, but all 5 km are purple.
    val through = route(-3.0, 8.0)
    assertEquals(listOf(HazardType.FIXED_CAMERA), drive(-3.0, 8.0, route = through).map { it.second.hazard.type })
    val both = listOf(zone, cam)
    val painted = HazardRouteHighlights.forRoute(both, HazardRouteFilter.filter(both, through), through)
    val i = painted.kinds.indexOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR)
    assertTrue("purple stretch missing: ${painted.kinds.toList()}", i >= 0)
    assertEquals(1, painted.kinds.count { it == HazardRouteHighlights.KIND_POSSIBLE_RADAR })
    assertEquals(at(0.0)[0], painted.latlons[4 * i], 1e-4)
    assertEquals(at(5.0)[0], painted.latlons[4 * i + 2], 1e-4)

    // Entered at km 3.5, past the camera (a side road joins there): the zone warns with what is left.
    freshEngine()
    val late = route(3.5, 8.0)
    val alerts = drive(3.5, 8.0, route = late)
    assertEquals(listOf(HazardType.POSSIBLE_RADAR), alerts.map { it.second.hazard.type })
    assertEquals(1_500.0, alerts[0].second.zoneLengthM!!, 150.0)
    val rest = HazardRouteHighlights.forRoute(both, HazardRouteFilter.filter(both, late), late)
    val j = rest.kinds.indexOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR)
    assertTrue(j >= 0)
    assertEquals(at(3.5)[0], rest.latlons[4 * j], 1e-4)
    assertEquals(at(5.0)[0], rest.latlons[4 * j + 2], 1e-4)

    // The same the other way: entered southbound at km 2.5, the camera at km 3 is behind.
    freshEngine()
    val south = drive(2.5, -3.0, route = route(2.5, -3.0))
    assertEquals(listOf(HazardType.POSSIBLE_RADAR), south.map { it.second.hazard.type })
    assertEquals(2_500.0, south[0].second.zoneLengthM!!, 150.0)
  }

  @Test
  fun aCameraOnAnotherRoadOrOutsideTheZoneDoesNotSilenceIt() {
    store(zone, camera(3.0, eastKm = 0.1))
    assertEquals(HazardType.POSSIBLE_RADAR, drive(-3.0, 8.0).first().second.hazard.type)
    freshEngine()
    store(camera(3.0, road = "A1"))
    assertEquals(HazardType.POSSIBLE_RADAR, drive(-3.0, 8.0).first().second.hazard.type)
    freshEngine()
    // 1.5 km past the zone: both warn, each at its own place.
    store(camera(6.5))
    assertEquals(listOf(HazardType.POSSIBLE_RADAR, HazardType.FIXED_CAMERA), drive(-3.0, 8.0).map { it.second.hazard.type })
  }

  @Test
  fun eachHasItsOwnSwitch() {
    store(zone, camera(3.0))
    val settings = HazardSettings(context)
    assertTrue("on unless the driver turns it off", settings.isTypeEnabled(HazardType.POSSIBLE_RADAR))
    assertTrue(settings.isAlertEnabled(HazardType.POSSIBLE_RADAR))

    settings.setTypeEnabled(HazardType.FIXED_CAMERA, false)
    assertEquals(listOf(HazardType.POSSIBLE_RADAR), drive(-3.0, 8.0).map { it.second.hazard.type })

    freshEngine()
    settings.setTypeEnabled(HazardType.FIXED_CAMERA, true)
    settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, false)
    assertEquals(listOf(HazardType.FIXED_CAMERA), drive(8.0, -3.0).map { it.second.hazard.type })

    freshEngine()
    settings.setTypeEnabled(HazardType.FIXED_CAMERA, false)
    assertEquals(0, drive(-3.0, 8.0).size)
  }

  @Test
  fun settingKeyMatchesTheSettingsScreen() {
    assertEquals("hazards_possible_radar", prefKey(HazardType.POSSIBLE_RADAR))
    val xml = File("../../app/src/main/res/xml/prefs_hazards.xml").readText()
    val switch = Regex("""<SwitchPreferenceCompat\s+android:key="hazards_possible_radar"[^>]*>""").find(xml)!!.value
    assertTrue(switch, "android:defaultValue=\"true\"" in switch)
    assertTrue(switch, "@string/pref_hazards_possible_radar" in switch)
  }

  @Test
  fun spokenAsAZoneNeverAsACamera() {
    val entering = HazardAlert(zone, 480.0, zoneLengthM = 5_000.0)
    assertEquals("Possible radar zone, next 5 kilometers", HazardAlertService.speech(entering))
    assertEquals("Possible radar zone, next 1 kilometer", HazardAlertService.speech(HazardAlert(zone, 0.0, zoneLengthM = 700.0)))
    for (alert in listOf(entering, HazardAlert(zone, 0.0, zoneLengthM = 2_400.0), HazardAlert(zone.copy(line = null), 300.0))) {
      val said = HazardAlertService.speech(alert)
      assertTrue(said, said.startsWith("Possible radar zone"))
      assertFalse(said, "camera" in said.lowercase())
    }
    // No recording of the driver's can say it: not the speed-camera one, not any other.
    assertNull(HazardPrompts.promptKey(HazardType.POSSIBLE_RADAR))
    assertEquals(CustomPromptKey.FIXED_CAMERA, HazardPrompts.promptKey(HazardType.FIXED_CAMERA))
  }

  @Test
  fun neverAskedAboutLikeACamera() {
    assertFalse(HazardRouteFilter.isCamera(HazardType.POSSIBLE_RADAR))
    assertFalse(HazardRouteFilter.needsDirectionAnswer(zone, emptyMap()))
    assertFalse(HazardRouteFilter.isOtherSide(zone, mapOf(zone.id to UserDirection.OPPOSITE)))
    assertFalse(HazardReporter.asksToConfirm(zone))
    assertFalse(CameraTwins.mergeable(zone))
  }

  @Test
  fun onARouteTheZoneIsCutToTheStretchDriven() {
    store(zone)
    // The route starts at km 2 inside the zone and goes on past its end.
    val out = route(2.0, 9.0)
    val alerts = drive(2.0, 9.0, route = out)
    assertEquals(1, alerts.size)
    assertEquals(3_000.0, alerts[0].second.zoneLengthM!!, 150.0)

    val painted = HazardRouteHighlights.forRoute(listOf(zone), HazardRouteFilter.filter(listOf(zone), out), out)
    assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), painted.kinds)
    assertEquals(at(2.0)[0], painted.latlons[0], 1e-4)
    assertEquals(at(5.0)[0], painted.latlons[2], 1e-4)

    // The route ends at km 3, inside the zone, coming from the south.
    val into = route(-4.0, 3.0)
    val cut = HazardRouteHighlights.forRoute(listOf(zone), HazardRouteFilter.filter(listOf(zone), into), into)
    assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), cut.kinds)
    assertEquals(at(0.0)[0], cut.latlons[0], 1e-4)
    assertEquals(at(3.0)[0], cut.latlons[2], 1e-4)

    // The whole zone on the route, driven southbound: all of it, whichever way the line runs.
    val back = route(8.0, -3.0)
    val whole = HazardRouteHighlights.forRoute(listOf(zone), HazardRouteFilter.filter(listOf(zone), back), back)
    assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), whole.kinds)
    assertEquals(setOf(at(0.0)[0], at(5.0)[0]).map { Math.round(it * 1e4) }.toSet(),
      setOf(whole.latlons[0], whole.latlons[2]).map { Math.round(it * 1e4) }.toSet())
  }

  @Test
  fun aRouteThatOnlyCrossesTheZoneOrRunsBesideItIsNotPainted() {
    val across = DoubleArray(2 * 51) { i -> at(2.5, -2.5 + 5.0 * (i / 2) / 50)[i % 2] }
    assertTrue(HazardRouteFilter.filter(listOf(zone), across).isEmpty())
    assertEquals(0, HazardRouteHighlights.forRoute(listOf(zone), emptyList(), across).kinds.size)
    val beside = DoubleArray(2 * 51) { i -> at(-2.0 + 9.0 * (i / 2) / 50, 0.4)[i % 2] }
    assertTrue(HazardRouteFilter.filter(listOf(zone), beside).isEmpty())
    store(zone)
    assertEquals(0, drive(-3.0, 8.0, route = beside).size)
  }

  @Test
  fun aSwitchedOffZoneIsNotPaintedOrDrawnOrSpoken() {
    val settings = HazardSettings(context)
    val cam = camera(7.0)
    val along = route(-3.0, 8.0)
    fun painted(): IntArray {
      // What HazardLayerController does with the rows in view before anything reaches the map.
      val enabled = HazardLayerController.enabledOnly(listOf(zone, cam), settings)
      return HazardRouteHighlights.forRoute(enabled, HazardRouteFilter.filter(enabled, along), along).kinds
    }
    try {
      assertEquals(listOf(zone, cam), HazardLayerController.enabledOnly(listOf(zone, cam), settings))
      assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), painted())

      settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, false)
      // The zone is gone from what is drawn, the camera is not.
      assertEquals(listOf(cam), HazardLayerController.enabledOnly(listOf(zone, cam), settings))
      assertEquals(0, painted().size)
      // And it does not speak, while the camera beyond it still does.
      store(zone, cam)
      assertEquals(listOf(cam.id), drive(-3.0, 8.0).map { it.second.hazard.id })

      settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, true)
      assertArrayEquals(intArrayOf(HazardRouteHighlights.KIND_POSSIBLE_RADAR), painted())
    } finally {
      settings.setTypeEnabled(HazardType.POSSIBLE_RADAR, true)
    }
    // A zone row that lost its line is no stretch: nothing to paint, and no camera-style warning.
    assertEquals(0, HazardRouteHighlights.build(listOf(zone.copy(line = null))).kinds.size)
  }

  @Test
  fun packRowsWithSourceAndLicenceLoadAndOlderOrUnknownRowsStillDo() {
    val gson = HazardGson.create()
    val row = """{"id":"ma-bo7052-row-297","type":"possible_radar","lat":33.5,"lon":-5.1,"created_at":"2021-12-30T00:00:00Z",
      |"confirms":0,"dismisses":0,"road":"N8","line":[[33.49,-5.12],[33.5,-5.1],[33.51,-5.08]],
      |"source":"ma-bo7052","license":"MA-official-text","license2":"ODbL-1.0","km_from":633,"km_to":638}""".trimMargin().replace("\n", "")
    val parsed = gson.fromJson(row, Hazard::class.java)
    assertEquals(HazardType.POSSIBLE_RADAR, parsed.type)
    assertTrue(WatchedZone.isZone(parsed))
    assertEquals(3, parsed.line!!.size)

    // A type this version has never heard of, with a line and extra fields: a plain hazard, no crash.
    val future = gson.fromJson(row.replace("possible_radar", "laser_zone_2031").replace("row-297", "x"), Hazard::class.java)
    assertEquals(HazardType.HAZARD, future.type)
    assertFalse(WatchedZone.isZone(future))
    // A row written before lines, sources or licences existed.
    val old = gson.fromJson("""{"id":"osm-n5","type":"fixed_camera","lat":33.5,"lon":-5.1,"created_at":"2026-01-01T00:00:00Z"}""", Hazard::class.java)
    assertEquals(HazardType.FIXED_CAMERA, old.type)
    assertNull(old.line)

    store(parsed, future, old)
    val store = HazardStore(context)
    try {
      assertEquals(setOf(parsed.id, future.id, "osm-n5"), store.ids())
      assertEquals(parsed, store.activeHazardById(parsed.id, "2026-12-25T00:00:00Z"))
      // Found from either end of its line, not only at its stored point.
      for (end in listOf(parsed.line!!.first(), parsed.line!!.last())) {
        val near = store.activeHazardsInBox("2026-12-25T00:00:00Z", end[0] - 0.005, end[1] - 0.005, end[0] + 0.005, end[1] + 0.005)
        assertTrue(near.any { it.id == parsed.id })
      }
    } finally {
      store.close()
    }
    val engine = HazardAlertEngine()
    assertEquals(null, engine.onLocation(HazardFix(10.0, 10.0, 0.0, 20.0), clock, listOf(parsed, future, old)))
  }

  @Test
  fun aDatabaseOfTheLastReleaseGainsZonesWithoutLosingAnything() {
    // Version 3 knew no possible_radar rows; the row arrives with the new pack after the upgrade.
    val before = listOf(camera(3.0), Hazard("local-abc", HazardType.POLICE, 34.0, -6.0, createdAt = "2026-12-22T00:00:00Z"))
    val reports = listOf(QueuedReport("abc", HazardType.POLICE, 34.0, -6.0, null, "2026-12-22T00:00:00Z"))
    OldDatabase.create(context, 3, before, reports)
    store(zone)
    val store = HazardStore(context)
    try {
      assertEquals(setOf("osm-n1", "local-abc", zone.id), store.ids())
      assertEquals(reports, store.pendingReports())
      assertEquals(zone, store.activeHazardById(zone.id, "2026-12-25T00:00:00Z"))
    } finally {
      store.close()
    }
    assertEquals(listOf(HazardType.FIXED_CAMERA), drive(8.0, 3.2).map { it.second.hazard.type })
  }

  private companion object {
    const val KM_PER_DEG = 111.195
  }

  @Test
  fun theRealZonesWarnOnceInEitherDirection() {
    // The five proven zones with the rows of the 2026-12-25 pack (test data until the final pack ships).
    val pack = File("src/test/resources/possible-radar-zones.hazards").inputStream().use { TripPack.read(it) }!!
    val zones = pack.rows.filter { it.type == HazardType.POSSIBLE_RADAR }
    assertEquals(5, zones.size)
    val store = HazardStore(context)
    try {
      TripPack.apply(store, pack.rows)
    } finally {
      store.close()
    }
    for (z in zones) for (line in listOf(z.line!!, z.line!!.reversed())) {
      freshEngine()
      // Approach from 1.5 km before the entry, along the zone's first leg carried backwards, then drive it all.
      val (a, b) = line[0] to line[1]
      val leg = metres(a, b)
      val start = listOf(a[0] + (a[0] - b[0]) * 1_500 / leg, a[1] + (a[1] - b[1]) * 1_500 / leg)
      val path = listOf(start) + line
      val alerts = ArrayList<HazardAlert>()
      for (k in 1 until path.size) {
        val (p, q) = path[k - 1] to path[k]
        val n = Math.max(1, (metres(p, q) / 100).toInt())
        val heading = (Math.toDegrees(Math.atan2((q[1] - p[1]) * Math.cos(Math.toRadians(p[0])), q[0] - p[0])) + 360) % 360
        for (i in 0 until n) {
          clock += 4_000
          val fix = HazardFix(p[0] + (q[0] - p[0]) * i / n, p[1] + (q[1] - p[1]) * i / n, heading, 25.0, null)
          HazardAlertService.nextAlert(context, fix, null, clock, emptyMap())?.let { alerts.add(it) }
        }
      }
      assertEquals("${z.id}: ${alerts.map { it.hazard.id }}", listOf(z.id), alerts.map { it.hazard.id })
      assertTrue("${z.id} warned ${alerts[0].distanceM} m before", alerts[0].distanceM in 1.0..1_000.0)
      assertEquals(z.id, 5_000.0, alerts[0].zoneLengthM!!, 100.0)
    }
  }

  private fun metres(a: List<Double>, b: List<Double>) =
    Math.hypot((a[0] - b[0]) * 111_132.0, (a[1] - b[1]) * 111_320.0 * Math.cos(Math.toRadians(a[0])))
}

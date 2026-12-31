package app.scarpirates.hazards

import android.content.Context
import android.os.Looper
import android.os.Parcel
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.organicmaps.sdk.routing.RoutePointInfo
import java.io.File
import java.util.zip.GZIPInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The card of a camera on the map, over the real database, answers, route filter and alert path. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class CameraCardTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val prefs get() = context.getSharedPreferences("hazards_directions", Context.MODE_PRIVATE)
  private val directions get() = HazardDirectionStore(context)

  /** Km north / east of 34 N, 5 W. */
  private fun at(northKm: Double, eastKm: Double = 0.0) = listOf(34.0 + northKm / 111.132, -5.0 + eastKm / 92.29)

  private fun camera(id: String, type: HazardType = HazardType.FIXED_CAMERA, heading: Int? = null, km: Double = 5.0) =
    Hazard(id, type, at(km)[0], at(km)[1], heading = heading, createdAt = "2026-12-22T00:00:00Z", road = "N-0")

  private val plain = camera("osm-test-plain")
  private val northRoute = at(0.0).toDoubleArray() + at(10.0).toDoubleArray()

  @Before
  fun fresh() {
    HazardAlertService.applyDistanceFactor(1f)
    HazardAlertService.reset()
  }

  private fun put(vararg rows: Hazard) = store { it.upsert(rows.toList()) }

  private fun <T> store(block: (HazardStore) -> T): T {
    val store = HazardStore(context)
    try {
      return block(store)
    } finally {
      store.close()
    }
  }

  private class Told {
    var times = 0
    var info: CameraCard.Info? = null
  }

  private fun settle(told: Told): CameraCard.Info? {
    CameraCard.awaitWrites()
    assertEquals("only the main thread is told", 0, told.times)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, told.times)
    return told.info
  }

  private fun load(id: String): CameraCard.Info? {
    val told = Told()
    CameraCard.load(context, id) { told.times++; told.info = it }
    return settle(told)
  }

  private fun answer(id: String, answer: UserDirection?): CameraCard.Info? {
    val told = Told()
    CameraCard.answer(context, id, answer) { told.times++; told.info = it }
    return settle(told)
  }

  private fun asks(h: Hazard) = HazardRouteFilter.needsDirectionAnswer(h, directions.all())

  /** Drives the 10 km north past the camera at 5 km (or back south); the first warning about a hazard, if any. */
  private fun drive(south: Boolean = false, route: DoubleArray? = null): HazardAlert? {
    HazardAlertService.reset()
    for (step in 0..100) {
      val km = if (south) 10.0 - step / 10.0 else step / 10.0
      val fix = HazardFix(at(km)[0], at(km)[1], if (south) 180.0 else 0.0, 25.0)
      HazardAlertService.nextAlert(context, fix, route, 1_798_300_000_000L + step * 4_000L, directions.all())?.let { return it }
    }
    return null
  }

  private fun shownOnRoute(h: Hazard, route: DoubleArray) =
    HazardRouteFilter.filter(listOf(h), route, overrides = directions.all()).isNotEmpty()

  @Test
  fun aCameraNobodyAnsweredForHasNoAnswer() {
    put(plain)
    val info = load(plain.id)!!
    assertEquals(plain.id, info.camera.id)
    assertEquals("N-0", info.camera.road)
    assertEquals(CameraCard.Source.OSM, info.source)
    assertFalse(info.isZone)
    assertNull(info.answer)
  }

  @Test
  fun everyAnswerCanBeGivenChangedAndCleared() {
    put(plain)
    for (first in UserDirection.entries) {
      for (second in UserDirection.entries) {
        assertEquals(first, answer(plain.id, first)!!.answer)
        assertEquals(first, directions.get(plain.id))
        assertEquals(second, answer(plain.id, second)!!.answer)
        assertEquals(second, load(plain.id)!!.answer)
      }
      assertNull(answer(plain.id, null)!!.answer)
      assertNull(directions.get(plain.id))
      assertFalse(prefs.getString("overrides", "")!!.contains(plain.id))
    }
  }

  @Test
  fun quickTapsEndWithTheLastOne() {
    put(plain)
    val seen = ArrayList<UserDirection?>()
    for (a in listOf(UserDirection.OURS, UserDirection.OPPOSITE, null, UserDirection.UNSURE)) {
      CameraCard.answer(context, plain.id, a) { seen.add(it!!.answer) }
    }
    CameraCard.awaitWrites()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(UserDirection.OURS, UserDirection.OPPOSITE, null, UserDirection.UNSURE), seen)
    assertEquals(UserDirection.UNSURE, directions.get(plain.id))
  }

  @Test
  fun mySideCanBeTakenBackAndTheQuestionReturns() {
    for (type in listOf(HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA, HazardType.RED_LIGHT_CAMERA)) {
      val h = camera("osm-test-$type", type)
      put(h)
      assertTrue(asks(h))
      answer(h.id, UserDirection.OURS)
      assertFalse(asks(h))
      answer(h.id, null)
      assertTrue(asks(h))
      answer(h.id, UserDirection.OURS)
      answer(h.id, UserDirection.UNSURE)
      assertTrue("not sure is asked again", asks(h))
      answer(h.id, UserDirection.OPPOSITE)
      assertTrue(asks(h))
    }
  }

  @Test
  fun theMapMarkAndTheAlertFollowTheAnswer() {
    put(plain)
    assertFalse(HazardRouteFilter.isOtherSide(plain, directions.all()))
    answer(plain.id, UserDirection.OPPOSITE)
    // Still an alert, which reopens the approach question; HazardAlertService does not speak it.
    assertEquals(plain.id, drive(route = northRoute)!!.hazard.id)
    assertTrue(HazardRouteFilter.isOtherSide(plain, directions.all()))
    answer(plain.id, UserDirection.OURS)
    assertFalse(HazardRouteFilter.isOtherSide(plain, directions.all()))
    assertEquals(plain.id, drive(route = northRoute)!!.hazard.id)
  }

  @Test
  fun anAnswerWinsOverTheCamerasOwnHeading() {
    val southbound = camera("dgt-test-south", heading = 180)
    put(southbound)
    assertFalse("its data decides", shownOnRoute(southbound, northRoute))
    assertNull(drive(route = northRoute))
    assertNull(drive())
    assertEquals(southbound.id, drive(south = true)!!.hazard.id)

    answer(southbound.id, UserDirection.OURS)
    assertTrue(shownOnRoute(southbound, northRoute))
    assertEquals(southbound.id, drive(route = northRoute)!!.hazard.id)
    assertEquals(southbound.id, drive()!!.hazard.id)

    answer(southbound.id, UserDirection.OPPOSITE)
    assertTrue("drawn green", shownOnRoute(southbound, northRoute))
    assertTrue(HazardRouteFilter.isOtherSide(southbound, directions.all()))

    for (none in listOf(UserDirection.UNSURE, null)) {
      answer(southbound.id, none)
      assertFalse(shownOnRoute(southbound, northRoute))
      assertNull(drive(route = northRoute))
      assertNull(drive())
    }
    assertFalse("a known heading is never asked about", asks(southbound))
  }

  @Test
  fun aZoneHasNoSideToChoose() {
    val zone = camera("dgt-test-zone", HazardType.MOBILE_CAMERA).copy(line = listOf(at(0.0), at(10.0)))
    put(zone)
    assertTrue(load(zone.id)!!.isZone)
    val info = answer(zone.id, UserDirection.OPPOSITE)!!
    assertTrue(info.isZone)
    assertNull(info.answer)
    assertNull(directions.get(zone.id))
  }

  @Test
  fun anAverageSpeedSectionIsACameraWithASide() {
    val section = camera("dgt-test-mid").copy(line = listOf(at(4.0), at(6.0)))
    put(section)
    assertFalse(load(section.id)!!.isZone)
    assertEquals(UserDirection.OURS, answer(section.id, UserDirection.OURS)!!.answer)
  }

  @Test
  fun theDriversOwnMarksKeepTheirOwnCard() {
    val mark = camera(RadarHere.MARK_PREFIX + "test", heading = 0)
    put(mark)
    assertFalse(CameraCard.isCameraId(mark.id, false))
    assertNull(load(mark.id))
    assertNull(answer(mark.id, UserDirection.OPPOSITE))
    assertNull(directions.get(mark.id))
    assertNotNull(store { it.activeHazardById(mark.id, "2026-12-25T00:00:00Z") })
  }

  @Test
  fun otherHazardsAreNoCameras() {
    val jam = camera("dgt-live-test", HazardType.TRAFFIC_JAM)
    val cctv = camera("osm-test-cctv", HazardType.SURVEILLANCE_CAMERA)
    put(jam, cctv)
    for (h in listOf(jam, cctv)) {
      assertNull(load(h.id))
      assertNull(answer(h.id, UserDirection.OURS))
    }
    assertTrue(directions.all().isEmpty())
  }

  @Test
  fun anUnknownOrDeletedCameraChangesNothing() {
    assertNull(load("osm-test-unknown"))
    assertNull(answer("osm-test-unknown", UserDirection.OURS))
    assertNull(answer("", null))

    val expired = camera("local-test", HazardType.MOBILE_CAMERA).copy(expiresAt = "2020-01-01T00:00:00Z")
    put(expired)
    assertNull(answer(expired.id, UserDirection.OURS))

    val area = camera("osm-test-area")
    store { it.applyRegionBundle("test", listOf(area)) }
    assertNotNull(load(area.id))
    store { it.removeRegionBundle("test") }
    assertNull(answer(area.id, UserDirection.OPPOSITE))
    assertTrue(directions.all().isEmpty())
  }

  @Test
  fun theOtherAnswersAndTheirFormatStayAsTheyAre() {
    val stored = (1..16).associate { "osm-test-old$it" to UserDirection.entries[it % 3] }
    prefs.edit().putString("overrides", JSONObject(stored.mapValues { it.value.name }).toString()).commit()
    assertEquals(stored, directions.all())
    put(plain, camera("osm-test-old1"))

    answer(plain.id, UserDirection.OURS)
    answer(plain.id, null)
    assertEquals(stored, directions.all())
    answer("osm-test-old1", null)
    assertEquals(stored - "osm-test-old1", directions.all())

    val json = JSONObject(prefs.getString("overrides", null)!!)
    assertEquals(15, json.length())
    assertEquals(stored["osm-test-old2"]!!.name, json.getString("osm-test-old2"))
  }

  @Test
  fun onlyAHazardIdIsTakenForACamera() {
    for (id in listOf("osm-n123", "dgt-0a1b-mid", "sct-AP-7@343.000", "madrid-1", "lufop-9", "mapillary-1", "r-55", "local-0c",
      "madrid-redlight-3", "nvdb-section-1", "nsw-redlight-a", "act-1", "dc-1", "toronto-1", "calgary-1", "quebec-1",
      "bottrop-1", "lisbon-1", "taiwan-1", "hk-redlight-1", "fr-1", "qa-1")) {
      assertTrue(id, CameraCard.isCameraId(id, false))
      assertFalse("a place on the map: $id", CameraCard.isCameraId(id, true))
    }
    for (text in listOf(null, "", "Restaurant", "Café · Wi-Fi", "Drive-through", "speed camera", "drive-through", "wi-fi",
      "40.41, -3.70", "osm- place", RadarHere.MARK_PREFIX + "1")) {
      assertFalse("$text", CameraCard.isCameraId(text, false))
    }
  }

  @Test
  fun everyCameraOfThePacksHasAKnownSource() {
    val packs = listOf("radarsOwn/assets/hazards/trip-es-ma", "radarsSellable/assets/hazards/trip-es-ma", "main/assets/hazards/spain", "debug/assets/hazards/spain")
    for (pack in packs) {
      val lines = GZIPInputStream(File("../../app/src/$pack.hazards").inputStream()).bufferedReader().readLines()
      val ids = lines.drop(1).filter { it.startsWith("{") }.map(::JSONObject)
        .filter { it.optString("type").endsWith("_camera") }.map { it.getString("id") }
      assertTrue("$pack: ${ids.size}", ids.size > 2_000)
      assertEquals(pack, emptyList<String>(), ids.filterNot { CameraCard.isCameraId(it, false) })
    }
  }

  private fun place(subtitle: String, types: Array<String>? = null, route: RoutePointInfo? = null) =
    MapObject(MapObject.POI, "Camera", "", subtitle, "", 34.0, -5.0, "", route, MapObject.OPENING_MODE_PREVIEW, "", "", 0, types)

  @Test
  fun anIdIsNeverLeftWhereTheDriverReadsIt() {
    for (id in listOf("osm-test-1", "nsw-redlight-test", RadarHere.MARK_PREFIX + "test")) {
      val opened = place(id)
      CameraCard.separateId(opened)
      assertEquals(id, opened.markId)
      assertEquals("", opened.subtitle)
      assertEquals("Camera", opened.title)
      CameraCard.separateId(opened)
      assertEquals("a second look keeps it", id, opened.markId)
      val parcel = Parcel.obtain()
      opened.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      assertEquals(id, MapObject.CREATOR.createFromParcel(parcel).markId)
      parcel.recycle()
    }
  }

  @Test
  fun aPlaceKeepsItsSubtitle() {
    for (o in listOf(place("Drive-through"), place("wi-fi"), place(""), place("osm-test", arrayOf("shop")))) {
      val before = o.subtitle
      CameraCard.separateId(o)
      assertEquals(before, o.subtitle)
      assertNull(o.markId)
    }
  }

  /** What the card says about both answers: they hold on every drive past the camera. */
  @Test
  fun anAnswerCountsWhicheverWayHeDrives() {
    val southRoute = at(10.0).toDoubleArray() + at(0.0).toDoubleArray()
    for (heading in listOf(null, 0, 180)) {
      val h = camera("osm-test-way-$heading", heading = heading)
      store { it.applyRegionBundle("test", listOf(h)) }
      answer(h.id, UserDirection.OURS)
      for (south in listOf(false, true)) for (route in listOf(null, if (south) southRoute else northRoute)) {
        val alert = drive(south, route)
        assertEquals("heading $heading south $south", h.id, alert?.hazard?.id)
        assertFalse(HazardRouteFilter.isOtherSide(alert!!.hazard, directions.all()))
      }
      answer(h.id, UserDirection.OPPOSITE)
      for (south in listOf(false, true)) for (route in listOf(null, if (south) southRoute else northRoute)) {
        // An alert on the screen at most; HazardAlertService speaks none that is on the other side.
        drive(south, route)?.let { assertTrue(HazardRouteFilter.isOtherSide(it.hazard, directions.all())) }
      }
      store { it.removeRegionBundle("test") }
    }
  }

  @Test
  fun theSourceComesFromTheId() {
    assertEquals(CameraCard.Source.DGT, CameraCard.sourceOf("dgt-1"))
    assertEquals(CameraCard.Source.SCT, CameraCard.sourceOf("sct-1"))
    assertEquals(CameraCard.Source.MADRID, CameraCard.sourceOf("madrid-1"))
    assertEquals(CameraCard.Source.LUFOP, CameraCard.sourceOf("lufop-1"))
    assertEquals(CameraCard.Source.MAPILLARY, CameraCard.sourceOf("mapillary-1"))
    assertEquals(CameraCard.Source.DRIVER, CameraCard.sourceOf("local-1"))
    assertEquals(CameraCard.Source.REPORT, CameraCard.sourceOf("r-1"))
    assertNull(CameraCard.sourceOf("other-1"))
  }

  @Test
  fun headingsReadAsEighthsOfTheCompass() {
    val expected = mapOf(0 to 0, 22 to 0, 23 to 1, 45 to 1, 90 to 2, 135 to 3, 180 to 4, 225 to 5, 270 to 6, 315 to 7, 337 to 7, 338 to 0, 359 to 0)
    for ((deg, eighth) in expected) assertEquals("$deg", eighth, CameraCard.compassEighth(deg))
  }
}

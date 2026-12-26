package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Store faults found by the first review of the radar-zone work, each with the case that showed it. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class StoreReviewFixesTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun cam(id: String, lat: Double, type: HazardType = HazardType.FIXED_CAMERA, heading: Int? = null) =
    Hazard(id = id, type = type, lat = lat, lon = -3.0, heading = heading, createdAt = "2026-12-22T00:00:00Z")

  @Before
  fun clean() {
    context.deleteDatabase("hazards.db")
  }

  @After
  fun cleanAgain() {
    context.deleteDatabase("hazards.db")
  }

  @Test
  fun aPackThatSwapsAnOfficialCameraForItsOsmRowKeepsTheOsmRow() {
    val store = HazardStore(context)
    try {
      val official = cam("dgt-x", 40.0)
      val osm = cam("osm-n1", 40.0002) // 22 m away: the same camera
      val far = cam("dgt-far", 41.0)
      TripPack.apply(store, listOf(official, far))
      assertEquals(setOf("dgt-x", "dgt-far"), store.ids())
      // The next pack no longer has the official row and brings OpenStreetMap's instead.
      TripPack.apply(store, listOf(osm, far))
      assertEquals(setOf("osm-n1", "dgt-far"), store.ids())
      // And back: the official row returns, the OpenStreetMap one is its twin again.
      TripPack.apply(store, listOf(official, osm, far))
      assertEquals(setOf("dgt-x", "dgt-far"), store.ids())
    } finally {
      store.close()
    }
  }

  @Test
  fun anOfficialRowTheBundleKeepsStillCoversItsOsmTwin() {
    val store = HazardStore(context)
    try {
      TripPack.apply(store, listOf(cam("dgt-x", 40.0)))
      TripPack.apply(store, listOf(cam("dgt-x", 40.0), cam("osm-n1", 40.0002)))
      assertEquals(setOf("dgt-x"), store.ids())
      // An official row another region still holds covers the twin too.
      store.applyRegionBundle("Spain_Madrid", listOf(cam("madrid-m30", 40.5)))
      TripPack.apply(store, listOf(cam("dgt-x", 40.0), cam("osm-n2", 40.5002)))
      assertEquals(setOf("dgt-x", "madrid-m30"), store.ids())
    } finally {
      store.close()
    }
  }

  @Test
  fun theVersion4RepairCountsMadridRowsAsOfficial() {
    val rows = listOf(
      cam("madrid-redlight-1", 40.4, HazardType.RED_LIGHT_CAMERA),
      cam("osm-n1", 40.4002, HazardType.RED_LIGHT_CAMERA), // its twin
      cam("madrid-m30-1", 40.45),
      cam("osm-n2", 40.4502), // its twin
      cam("osm-n3", 40.4502, HazardType.RED_LIGHT_CAMERA), // another type: stays
      cam("osm-n4", 40.6),
    )
    OldDatabase.create(context, 3, rows)
    val store = HazardStore(context)
    try {
      assertEquals(setOf("madrid-redlight-1", "madrid-m30-1", "osm-n3", "osm-n4"), store.ids())
      assertEquals(rows.map { it.id }.toSet() - store.ids(), CameraTwins.coveredOsmIds(rows))
    } finally {
      store.close()
    }
  }

  // ---- The driver's direction answers follow a camera whose row is replaced ----
  // All coordinates here are made up.

  private val answers get() = HazardDirectionStore(context)

  private fun forget() {
    for (id in answers.all().keys) answers.clear(id)
  }

  @Test
  fun anAnswerFollowsACameraThatChangesItsId() {
    forget()
    val store = HazardStore(context)
    try {
      val relation = cam("osm-r500", 40.0, HazardType.RED_LIGHT_CAMERA, heading = 10)
      val node = cam("osm-n700", 40.0, HazardType.RED_LIGHT_CAMERA, heading = 20)
      TripPack.apply(store, listOf(relation, cam("dgt-far", 41.0)))
      answers.set("osm-r500", UserDirection.OPPOSITE)
      answers.set("dgt-far", UserDirection.OURS)
      // The next pack stores the same device under its node id, at the same place.
      TripPack.apply(store, listOf(node, cam("dgt-far", 41.0)))
      assertEquals(setOf("osm-n700", "dgt-far"), store.ids())
      assertEquals(UserDirection.OPPOSITE, answers.get("osm-n700"))
      // Nothing is deleted: the old id keeps its answer, the others are untouched.
      assertEquals(mapOf("osm-r500" to UserDirection.OPPOSITE, "osm-n700" to UserDirection.OPPOSITE, "dgt-far" to UserDirection.OURS), answers.all())
      // Applying again changes nothing.
      TripPack.apply(store, listOf(node, cam("dgt-far", 41.0)))
      assertEquals(3, answers.all().size)
      assertEquals(UserDirection.OPPOSITE, answers.get("osm-n700"))
    } finally {
      store.close()
      forget()
    }
  }

  @Test
  fun anAnswerFollowsAnOsmCameraMergedIntoTheOfficialRow() {
    forget()
    val store = HazardStore(context)
    try {
      store.upsert(listOf(cam("osm-n1", 40.0002)))
      answers.set("osm-n1", UserDirection.OURS)
      // The official row of the same camera arrives 22 m away (a sync, a bundle, the pack): the OSM twin goes.
      store.upsert(listOf(cam("dgt-x", 40.0)))
      assertEquals(setOf("dgt-x"), store.ids())
      assertEquals(UserDirection.OURS, answers.get("dgt-x"))
      assertEquals(UserDirection.OURS, answers.get("osm-n1"))
    } finally {
      store.close()
      forget()
    }
  }

  @Test
  fun anAnswerIsNotMovedWhenItIsNotClearWhichRowTookThePlace() {
    forget()
    val store = HazardStore(context)
    try {
      TripPack.apply(store, listOf(cam("osm-r500", 40.0)))
      answers.set("osm-r500", UserDirection.OURS)
      // Two cameras within 50 m take its place: which one the driver meant cannot be told.
      TripPack.apply(store, listOf(cam("osm-n1", 40.0001), cam("osm-n2", 39.9999)))
      assertEquals(mapOf("osm-r500" to UserDirection.OURS), answers.all())

      // Nothing within 50 m, another type, or the other direction: not moved either.
      answers.set("osm-n1", UserDirection.OPPOSITE)
      TripPack.apply(store, listOf(cam("osm-n2", 39.9999), cam("osm-n3", 40.0011)))
      assertEquals(null, answers.get("osm-n3"))
      TripPack.apply(store, listOf(cam("osm-n1", 40.0001, heading = 10)))
      answers.set("osm-n1", UserDirection.OPPOSITE)
      TripPack.apply(store, listOf(cam("osm-n4", 40.0001, HazardType.RED_LIGHT_CAMERA), cam("osm-n5", 40.5)))
      TripPack.apply(store, listOf(cam("osm-n1", 40.0001, heading = 10), cam("osm-n5", 40.5)))
      TripPack.apply(store, listOf(cam("osm-n6", 40.0001, heading = 190), cam("osm-n5", 40.5)))
      assertEquals(mapOf("osm-r500" to UserDirection.OURS, "osm-n1" to UserDirection.OPPOSITE), answers.all())
    } finally {
      store.close()
      forget()
    }
  }

  @Test
  fun anAnswerNeverGoesToACameraThatOnlyStandsClose() {
    forget()
    val store = HazardStore(context)
    try {
      // A camera without a heading leaves; an unrelated one arrives 40 m away (the other carriageway).
      TripPack.apply(store, listOf(cam("osm-r500", 40.0), cam("osm-r600", 40.2), cam("osm-r700", 40.4), cam("osm-r800", 40.6)))
      answers.set("osm-r500", UserDirection.OPPOSITE)
      answers.set("osm-r600", UserDirection.OURS)
      answers.set("osm-r700", UserDirection.OPPOSITE)
      answers.set("osm-r800", UserDirection.OURS)
      TripPack.apply(store, listOf(
        cam("osm-n9", 40.00036),            // no heading, another object: nothing says it is the same camera
        cam("osm-n10", 40.20036, heading = 90), // the old row had no heading
        cam("osm-n700", 40.4),              // the same object under its node id, but "other side" and no heading
        cam("osm-n800", 40.6),              // a relation and a node that happen to share a number are two objects
      ))
      assertEquals(null, answers.get("osm-n9"))
      assertEquals(null, answers.get("osm-n10"))
      assertEquals(null, answers.get("osm-n700"))
      assertEquals(null, answers.get("osm-n800"))
      assertEquals(4, answers.all().size)
    } finally {
      store.close()
      forget()
    }
  }

  @Test
  fun answersGivenFromTwoThreadsAtOnceAreAllKept() {
    forget()
    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    try {
      // Each thread has its own store object, as the worker and the map screen do.
      val jobs = (0 until 4).map { k ->
        pool.submit { val mine = HazardDirectionStore(context); for (i in 0 until 100) mine.set("osm-n$k-$i", UserDirection.OURS) }
      }
      jobs.forEach { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(400, answers.all().size)
    } finally {
      pool.shutdownNow()
      forget()
    }
  }

  @Test
  fun aRowThatAlreadyHasAnAnswerKeepsItsOwn() {
    forget()
    val store = HazardStore(context)
    try {
      store.upsert(listOf(cam("osm-n1", 40.0002)))
      answers.set("osm-n1", UserDirection.OURS)
      answers.set("dgt-x", UserDirection.OPPOSITE)
      store.upsert(listOf(cam("dgt-x", 40.0)))
      assertEquals(UserDirection.OPPOSITE, answers.get("dgt-x"))
    } finally {
      store.close()
      forget()
    }
  }

  // ---- A row whose line has a broken point ----

  /** A possible-radar zone as a bundle could deliver it: the middle point of its line lost a number. */
  private fun brokenZone(): Hazard = HazardGson.create().fromJson(
    """{"id":"ma-bo7052-row-bad","type":"possible_radar","lat":34.02,"lon":-6.0,"created_at":"2026-12-25T00:00:00Z",
      |"road":"N8","line":[[34.0,-6.0],[34.02],[34.04,-6.0]]}""".trimMargin(), Hazard::class.java,
  )

  @Test
  fun aZoneWithABrokenPointFromABundleIsNeverAZoneAndSilencesNothing() {
    val raw = brokenZone()
    assertEquals(3, raw.line!!.size)
    assertEquals(1, raw.line!![1].size)
    // As parsed, before any store: not a zone, and nothing that reads it throws.
    assertEquals(false, WatchedZone.isZone(raw))
    assertEquals(null, WatchedZone.ends(raw))
    assertEquals(0, HazardRouteHighlights.build(listOf(raw)).kinds.size)
    val route = DoubleArray(2 * 101) { i -> if (i % 2 == 0) 33.97 + 0.1 * (i / 2) / 100 else -6.0 }
    HazardRouteFilter.filter(listOf(raw), route)
    assertEquals(0, HazardRouteHighlights.forRoute(listOf(raw), listOf(raw), route).kinds.size)
    assertEquals(null, RoutePath(route).stretchOn(raw))

    val camera = cam("osm-n1", 34.03).copy(lon = -6.0)
    val good = Hazard(id = "ma-bo7052-row-good", type = HazardType.POSSIBLE_RADAR, lat = 34.12, lon = -6.0,
      createdAt = "2026-12-25T00:00:00Z", road = "N8", line = listOf(listOf(34.10, -6.0), listOf(34.12, -6.0), listOf(34.14, -6.0)))
    val store = HazardStore(context)
    try {
      store.applyRegionBundle("Morocco_Test", listOf(raw, camera, good))
      // Stored and found, as a plain point without a line.
      val read = store.activeHazardById(raw.id, "2026-12-25T00:00:00Z")!!
      assertEquals(null, read.line)
      assertEquals(false, WatchedZone.isZone(read))
      assertEquals(setOf(raw.id, camera.id, good.id), store.ids())
    } finally {
      store.close()
    }
    // A drive past it, without and with a route: the camera beside it and the next zone both still warn.
    HazardAlertService.reset()
    HazardAlertService.applyDistanceFactor(1f)
    for (r in listOf<DoubleArray?>(null, DoubleArray(2 * 301) { i -> if (i % 2 == 0) 33.95 + 0.25 * (i / 2) / 300 else -6.0 })) {
      HazardAlertService.reset()
      val warned = ArrayList<String>()
      val own = ArrayList<HazardAlert>()
      var lat = 33.96
      var t = 1_798_200_000_000L
      while (lat <= 34.16) {
        HazardAlertService.nextAlert(context, HazardFix(lat, -6.0, 0.0, 25.0, "N8"), r, t)?.let { warned.add(it.hazard.id); if (it.hazard.id == raw.id) own.add(it) }
        lat += 0.0005
        t += 2_000L
      }
      val label = if (r == null) "no route" else "route"
      assertEquals(label, listOf(camera.id, good.id), warned.filter { it != raw.id })
      // The broken row itself: never as a zone (no length, no line). What is left of it is a plain
      // point at its own position, which warns at most once like any point.
      assertEquals(label, true, own.size <= 1)
      for (a in own) {
        assertEquals(label, null, a.zoneLengthM)
        assertEquals(label, null, a.hazard.line)
      }
      // The good zone beside it does warn as a zone.
      assertEquals(label, 1, warned.count { it == good.id })
    }
  }

  @Test
  fun theEngineSkipsARowItCannotMeasureAndWarnsAboutTheRest() {
    // Straight into the engine, as if a row had got past everything else. Its line passes every
    // check of a zone and then throws as soon as it is measured.
    var thrown = 0
    val trap = object : AbstractList<List<Double>>() {
      private val points = listOf(listOf(34.0, -6.0), listOf(34.02, -6.0), listOf(34.04, -6.0))
      override val size get() = points.size
      override fun get(index: Int): List<Double> {
        // project() and lengthM() walk the line pair by pair; the checks before them use iterators and the ends.
        if (Throwable().stackTrace.any { it.methodName == "lengthM" }) { thrown++; throw IllegalStateException("cannot be measured") }
        return points[index]
      }
    }
    val broken = brokenZone().copy(line = trap)
    assertEquals(true, WatchedZone.isZone(broken))
    val camera = cam("osm-n1", 34.003).copy(lon = -6.0)
    val engine = HazardAlertEngine(HazardAlertThresholds())
    val first = engine.onLocation(HazardFix(34.0, -6.0, 0.0, 14.0), 1_798_200_000_000L, listOf(broken, camera))
    assertEquals("the row did throw", true, thrown > 0)
    assertEquals(camera.id, first?.hazard?.id)
  }
}

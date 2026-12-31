package app.scarpirates.hazards

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A phone that holds one built-in trip pack gets the next one with an app update. Rows that left the
 * pack (a camera now stored under another id, a duplicate dropped, a type corrected) must leave the
 * phone too, or the same camera warns twice. Rows the pack never brought stay.
 *
 * Old pack: the 7,879-row pack of 2026-12-22 (test resource until the next pack ships, then the two
 * are simply two consecutive packs). New pack: the 7,236-row pack of 2026-12-28 the app ships (the ids of 2026-12-25, 36 approximate zones and 3 radars from street photos), with the backend job's lists of the ids that left and changed type.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class TripPackUpgradeTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private lateinit var store: HazardStore

  private fun pack(name: String): List<Hazard> = File(name).inputStream().use { TripPack.read(it) }!!.rows

  private val old by lazy { pack("src/test/resources/trip-es-ma-2026-12-22.hazards") }
  private val new by lazy { pack("src/test/resources/trip-es-ma-2026-12-28-street-photos.hazards") }

  private val lists by lazy {
    com.google.gson.JsonParser.parseString(File("src/test/resources/trip-es-ma-2026-12-25.ids.json").readText()).asJsonObject
  }

  @Before
  fun open() {
    store = HazardStore(context)
  }

  @After
  fun close() {
    store.close()
  }

  private val cameraTypes = setOf(HazardType.FIXED_CAMERA, HazardType.RED_LIGHT_CAMERA)

  /** Pairs of point cameras of one type at most 50 m apart, as "idA|idB". */
  private fun closePairs(rows: Collection<Hazard>): Set<String> {
    val cells = HashMap<Pair<Long, Long>, MutableList<Hazard>>()
    val cams = rows.filter { it.type in cameraTypes && it.line == null }
    for (h in cams) cells.getOrPut(floor(h.lat / 0.001).toLong() to floor(h.lon / 0.001).toLong()) { ArrayList() }.add(h)
    val out = HashSet<String>()
    for (h in cams) {
      val i = floor(h.lat / 0.001).toLong()
      val j = floor(h.lon / 0.001).toLong()
      for (di in -1..1) for (dj in -1..1) for (o in cells[i + di to j + dj].orEmpty()) {
        if (o.id <= h.id || o.type != h.type) continue
        val d = hypot((h.lat - o.lat) * 111_132.0, (h.lon - o.lon) * 111_320.0 * cos(Math.toRadians(h.lat)))
        if (d <= 50.0) out.add("${h.id}|${o.id}")
      }
    }
    return out
  }

  private fun stored(): List<Hazard> = store.ids().map { store.activeHazardById(it, "2026-12-25T00:00:00Z")!! }

  @Test
  fun theNewPackReplacesTheOldOneRowForRow() {
    TripPack.apply(store, old)
    val left = old.map { it.id }.toSet() - new.map { it.id }.toSet()
    assertTrue("the two packs differ: ${left.size} ids left", left.size > 700)
    // The test's copy of the new pack is the one the app ships.
    assertEquals(pack("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards"), new)

    TripPack.apply(store, new)
    val fresh = stored()
    // Exactly what a phone that never had the old pack holds.
    store.close()
    context.deleteDatabase("hazards.db")
    store = HazardStore(context)
    TripPack.apply(store, new)
    assertEquals(store.ids(), fresh.map { it.id }.toSet())
    assertEquals(emptySet<String>(), fresh.map { it.id }.toSet() intersect left)
    val kept = store.ids()
    // No camera twice: every close pair of one type is one the new pack itself ships (two carriageways).
    assertEquals(closePairs(new.filter { it.id in kept }), closePairs(fresh))
    // The device that had two rows (its node and its relation) is there once, under the node's id.
    assertEquals(listOf("osm-n10111273239"), fresh.filter { it.id == "osm-n10111273239" || it.id == "osm-r14708002" }.map { it.id })
    // Every id the backend lists as gone is gone, every one it lists as new is there.
    val ids = fresh.map { it.id }.toSet()
    val gone = lists.getAsJsonArray("left").map { it.asString }
    assertEquals(733, gone.size)
    assertEquals(emptyList<String>(), gone.filter { it in ids })
    assertEquals(emptyList<String>(), lists.getAsJsonArray("new").map { it.asString }.filter { it !in ids })
    // A row whose type was corrected holds the new type (those merged into a Madrid row are gone).
    val byId = fresh.associateBy { it.id }
    val changed = lists.getAsJsonObject("type_changed").entrySet().filter { it.key in ids }
    assertEquals(59, changed.size)
    for ((id, types) in changed) assertEquals(id, types.asJsonArray[1].asString, byId.getValue(id).type.wireName)
    // The one section that became a point is a point on the phone too; the two restored ones have their line.
    assertEquals(listOf("sct-C-58@14.970-13.490"), lists.getAsJsonArray("line_lost").map { it.asString })
    assertEquals(null, byId.getValue("sct-C-58@14.970-13.490").line)
    assertTrue(byId.getValue("sct-AP-7@343.000-325.000").line != null && byId.getValue("sct-C-65@17.220-12.430").line != null)
  }

  @Test
  fun rowsThePackDidNotBringSurviveAndASecondApplyChangesNothing() {
    val report = Hazard(id = "user-1", type = HazardType.POLICE, lat = 40.0, lon = -3.0, createdAt = "2026-12-25T00:00:00Z",
      expiresAt = "2099-01-01T00:00:00Z")
    // A camera of the old pack that the phone also got from a region bundle and from its own OSM fetch.
    val gone = old.first { it.id == "osm-r14708002" }
    val other = old.first { it.id.startsWith("osm-n") && it.type == HazardType.FIXED_CAMERA && new.none { n -> n.id == it.id } &&
      it.id != gone.id }
    store.upsert(listOf(report))
    store.applyRegionBundle("Spain_Catalonia", listOf(gone))
    TripPack.apply(store, old)
    store.applyOpenArea("open:osm:tile-1", listOf(other))

    TripPack.apply(store, new)
    val after = store.ids()
    assertTrue("user report", "user-1" in after)
    assertTrue("region bundle row stays the bundle's", gone.id in after)
    // The own fetch's copy of a camera an official pack row covers is not kept (one camera, one row).
    assertEquals(CameraTwins.coveredOsmIds(new + other).contains(other.id), other.id !in after)
    assertEquals(new.map { it.id }.toSet() + setOf("user-1", gone.id) + (if (other.id in after) setOf(other.id) else emptySet()), after)

    val before = stored().sortedBy { it.id }
    TripPack.apply(store, new)
    assertEquals(before, stored().sortedBy { it.id })
  }
}

package app.scarpirates.hazards

import org.junit.After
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
 * The phone's own OpenStreetMap fetch gives a device the same id and the same type as the backend
 * (hazard-service DATA-SOURCES.md, "One OSM device, one id, one type"), on real elements fetched on
 * 2026-12-25 (src/test/resources/overpass-samples-2026-12-25.json, © OpenStreetMap contributors, ODbL).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class OverpassRuleTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private lateinit var store: HazardStore
  private val now = "2026-12-25T20:00:00Z"
  private val samples = File("src/test/resources/overpass-samples-2026-12-25.json").readText()
  private val points by lazy { OverpassSource.parse(samples, now).associateBy { it.externalId } }

  @Before
  fun open() {
    store = HazardStore(context)
  }

  @After
  fun close() {
    store.close()
  }

  private fun type(id: String) = store.activeHazardById(id, now)?.type

  @Test
  fun oneRowPerDeviceAndNothingElse() {
    assertEquals(
      setOf("node/11010697125", "relation/10551095", "node/10111273239", "node/9476497432", "node/13582715021",
        "node/9476486140", "node/8622866095"),
      points.keys,
    )
  }

  @Test
  fun aSpeedCameraNodeWhoseOnlyRelationIsARedLightOneIsARedLightCamera() {
    // {highway=speed_camera, direction=230}, device of relation 16456939 {enforcement=traffic_signals}.
    val p = points.getValue("node/11010697125")
    assertEquals("osm-n11010697125", p.hazard.id)
    assertEquals("red_light_camera", p.wireType)
    assertEquals(HazardType.RED_LIGHT_CAMERA, p.hazard.type)
    assertEquals(230, p.hazard.heading)
    assertNull(p.maxspeed)
    assertFalse("the relation is no second row", "relation/16456939" in points)
  }

  @Test
  fun aRelationWhoseDeviceIsACrossingKeepsTheRowUnderItsOwnId() {
    // Relation 10551095 {enforcement=traffic_signals}; its device is a pedestrian crossing node.
    val p = points.getValue("relation/10551095")
    assertEquals("osm-r10551095", p.hazard.id)
    assertEquals(HazardType.RED_LIGHT_CAMERA, p.hazard.type)
    assertFalse("node/3015095098" in points)
  }

  @Test
  fun aSurveillanceNodeNamedAsDeviceIsTheRowNotItsRelation() {
    // {man_made=surveillance, surveillance=red_light}, device of relation 14708002: osm-n, not osm-r.
    val p = points.getValue("node/10111273239")
    assertEquals("osm-n10111273239", p.hazard.id)
    assertEquals(HazardType.RED_LIGHT_CAMERA, p.hazard.type)
    assertFalse("relation/14708002" in points)
  }

  @Test
  fun aDeviceOfThreeSectionsIsOneSpeedCameraWithTheLineOfTheLowestRelation() {
    // osm-n9476497432 is a device of the average-speed relations 20241608, 20241617 and 20241618.
    val p = points.getValue("node/9476497432")
    assertEquals(HazardType.FIXED_CAMERA, p.hazard.type)
    assertEquals("60", p.maxspeed)
    // 20241608: from node 2524498593 to node 1116205336.
    assertEquals(listOf(listOf(29.0113787, -13.7333514), listOf(29.0437424, -13.692739)), p.hazard.line)
    // Its neighbour is in 20241541 and 20241608: the line of 20241541.
    assertEquals(points.getValue("node/8622866095").hazard.line, points.getValue("node/13582715021").hazard.line)
    assertEquals(29.0437424, points.getValue("node/13582715021").hazard.line!![1][0], 1e-7)
    assertTrue(points.keys.none { it.startsWith("relation/2024") })
  }

  @Test
  fun aTrafficLightWithAPlainCameraOnItStaysOut() {
    // osm-n11883103411 {highway=traffic_signals, man_made=surveillance, surveillance=outdoor}: no enforcement.
    assertTrue(samples.contains("11883103411"))
    assertFalse("node/11883103411" in points)
  }

  @Test
  fun theTypeRule() {
    assertEquals("fixed_camera", OverpassSource.classify(mapOf("highway" to "speed_camera")))
    assertEquals("fixed_camera", OverpassSource.classify(mapOf("highway" to "speed_camera", "maxspeed" to "50")))
    assertEquals("red_light_camera", OverpassSource.classify(mapOf("highway" to "speed_camera", "enforcement" to "traffic_signals")))
    // A red-light camera that also measures speed keeps its speed warning.
    assertEquals("fixed_camera",
      OverpassSource.classify(mapOf("highway" to "speed_camera", "enforcement" to "traffic_signals", "maxspeed" to "50")))
    assertEquals("fixed_camera", OverpassSource.cameraKind(setOf("traffic_signals", "maxspeed"), null))
    assertEquals("fixed_camera", OverpassSource.cameraKind(emptySet(), null))
    assertEquals("red_light_camera", OverpassSource.cameraKind(setOf("traffic_signals", "red_light_camera"), " "))
    assertTrue(OverpassSource.isCameraDevice(emptyMap()))
    assertTrue(OverpassSource.isCameraDevice(mapOf("man_made" to "surveillance", "highway" to "traffic_signals")))
    assertFalse(OverpassSource.isCameraDevice(mapOf("highway" to "traffic_signals")))
    assertFalse(OverpassSource.isCameraDevice(mapOf("highway" to "crossing", "crossing" to "traffic_signals")))
    assertFalse(OverpassSource.isCameraDevice(mapOf("man_made" to "mast")))
  }

  @Test
  fun aRelationThatAlsoEnforcesSpeedMakesItsRedLightDeviceASpeedCamera() {
    val json = """{"elements": [
      {"type": "node", "id": 1, "lat": 40.0, "lon": -3.0, "tags": {"highway": "speed_camera", "enforcement": "traffic_signals"}},
      {"type": "node", "id": 2, "lat": 40.001, "lon": -3.0},
      {"type": "relation", "id": 9, "tags": {"type": "enforcement", "enforcement": "maxspeed", "maxspeed": "50"},
       "members": [{"type": "node", "ref": 1, "role": "device"}, {"type": "node", "ref": 2, "role": "from"}]},
      {"type": "relation", "id": 8, "tags": {"type": "enforcement", "enforcement": "traffic_signals"},
       "members": [{"type": "node", "ref": 1, "role": "device"}, {"type": "node", "ref": 2, "role": "from"}]},
      {"type": "node", "id": 3, "lat": 41.0, "lon": -3.0, "tags": {"highway": "traffic_signals"}},
      {"type": "relation", "id": 21, "tags": {"type": "enforcement", "enforcement": "traffic_signals"},
       "members": [{"type": "node", "ref": 3, "role": "device"}]},
      {"type": "relation", "id": 20, "tags": {"type": "enforcement", "enforcement": "traffic_signals", "direction": "90"},
       "members": [{"type": "node", "ref": 3, "role": "device"}]}
    ]}"""
    val pts = OverpassSource.parse(json, now).associateBy { it.externalId }
    assertEquals(setOf("node/1", "relation/20"), pts.keys) // two relations on one traffic light: the lowest id
    assertEquals(HazardType.FIXED_CAMERA, pts.getValue("node/1").hazard.type)
    assertEquals("50", pts.getValue("node/1").maxspeed)
    assertEquals(HazardType.RED_LIGHT_CAMERA, pts.getValue("relation/20").hazard.type)
    assertEquals(90, pts.getValue("relation/20").hazard.heading)
  }

  // --- what this changes on the phone ---------------------------------------------------------

  @Test
  fun aFetchNeverTurnsAPackRedLightCameraIntoASpeedCamera() {
    val cam = points.getValue("node/11010697125").hazard
    TripPack.apply(store, listOf(cam.copy(createdAt = "2026-12-25T00:00:00Z")))
    assertEquals(HazardType.RED_LIGHT_CAMERA, type(cam.id))
    store.applyOpenArea("open:osm:tile-1", points.values.map { it.hazard })
    assertEquals(HazardType.RED_LIGHT_CAMERA, type(cam.id))
    // And it is not spoken or asked about as a speed camera: its type decides both.
    assertEquals(HazardType.RED_LIGHT_CAMERA, type("osm-r10551095"))
    assertEquals(HazardType.RED_LIGHT_CAMERA, type("osm-n10111273239"))
  }

  @Test
  fun theSameDeviceUnderItsOldRelationIdAndItsNodeIdEndsAsOneRow() {
    val node = points.getValue("node/10111273239").hazard
    // What an older version of the fetch stored for this tile: the relation's row, typed as a speed camera.
    val stale = node.copy(id = "osm-r14708002", osmId = "relation/14708002", type = HazardType.FIXED_CAMERA)
    store.applyOpenArea("open:osm:tile-1", listOf(stale))
    TripPack.apply(store, listOf(node)) // the new pack brings the device under its node id
    assertEquals(setOf("osm-r14708002", "osm-n10111273239"), store.ids()) // until the tile is fetched again
    store.applyOpenArea("open:osm:tile-1", points.values.map { it.hazard })
    assertNull(type("osm-r14708002"))
    assertEquals(HazardType.RED_LIGHT_CAMERA, type("osm-n10111273239"))
  }

  @Test
  fun aRowTheFetchBroughtFirstLeavesWhenBothThePackAndTheTileDropIt() {
    val node = points.getValue("node/10111273239").hazard
    val stale = node.copy(id = "osm-r14708002", osmId = "relation/14708002", type = HazardType.FIXED_CAMERA)
    store.applyOpenArea("open:osm:tile-1", listOf(stale)) // the tile owns it
    TripPack.apply(store, listOf(stale))                   // the old pack only links it
    TripPack.apply(store, listOf(node))                    // the new pack has the node instead
    assertTrue("still the tile's row", "osm-r14708002" in store.ids())
    store.applyOpenArea("open:osm:tile-1", listOf(node))
    assertEquals(setOf("osm-n10111273239"), store.ids())
  }

  // ---- A red-light junction mapped twice; a limit that sits on the relation ----

  private val malaga by lazy {
    OverpassSource.parse(File("src/test/resources/overpass-samples-malaga-2026-12-25.json").readText(), now).associateBy { it.externalId }
  }

  @Test
  fun aRedLightRelationBesideItsCameraNodeIsDropped() {
    // Camera nodes 14130760510 (direction 70) and 14130760508 (direction 40), each the device of a
    // newer red-light relation; 30 to 47 m away the older relations 19670352, 19670347 and 19670361
    // hang on the traffic lights and crossings and give no direction. One junction, one row.
    for ((id, heading) in listOf("node/14130760510" to 70, "node/14130760508" to 40)) {
      val p = malaga.getValue(id)
      assertEquals(id, HazardType.RED_LIGHT_CAMERA, p.hazard.type)
      assertEquals(id, heading, p.hazard.heading)
      assertNull(id, p.maxspeed)
    }
    assertEquals(emptyList<String>(), malaga.keys.filter { it.startsWith("relation/") })
    assertEquals(setOf("node/14130760510", "node/14130760508"), malaga.keys.filter { malaga.getValue(it).wireType == "red_light_camera" }.toSet())
  }

  @Test
  fun aRedLightRelationThatGivesAnotherDirectionOrStandsFartherStays() {
    fun relation(id: Long, node: Long, direction: String?) =
      """{"type":"relation","id":$id,"tags":{"type":"enforcement","enforcement":"traffic_signals"${direction?.let { ""","direction":"$it"""" } ?: ""}},
        |"members":[{"type":"node","ref":$node,"role":"device"}]}""".trimMargin()
    fun parse(vararg extra: String) = OverpassSource.parse(
      """{"elements":[
        |{"type":"node","id":1,"lat":40.0,"lon":-3.0,"tags":{"highway":"speed_camera","direction":"70"}},
        |{"type":"relation","id":10,"tags":{"type":"enforcement","enforcement":"traffic_signals"},"members":[{"type":"node","ref":1,"role":"device"}]},
        |{"type":"node","id":2,"lat":40.0003,"lon":-3.0,"tags":{"highway":"traffic_signals"}},
        |{"type":"node","id":3,"lat":40.0006,"lon":-3.0,"tags":{"highway":"traffic_signals"}},
        |${extra.joinToString(",")}]}""".trimMargin(), now,
    ).map { it.externalId }.toSet()
    // 33 m away, no direction: the same junction.
    assertEquals(setOf("node/1"), parse(relation(11, 2, null)))
    // 33 m away, a direction within 30 degrees: the same.
    assertEquals(setOf("node/1"), parse(relation(11, 2, "85")))
    // 33 m away, the opposite approach: another camera.
    assertEquals(setOf("node/1", "relation/11"), parse(relation(11, 2, "250")))
    // 67 m away: another camera.
    assertEquals(setOf("node/1", "relation/12"), parse(relation(12, 3, null)))
  }

  @Test
  fun aSpeedCameraRelationBesideASpeedCameraNodeIsNeverDropped() {
    val rows = OverpassSource.parse(
      """{"elements":[
        |{"type":"node","id":1,"lat":40.0,"lon":-3.0,"tags":{"highway":"speed_camera","maxspeed":"50"}},
        |{"type":"node","id":2,"lat":40.0003,"lon":-3.0,"tags":{"highway":"crossing"}},
        |{"type":"relation","id":11,"tags":{"type":"enforcement","enforcement":"maxspeed","maxspeed":"50"},
        |"members":[{"type":"node","ref":2,"role":"device"}]}]}""".trimMargin(), now,
    )
    assertEquals(setOf("node/1", "relation/11"), rows.map { it.externalId }.toSet())
    assertTrue(rows.all { it.hazard.type == HazardType.FIXED_CAMERA })
  }

  @Test
  fun aRelationOfKindRedLightCameraIsNotReadLikeTheBackend() {
    // Nodes 14028418366 and 14028418368 {highway=speed_camera, direction}; their relations 21121607
    // and 21121608 are {enforcement=red_light_camera, maxspeed=50}. That kind is not one of the four
    // the backend reads from relations (maxspeed, average_speed, traffic_signals, section_control),
    // so neither side takes the relation's 50 or its kind: a speed camera with no limit. The phone
    // follows the backend here on purpose: a different answer would flip the row's type between the
    // pack and the phone's own fetch. If the backend starts reading this kind, change both.
    for ((id, heading) in listOf("node/14028418366" to 210, "node/14028418368" to 70)) {
      val p = malaga.getValue(id)
      assertEquals(id, HazardType.FIXED_CAMERA, p.hazard.type)
      assertNull(id, p.maxspeed)
      assertEquals(id, heading, p.hazard.heading)
    }
    assertFalse("relation/21121607" in malaga || "relation/21121608" in malaga)
  }
}

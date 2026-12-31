package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The trip pack shipped in the APK, read with no network and no backend: it must hold what the
 * Barcelona -> Rabat route report found (DGT and Catalan radars and sections, INVIVE zones,
 * OpenStreetMap cameras) plus the Morocco data, in the shape the map and the alerts use.
 */
class TripPackTest {
  private val asset = File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards")

  private fun rows(): List<Hazard> {
    assertTrue("pack asset missing: ${asset.absolutePath}", asset.isFile)
    val parsed = asset.inputStream().use { TripPack.read(it) }
    assertNotNull(parsed)
    return parsed!!.rows
  }

  private fun inBox(h: Hazard, minLat: Double, minLon: Double, maxLat: Double, maxLon: Double) =
    h.lat in minLat..maxLat && h.lon in minLon..maxLon

  @Test
  fun holdsSpainSectionsZonesAndRadars() {
    val all = rows()
    val byId = all.associateBy { it.id }
    // The two average-speed sections on the route: A-7 Lorca (DGT) and A-7 San Roque (OSM).
    assertNotNull(byId["dgt-guid_cvm_163340-mid"]?.line)
    assertNotNull(byId["osm-n992007183"]?.line)
    // Catalonia: every SCT average-speed section whose exit is known has its entry->exit line.
    val sct = all.filter { it.id.startsWith("sct-") }
    assertTrue(sct.size >= 220)
    assertEquals(26, sct.count { it.line != null })
    // C-58 km 14.97-13.49 stays a point: the end it had was a point radar's approach in OpenStreetMap
    // (node 7931107123 of relation 11655733), not a section exit, and no exit is known.
    assertEquals(null, byId.getValue("sct-C-58@14.970-13.490").line)
    assertNotNull(byId["sct-AP-7@343.000-325.000"]?.line)
    assertNotNull(byId["sct-C-65@17.220-12.430"]?.line)
    // DGT: tramo sections with a line, and INVIVE watched sections (shown as mobile-control zones).
    assertTrue(all.count { it.id.startsWith("dgt-") && it.type == HazardType.FIXED_CAMERA && it.line != null } >= 45)
    assertTrue(all.count { it.type == HazardType.MOBILE_CAMERA && it.line != null } >= 1200)
    // Only sections carry a line: DGT tramos, Catalan trams, OSM average-speed relations with one
    // entry and one exit (a camera network such as Barcelona's relation 18345478 gets none).
    assertEquals(null, byId["osm-n992001566"]?.line)
    for (h in all.filter { it.type == HazardType.FIXED_CAMERA && it.line != null }) {
      assertTrue(h.id, h.id.endsWith("-mid") || h.id.startsWith("sct-") || h.id.startsWith("osm-") || h.id.startsWith("madrid-tramo-"))
    }
    // Every section line is a usable [[lat, lon], [lat, lon]] chord.
    for (h in all) h.line?.let { l -> assertTrue(h.id, l.size >= 2 && l.all { it.size == 2 }) }
  }

  @Test
  fun holdsAllOfSpainOnly() {
    val all = rows()
    assertTrue(all.count { it.lat < 29.6 && it.lon < -13.3 } >= 50) // Canary Islands
    assertTrue(all.count { it.lat in 38.6..40.2 && it.lon > 1.1 } >= 50) // Balearic Islands
    // Red-light-only cameras are their own type, not speed cameras.
    assertTrue(all.count { it.type == HazardType.RED_LIGHT_CAMERA } >= 100)
    // Nothing from neighbours: Portugal (Lisbon, Porto), Andorra, France, Algeria.
    assertTrue(all.none { inBox(it, 38.6, -9.3, 38.9, -9.0) || inBox(it, 41.0, -8.75, 41.3, -8.5) })
    assertTrue(all.none { inBox(it, 42.47, 1.45, 42.65, 1.75) }) // Andorra
    assertTrue(all.none { inBox(it, 43.0, -1.0, 44.0, 3.5) && it.lat > 43.4 }) // south-west France
    assertTrue(all.none { inBox(it, 34.0, -1.6, 36.0, 3.0) && it.lon > -1.5 }) // Algeria (Oran)
  }

  @Test
  fun holdsAllOfMorocco() {
    // Whole of Morocco incl. Western Sahara (south to 20.7 N).
    val ma = rows().filter { inBox(it, 20.7, -17.2, 35.95, -1.0) && !inBox(it, 35.85, -5.4, 35.92, -5.27) &&
      !inBox(it, 35.26, -2.98, 35.32, -2.92) }
    assertTrue(ma.count { it.id.startsWith("osm-") && it.type == HazardType.FIXED_CAMERA } >= 180)
    assertTrue(ma.any { it.lat < 33.0 }) // Marrakech, Agadir: not only the north any more
    // Lufop's Morocco fixed cameras (ODbL): 37 kept of 100, the rest are OSM cameras already here.
    val lufop = rows().filter { it.id.startsWith("lufop-") }
    assertEquals(37, lufop.size)
    assertTrue(lufop.all { it.type == HazardType.FIXED_CAMERA && it.line == null && it.heading == null && it.road != null })
    assertTrue(lufop.all { it.lat in 27.0..36.0 && it.lon in -13.5..-1.0 })
    // On the Tanger Med -> Rabat motorway (A5 near Asilah, A5 at Khennache Al Bahria).
    assertNotNull(lufop.singleOrNull { it.id == "lufop-232081" })
    assertNotNull(lufop.singleOrNull { it.id == "lufop-232074" })
    assertTrue(rows().none { it.id.startsWith("lufop-") && it.line != null })
    // One device, one row: no Lufop point within 60 m of another camera in the pack.
    val cams = rows().filter { it.type == HazardType.FIXED_CAMERA && it.line == null && !it.id.startsWith("lufop-") }
    for (l in lufop) assertTrue(l.id, cams.none { metres(it.lat, it.lon, l.lat, l.lon) < 60.0 })
    // Three radar boxes in Rabat known from street photos only: no heading, so they warn both ways.
    val photos = rows().filter { it.id.startsWith("mapillary-") }
    val photoIds = setOf("mapillary-766571140724433", "mapillary-205869464514781", "mapillary-327540022137965")
    assertEquals(photoIds, photos.map { it.id }.toSet())
    assertTrue(photos.all { it.type == HazardType.FIXED_CAMERA && it.heading == null && it.line == null })
    assertTrue(photos.all { it.road != null })
    assertTrue(photos.all { inBox(it, 33.95, -6.89, 34.02, -6.82) && HazardAlertEngine.isPublishedRow(it) })
    val others = rows().filter { it.type == HazardType.FIXED_CAMERA && it.line == null && it.id !in photoIds }
    for (p in photos) assertTrue(p.id, others.none { metres(it.lat, it.lon, p.lat, p.lon) < 60.0 })
    // The decree's 16 motorway stretches, and the 41 stretches on numbered roads: 5 placed, 36 approximately.
    val decree = ma.filter { it.id.startsWith("ma-bo7052-") }
    assertEquals(57, decree.size)
    assertTrue(decree.all { it.line != null && it.road != null })
    val motorways = decree.filter { it.type == HazardType.DANGER_ZONE }
    assertEquals(16, motorways.size)
    // Each along its own carriageway, from where it starts.
    assertTrue(motorways.all { it.line!!.size > 20 })
    for (m in motorways) assertEquals(m.id, listOf(m.lat, m.lon), m.line!![0])
    assertEquals(41, decree.count { it.type == HazardType.POSSIBLE_RADAR && it.id.startsWith("ma-bo7052-row-") })
  }

  @Test
  fun appliesAsOneRegionBundle() {
    val store = object : RegionBundleStore {
      val applied = HashMap<String, List<Hazard>>()

      override fun applyRegionBundle(regionId: String, hazards: List<Hazard>) {
        applied[regionId] = hazards
      }

      override fun removeRegionBundle(regionId: String) {}

      override fun hasRegionBundle(regionId: String) = applied.containsKey(regionId)
    }
    val all = rows()
    TripPack.apply(store, all)
    assertEquals(all.size, store.applied[TripPack.REGION_ID]?.size)
  }

  private fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val dy = (aLat - bLat) * 111_132.0
    val dx = (aLon - bLon) * 111_320.0 * Math.cos(Math.toRadians((aLat + bLat) / 2))
    return Math.hypot(dx, dy)
  }

  /** The five zones as the pack of 2026-12-25 carries them (hazard-service packs/), kept as test data. */
  private fun zoneData(): List<Hazard> =
    File("src/test/resources/possible-radar-zones.hazards").inputStream().use { TripPack.read(it) }!!.rows

  @Test
  fun theFiveProvenPossibleRadarZonesLoad() {
    val zones = zoneData().filter { it.type == HazardType.POSSIBLE_RADAR }
    assertEquals(listOf(243, 282, 297, 319, 404).map { "ma-bo7052-row-$it" }, zones.map { it.id }.sorted())
    for (z in zones) {
      assertTrue(z.id, WatchedZone.isZone(z))
      assertEquals(z.id, 5_000.0, WatchedZone.lengthM(z), 60.0)
      assertTrue(z.id, z.line!!.size >= 5 && z.lat in 33.0..35.5 && z.lon in -6.0..-2.7)
      // Its road, as the routing names it in either spelling, is not "another road".
      val ref = z.road!!.substringBefore(' ')
      assertTrue(z.id, ref in WatchedZone.moroccanRefsIn(z.road))
    }
    // Row 470 (N9, Ouarzazate) is not proven and must not ship.
    assertTrue(zoneData().none { it.id.endsWith("row-470") } && rows().none { it.id.endsWith("row-470") })
  }

  @Test
  fun theShippedPackHoldsTheZones() {
    val zones = rows().filter { it.type == HazardType.POSSIBLE_RADAR }
    assertEquals(41, zones.size)
    val placed = zoneData().filter { it.type == HazardType.POSSIBLE_RADAR }.sortedBy { it.id }
    val ids = placed.map { it.id }.toSet()
    assertEquals(placed, zones.filter { it.id in ids }.sortedBy { it.id }.map { it.copy(approxM = null) })
    // Three of them, and every one of the others, say that they are approximate.
    assertEquals(setOf(243, 319).map { "ma-bo7052-row-$it" }.toSet(), zones.filter { !it.isApproximate }.map { it.id }.toSet())
    assertTrue(zones.filter { it.isApproximate }.all { it.approxM!! in 60..14_000 })
    assertTrue(rows().none { it.isApproximate && it.type != HazardType.POSSIBLE_RADAR })
  }

  @Test
  fun redLightCamerasAreNotFewerThanBefore() {
    val red = rows().filter { it.type == HazardType.RED_LIGHT_CAMERA }
    // 37 official Madrid ones; with the OpenStreetMap ones never fewer than the 130 of the pack before.
    assertEquals(37, red.count { it.id.startsWith("madrid-redlight-") })
    assertTrue("${red.size}", red.size >= 130)
    // No pair the phone would merge is left in the pack: what ships is what is stored.
    assertEquals(emptySet<String>(), CameraTwins.coveredOsmIds(rows()))
    // The A-42 pair on opposite carriageways ships as two cameras.
    assertTrue(rows().any { it.id == "osm-n992003876" } && rows().any { it.id == "dgt-guid_cabinacinemometro_120661" })
  }
}

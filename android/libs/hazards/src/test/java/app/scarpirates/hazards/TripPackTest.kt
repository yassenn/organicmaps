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
  private val asset = File("../../app/src/main/assets/hazards/trip-es-ma.hazards")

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
    // Catalonia: every SCT average-speed section has its entry->exit line.
    val sct = all.filter { it.id.startsWith("sct-") }
    assertTrue(sct.size >= 220)
    assertEquals(27, sct.count { it.line != null })
    // DGT: tramo sections with a line, and INVIVE watched sections (shown as mobile-control zones).
    assertTrue(all.count { it.id.startsWith("dgt-") && it.type == HazardType.FIXED_CAMERA && it.line != null } >= 45)
    assertTrue(all.count { it.type == HazardType.MOBILE_CAMERA && it.line != null } >= 1200)
    // Only sections carry a line: DGT tramos, Catalan trams, OSM average-speed relations with one
    // entry and one exit (a camera network such as Barcelona's relation 18345478 gets none).
    assertEquals(null, byId["osm-n992001566"]?.line)
    for (h in all.filter { it.type == HazardType.FIXED_CAMERA && it.line != null }) {
      assertTrue(h.id, h.id.endsWith("-mid") || h.id.startsWith("sct-") || h.id.startsWith("osm-"))
    }
    // Every section line is a usable [[lat, lon], [lat, lon]] chord.
    for (h in all) h.line?.let { l -> assertTrue(h.id, l.size >= 2 && l.all { it.size == 2 }) }
  }

  @Test
  fun holdsNorthernMorocco() {
    val ma = rows().filter { inBox(it, 33.5, -7.5, 35.9, -5.0) }
    assertTrue(ma.count { it.id.startsWith("osm-") } >= 75)
    // Lufop's Morocco fixed cameras (ODbL): 60 kept of 100 after dedupe, all points, no line.
    val lufop = rows().filter { it.id.startsWith("lufop-") }
    assertEquals(60, lufop.size)
    assertTrue(lufop.all { it.type == HazardType.FIXED_CAMERA && it.line == null && it.heading == null && it.road != null })
    assertTrue(lufop.all { it.lat in 27.0..36.0 && it.lon in -13.5..-1.0 })
    // On the Tanger Med -> Rabat motorway (A5 near Asilah, A5 at Khennache Al Bahria).
    assertNotNull(lufop.singleOrNull { it.id == "lufop-232081" })
    assertNotNull(lufop.singleOrNull { it.id == "lufop-232074" })
    // No fixed camera anywhere carries a line unless it is a known section kind.
    assertTrue(rows().none { it.id.startsWith("lufop-") && it.line != null })
    val decree = ma.filter { it.id.startsWith("ma-bo7052-") }
    assertEquals(16, decree.size)
    assertTrue(decree.all { it.type == HazardType.DANGER_ZONE && it.line != null && it.road != null })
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
}

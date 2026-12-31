package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stale OSM section line found on the phone (osm-n992001566, Barcelona, 2026-12-22). */
class StaleLinesTest {
  private val gson = HazardGson.create()
  private val stale = Hazard(
    id = "osm-n992001566", type = HazardType.FIXED_CAMERA, lat = 41.3654869, lon = 2.1352176,
    createdAt = "2026-12-21T03:40:23Z", osmId = "node/992001566",
    line = listOf(listOf(41.365594, 2.1351254), listOf(41.3891146, 2.1277738)),
  )

  @Test
  fun migrationDropsTheLineAndKeepsTheRow() {
    val fixed = StaleLines.withoutLine(gson.toJson(stale))!!
    val row = gson.fromJson(fixed, Hazard::class.java)
    assertNull(row.line)
    assertEquals(stale.copy(line = null), row)
  }

  @Test
  fun migrationLeavesRowsWithoutLineAlone() {
    assertNull(StaleLines.withoutLine(gson.toJson(stale.copy(line = null))))
    assertNull(StaleLines.withoutLine("not json"))
  }

  @Test
  fun anOverwriteTakesTheIncomingRowsLine() {
    // The store's upsert replaces the whole payload: a row arriving without a line clears the old one.
    assertTrue(SQL_UPSERT.contains("payload = excluded.payload"))
    // ... and the trip pack now sends this row without one.
    val pack = java.io.File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!
    val incoming = pack.rows.single { it.id == stale.id }
    assertNull(incoming.line)
  }

  @Test
  fun sanRoqueSectionKeepsItsLineAfterMigrationAndPack() {
    val pack = java.io.File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!
    val packRow = pack.rows.single { it.id == "osm-n992007183" } // A-7 San Roque average-speed section
    assertTrue(packRow.line != null)
    // Phone state after migration v3: every OSM line dropped.
    val stored = HashMap<String, Hazard>()
    val migrated = gson.fromJson(StaleLines.withoutLine(gson.toJson(packRow))!!, Hazard::class.java)
    stored[migrated.id] = migrated
    assertNull(stored.getValue(packRow.id).line)
    // The new pack build is applied next (upsert replaces the row by id): the section line is back.
    val store = object : RegionBundleStore {
      override fun applyRegionBundle(regionId: String, hazards: List<Hazard>) {
        hazards.forEach { stored[it.id] = it }
      }

      override fun removeRegionBundle(regionId: String) {}

      override fun hasRegionBundle(regionId: String) = false
    }
    TripPack.apply(store, pack.rows)
    assertEquals(packRow.line, stored.getValue(packRow.id).line)
    assertNull(stored.getValue(stale.id).line)
  }
}

package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Upgrades of the on-device database, run by the real SQLite engine. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class HazardStoreMigrationTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun row(id: String, type: HazardType, lat: Double, heading: Int? = null, line: List<List<Double>>? = null) =
    Hazard(id = id, type = type, lat = lat, lon = -3.0, heading = heading, createdAt = "2026-12-22T00:00:00Z", line = line)

  @Test
  fun version3DropsOnlyTheCoveredOsmTwinsAndKeepsReports() {
    val zoneLine = listOf(listOf(40.0, -3.0), listOf(40.1, -3.0))
    val kept = listOf(
      row("dgt-1", HazardType.FIXED_CAMERA, 40.0, 0),
      row("sct-1", HazardType.RED_LIGHT_CAMERA, 41.0),
      row("osm-alone", HazardType.FIXED_CAMERA, 42.0),
      row("osm-opposite", HazardType.FIXED_CAMERA, 40.0001, 180),
      row("local-abc", HazardType.POLICE, 40.0),
      row("r-7", HazardType.HAZARD, 40.0),
      row("dgt-invive-1-mid", HazardType.MOBILE_CAMERA, 40.05, line = zoneLine),
    )
    val twins = listOf(
      row("osm-twin-1", HazardType.FIXED_CAMERA, 40.0003, 10),
      row("osm-twin-2", HazardType.RED_LIGHT_CAMERA, 41.0002, 90),
    )
    val reports = listOf("abc", "def").map { QueuedReport(it, HazardType.POLICE, 40.0, -3.0, null, "2026-12-22T00:00:00Z") }
    OldDatabase.create(context, 3, kept + twins, reports)

    val store = HazardStore(context)
    try {
      assertEquals(kept.map { it.id }.toSet(), store.ids())
      assertEquals(reports, store.pendingReports())
      for (h in kept) assertEquals(h, store.activeHazardById(h.id, "2026-12-25T00:00:00Z"))
    } finally {
      store.close()
    }
    // A second start does not run the upgrade again and loses nothing.
    val again = HazardStore(context)
    try {
      assertEquals(kept.map { it.id }.toSet(), again.ids())
      assertEquals(reports, again.pendingReports())
    } finally {
      again.close()
    }
  }

  @Test
  fun version4KeepsEverythingAndFindsZonesFromTheirEnds() {
    val zone = row("dgt-invive-1-mid", HazardType.MOBILE_CAMERA, 40.09, line = listOf(listOf(40.0, -3.0), listOf(40.18, -3.0)))
    val rows = listOf(zone, row("dgt-1", HazardType.FIXED_CAMERA, 40.0, 0), row("local-abc", HazardType.POLICE, 40.001))
    val reports = listOf(QueuedReport("abc", HazardType.POLICE, 40.0, -3.0, null, "2026-12-22T00:00:00Z"))
    OldDatabase.create(context, 4, rows, reports)
    val store = HazardStore(context)
    try {
      for (h in rows) assertEquals(h, store.activeHazardById(h.id, NOW))
      assertEquals(rows.size, store.ids().size)
      assertEquals(reports, store.pendingReports())
      for (lat in listOf(39.99, 40.09, 40.19)) {
        val found = store.activeHazardsInBox(NOW, lat - 0.02, -3.02, lat + 0.02, -2.98).map { it.id }
        assertEquals("from $lat", true, zone.id in found)
      }
      assertEquals(emptyList<Hazard>(), store.activeHazardsInBox(NOW, 40.05, -2.95, 40.1, -2.9))
      // A row whose line goes away loses its box too.
      store.upsert(listOf(zone.copy(line = null)))
      assertEquals(setOf("dgt-1", "local-abc"), store.activeHazardsInBox(NOW, 39.98, -3.02, 40.02, -2.98).map { it.id }.toSet())
    } finally {
      store.close()
    }
  }

  private companion object {
    const val NOW = "2026-12-25T00:00:00Z"
  }
}

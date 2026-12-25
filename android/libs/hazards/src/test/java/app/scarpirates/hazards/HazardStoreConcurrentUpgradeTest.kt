package app.scarpirates.hazards

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Every [HazardStore] has its own open helper, and the app opens several at start (alerts, the map
 * layer, the trip pack, sync). Android reads the database version before it takes the write lock, so
 * two of them can both see the old version and both run the upgrade. The upgrade must survive that:
 * nothing thrown, nothing lost, the new columns filled, version 5 at the end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class HazardStoreConcurrentUpgradeTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun row(id: String, type: HazardType, lat: Double, heading: Int? = null, line: List<List<Double>>? = null) =
    Hazard(id = id, type = type, lat = lat, lon = -3.0, heading = heading, createdAt = "2026-12-22T00:00:00Z", line = line)

  /** What a phone that ran the previous app version holds: cameras, zones with a line, a report, region rows. */
  private val rows: List<Hazard> = buildList {
    for (i in 0 until 60) {
      val lat = 36.0 + i * 0.05
      add(row("dgt-invive-$i-mid", HazardType.MOBILE_CAMERA, lat + 0.01, line = listOf(listOf(lat, -3.0), listOf(lat + 0.02, -3.0))))
      add(row("dgt-$i", HazardType.FIXED_CAMERA, lat, 0))
      add(row("osm-n$i", HazardType.RED_LIGHT_CAMERA, lat + 0.03))
    }
    add(row("local-abc", HazardType.POLICE, 40.001))
  }
  private val lined get() = rows.filter { it.line != null }
  private val reports = listOf("abc", "def").map { QueuedReport(it, HazardType.POLICE, 40.0, -3.0, null, "2026-12-22T00:00:00Z") }

  private fun oldPhone(version: Int) {
    context.deleteDatabase("hazards.db")
    OldDatabase.create(context, version, rows, reports)
    raw { db ->
      for (h in rows.take(30)) db.execSQL("INSERT INTO region_rows VALUES ('trip-es-ma', ?, 1)", arrayOf(h.id))
      db.execSQL("INSERT INTO region_bundles VALUES ('Spain_Madrid')")
    }
  }

  private fun <T> raw(block: (SQLiteDatabase) -> T): T {
    val db = SQLiteDatabase.openDatabase(context.getDatabasePath("hazards.db").path, null, SQLiteDatabase.OPEN_READWRITE)
    try {
      return block(db)
    } finally {
      db.close()
    }
  }

  private fun count(db: SQLiteDatabase, sql: String): Int = db.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

  /** Everything the old phone held is there, the upgrade is complete and it ran to the end. */
  private fun assertUpgradedAndComplete(label: String) {
    raw { db ->
      assertEquals("$label: version", 5, db.version)
      assertEquals("$label: rows", rows.size, count(db, "SELECT COUNT(*) FROM hazards"))
      assertEquals("$label: reports", reports.size, count(db, "SELECT COUNT(*) FROM reports"))
      assertEquals("$label: region rows", 30, count(db, "SELECT COUNT(*) FROM region_rows WHERE region_id = 'trip-es-ma' AND owned = 1"))
      assertEquals("$label: region bundles", 1, count(db, "SELECT COUNT(*) FROM region_bundles"))
      assertEquals("$label: every row with a line has its box", lined.size,
        count(db, "SELECT COUNT(*) FROM hazards WHERE min_lat IS NOT NULL AND max_lat IS NOT NULL AND min_lon IS NOT NULL AND max_lon IS NOT NULL"))
      assertEquals("$label: only they have one", lined.size, count(db, "SELECT COUNT(*) FROM hazards WHERE payload LIKE '%\"line\"%'"))
      assertEquals("$label: the line index", 1, count(db, "SELECT COUNT(*) FROM sqlite_master WHERE name = 'idx_hazards_line'"))
    }
    val store = HazardStore(context)
    try {
      assertEquals(label, rows.map { it.id }.toSet(), store.ids())
      for (h in rows) assertEquals(label, h, store.activeHazardById(h.id, NOW))
      assertEquals(label, reports, store.pendingReports())
      // A zone is found from its far end, which only the new columns allow.
      val zone = lined.first()
      val end = zone.line!!.last()
      assertTrue(label, store.activeHazardsInBox(NOW, end[0] - 0.001, -3.001, end[0] + 0.001, -2.999).any { it.id == zone.id })
    } finally {
      store.close()
    }
  }

  @Test
  fun twoStoresOpeningAnOldDatabaseAtOnceBothWorkAndLoseNothing() {
    val pool = Executors.newFixedThreadPool(2)
    try {
      repeat(40) { round ->
        oldPhone(4)
        val barrier = CyclicBarrier(2)
        val tasks = (0..1).map {
          pool.submit<Throwable?> {
            val store = HazardStore(context)
            try {
              barrier.await(10, TimeUnit.SECONDS)
              // The first use opens the database, and with it runs the upgrade.
              if (it == 0) store.ids() else store.upsert(listOf(rows.last()))
              null
            } catch (t: Throwable) {
              t
            } finally {
              store.close()
            }
          }
        }
        val failures = tasks.mapNotNull { it.get(60, TimeUnit.SECONDS) }
        assertEquals("round $round", emptyList<String>(), failures.map { it.toString() })
        assertUpgradedAndComplete("round $round")
      }
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun theUpgradeToVersion5CanRunTwice() {
    // What the second of two openers does: it read version 4 before the first one finished, so it
    // upgrades a database that already has the new columns. Made to happen here by putting the
    // version back.
    oldPhone(4)
    HazardStore(context).run { ids(); close() }
    raw { it.version = 4 }
    HazardStore(context).run { ids(); close() }
    assertUpgradedAndComplete("second run")
  }

  @Test
  fun everyOlderVersionCanBeUpgradedTwice() {
    // An official camera and its OpenStreetMap twin 11 m away: versions before 4 kept both.
    val twins = listOf(row("dgt-twin", HazardType.FIXED_CAMERA, 50.0), row("osm-n999", HazardType.FIXED_CAMERA, 50.0001))
    fun snapshot(): List<String> = raw { db ->
      val out = ArrayList<String>()
      db.rawQuery("SELECT id, payload, min_lat, max_lat FROM hazards ORDER BY id", null).use { c ->
        while (c.moveToNext()) out.add(c.getString(0) + "|" + c.getString(1) + "|" + c.getString(2) + "|" + c.getString(3))
      }
      out.add("reports=" + count(db, "SELECT COUNT(*) FROM reports") + " regionRows=" + count(db, "SELECT COUNT(*) FROM region_rows"))
      out
    }
    for (version in 2..4) {
      context.deleteDatabase("hazards.db")
      OldDatabase.create(context, version, rows + twins, reports)
      raw { db -> for (h in rows.take(30)) db.execSQL("INSERT INTO region_rows VALUES ('trip-es-ma', ?, 1)", arrayOf(h.id)) }
      HazardStore(context).run { ids(); close() }
      val first = snapshot()
      val ids = first.dropLast(1).map { it.substringBefore("|") }.toSet()
      // The repair of version 4 drops the twin once; a database already at 4 is left as it is.
      val expected = rows.map { it.id }.toSet() + "dgt-twin" + (if (version < 4) emptySet() else setOf("osm-n999"))
      assertEquals("from $version", expected, ids)
      assertEquals("from $version", "reports=${reports.size} regionRows=30", first.last())
      assertEquals("from $version: boxes", lined.size, first.count { it.substringBefore("|") in lined.map { l -> l.id } && !it.endsWith("|null|null") })
      raw { it.version = version }
      HazardStore(context).run { ids(); close() }
      raw { db -> assertEquals("from $version", 5, db.version) }
      assertEquals("from $version: the second upgrade changes nothing", first, snapshot())
    }
  }

  @Test
  fun aNewDatabaseCanBeCreatedTwice() {
    // Same race on a first install: the second opener read version 0 and creates the tables again.
    context.deleteDatabase("hazards.db")
    HazardStore(context).run { upsert(rows); close() }
    raw { it.version = 0 }
    HazardStore(context).run { ids(); close() }
    raw { db ->
      assertEquals(5, db.version)
      assertEquals(rows.size, count(db, "SELECT COUNT(*) FROM hazards"))
    }
  }

  @Test
  fun version3UpgradesStraightToVersion5() {
    oldPhone(3)
    HazardStore(context).run { ids(); close() }
    assertUpgradedAndComplete("3 to 5")
  }

  // ---- A real database, when one is given ----

  private class Census(val rows: Int, val reports: Int, val regionRows: Int, val regionBundles: Int, val lined: Int, val boxed: Int,
    val version: Int, val digest: String) {
    override fun toString() = "rows=$rows reports=$reports regionRows=$regionRows regionBundles=$regionBundles withLine=$lined boxed=$boxed version=$version"
  }

  private fun census(): Census = raw { db ->
    val hasBox = db.rawQuery("PRAGMA table_info(hazards)", null).use { c ->
      var found = false
      while (c.moveToNext()) if (c.getString(1) == "min_lat") found = true
      found
    }
    // Every row's id and payload, and every user table, in one digest: nothing may change but the new columns.
    val md = java.security.MessageDigest.getInstance("SHA-256")
    for (sql in listOf("SELECT id, type, lat, lon, payload FROM hazards ORDER BY id", "SELECT client_id, uploaded, payload FROM reports ORDER BY client_id",
      "SELECT region_id, hazard_id, owned FROM region_rows ORDER BY region_id, hazard_id", "SELECT region_id FROM region_bundles ORDER BY region_id")) {
      db.rawQuery(sql, null).use { c ->
        while (c.moveToNext()) for (k in 0 until c.columnCount) md.update((c.getString(k) ?: "\u0000").toByteArray())
      }
    }
    Census(
      count(db, "SELECT COUNT(*) FROM hazards"), count(db, "SELECT COUNT(*) FROM reports"), count(db, "SELECT COUNT(*) FROM region_rows"),
      count(db, "SELECT COUNT(*) FROM region_bundles"), count(db, "SELECT COUNT(*) FROM hazards WHERE payload LIKE '%\"line\"%'"),
      if (hasBox) count(db, "SELECT COUNT(*) FROM hazards WHERE min_lat IS NOT NULL AND max_lat IS NOT NULL AND min_lon IS NOT NULL AND max_lon IS NOT NULL") else 0,
      db.version, md.digest().joinToString("") { "%02x".format(it) },
    )
  }

  /**
   * Upgrades a copy of a real phone's database. Runs only when the environment variable
   * SCAR_REAL_HAZARDS_DB names such a file (it is never part of the repository); the file itself is
   * only read. Two stores open the copy at once, then it is opened again and upgraded a second time.
   */
  @Test
  fun aRealPhoneDatabaseUpgradesWithTwoOpenersAndLosesNothing() {
    val source = System.getenv("SCAR_REAL_HAZARDS_DB")?.let { java.io.File(it) }
    org.junit.Assume.assumeTrue("no real database given (SCAR_REAL_HAZARDS_DB)", source != null && source.isFile)
    val target = context.getDatabasePath("hazards.db")
    val pool = Executors.newFixedThreadPool(2)
    try {
      repeat(5) { round ->
        context.deleteDatabase("hazards.db")
        target.parentFile!!.mkdirs()
        source!!.copyTo(target, overwrite = true)
        val before = census()
        assertTrue("round $round: an old database, $before", before.version in 2..4)
        val barrier = CyclicBarrier(2)
        val failures = (0..1).map {
          pool.submit<Throwable?> {
            val store = HazardStore(context)
            try {
              barrier.await(10, TimeUnit.SECONDS)
              store.ids()
              null
            } catch (t: Throwable) {
              t
            } finally {
              store.close()
            }
          }
        }.mapNotNull { it.get(120, TimeUnit.SECONDS) }
        assertEquals("round $round", emptyList<String>(), failures.map { it.toString() })
        val after = census()
        println("real database, round $round: before $before; after $after")
        assertEquals(5, after.version)
        assertEquals("round $round: rows, reports and region tables unchanged", before.digest, after.digest)
        assertEquals(before.lined, after.lined)
        assertEquals("round $round: every row with a line has its box", after.lined, after.boxed)
        // A second upgrade of the same file (the version put back) changes nothing.
        raw { it.version = before.version }
        HazardStore(context).run { ids(); close() }
        val again = census()
        assertEquals(after.toString(), again.toString())
        assertEquals(after.digest, again.digest)
      }
    } finally {
      pool.shutdownNow()
      context.deleteDatabase("hazards.db")
    }
  }

  private companion object {
    const val NOW = "2026-12-25T00:00:00Z"
  }
}

package app.scarpirates.hazards

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Read side of the on-device hazard store. A JVM fake can implement this for tests. */
interface HazardStoreReader {
  /** Active hazards in or across the given bbox (degrees), nearest first to the bbox center. */
  fun activeHazardsInBox(
    nowUtc: String,
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
  ): List<Hazard>

  fun activeHazardById(id: String, nowUtc: String): Hazard?

  /** True when an active (non-expired) hazard with this id exists. */
  fun hasActiveHazard(id: String, nowUtc: String): Boolean

  /** The driver's own radar marks ([RadarHere]) that still hold at [nowUtc]. */
  fun marks(nowUtc: String): List<Hazard> = emptyList()

  /** All queued (not yet uploaded) reports, oldest first. */
  fun pendingReports(): List<QueuedReport>
}

/** Columns of the SELECTs below, in mapper order. */
private const val HAZARD_COLUMNS =
  "id, type, lat, lon, heading, created_at, expires_at, confirms, dismisses, osm_id, road, payload"

internal const val SQL_UPSERT =
  """
  INSERT INTO hazards (id, type, lat, lon, heading, created_at, expires_at, confirms, dismisses, osm_id, road, payload,
    min_lat, max_lat, min_lon, max_lon)
  VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
  ON CONFLICT(id) DO UPDATE SET
    type = excluded.type, lat = excluded.lat, lon = excluded.lon, heading = excluded.heading,
    created_at = excluded.created_at, expires_at = excluded.expires_at, confirms = excluded.confirms,
    dismisses = excluded.dismisses, osm_id = excluded.osm_id, road = excluded.road, payload = excluded.payload,
    min_lat = excluded.min_lat, max_lat = excluded.max_lat, min_lon = excluded.min_lon, max_lon = excluded.max_lon
  """

/**
 * Rows whose point lies in the box, or whose line's bounding box overlaps it (8 arguments, see
 * [boxArgs]). Two indexed searches: (lat, lon) for the points, and a partial index that holds only
 * the rows with a line.
 */
private const val IN_BOX =
  "(lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?) OR (min_lat <= ? AND max_lat >= ? AND min_lon <= ? AND max_lon >= ?)"

private fun boxArgs(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): Array<String> = arrayOf(
  minLat.toString(), maxLat.toString(), minLon.toString(), maxLon.toString(),
  maxLat.toString(), minLat.toString(), maxLon.toString(), minLon.toString(),
)

private const val SQL_QUEUE =
  "INSERT INTO reports (client_id, uploaded, payload) VALUES (?, 0, ?) " +
    "ON CONFLICT(client_id) DO NOTHING"

/**
 * On-device store — the only runtime source of truth for hazards (offline-first).
 * Seeded from the bundled snapshot, refreshed by LAN sync, read by the map layer,
 * the alert engine and the car screen.
 *
 * Plain `SQLiteOpenHelper` (the fork has no Room dependency); the JSON payload
 * column keeps parsing lossless so `GET /hazards/region` deltas upsert by id
 * without reshaping data. See the snapshot contract in hazard-service/API.md v2.
 */
class HazardStore(context: Context) : HazardStoreReader, HazardSyncStore, RegionBundleStore, OpenAreaStore {
  private val helper = DbHelper(context, "hazards.db")

  /** The driver's own answers about cameras; they follow a camera whose row is replaced ([carryAnswers]). */
  private val directions = HazardDirectionStore(context)
  private val cameraDirections by lazy { CameraDirections.of(context) }
  private val motorwayCameras by lazy { MotorwayCameras.of(context) }

  // The adapter-aware Gson is required on BOTH sides: plain Gson would write
  // enum names ("FIXED_CAMERA") instead of wire names ("fixed_camera").
  private val gson = HazardGson.create()

  /**
   * Rows with a line (watched zones, sections, long incidents) match wherever the line's bounding
   * box overlaps the search box. The bbox center is only used for ordering, so any in-box value works.
   */
  override fun activeHazardsInBox(
    nowUtc: String,
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
  ): List<Hazard> {
    val centerLat = (minLat + maxLat) / 2
    val centerLon = (minLon + maxLon) / 2
    helper.readableDatabase.rawQuery(
      // Column order must match [rowToHazard].
      """
      SELECT $HAZARD_COLUMNS
      FROM hazards
      WHERE (expires_at IS NULL OR expires_at > ?)
        AND ($IN_BOX)
      ORDER BY ((lat - ?) * (lat - ?) + (lon - ?) * (lon - ?)) ASC
      """.trimIndent(),
      arrayOf(
        nowUtc, *boxArgs(minLat, minLon, maxLat, maxLon),
        centerLat.toString(), centerLat.toString(),
        centerLon.toString(), centerLon.toString(),
      ),
    ).use { c -> return collectHazards(c) }
  }

  /**
   * Active hazards of one [type] in the bbox, same order as [activeHazardsInBox]. The closure feed
   * asks for all of Spain every minute while a route is up; filtering in SQL skips reading and
   * parsing the thousands of radars and sections it would throw away.
   */
  fun activeHazardsOfTypeInBox(
    nowUtc: String,
    type: HazardType,
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
  ): List<Hazard> {
    val centerLat = (minLat + maxLat) / 2
    val centerLon = (minLon + maxLon) / 2
    helper.readableDatabase.rawQuery(
      // Column order must match [rowToHazard].
      """
      SELECT $HAZARD_COLUMNS
      FROM hazards
      WHERE type = ?
        AND (expires_at IS NULL OR expires_at > ?)
        AND ($IN_BOX)
      ORDER BY ((lat - ?) * (lat - ?) + (lon - ?) * (lon - ?)) ASC
      """.trimIndent(),
      arrayOf(
        type.wireName,
        nowUtc, *boxArgs(minLat, minLon, maxLat, maxLon),
        centerLat.toString(), centerLat.toString(),
        centerLon.toString(), centerLon.toString(),
      ),
    ).use { c -> return collectHazards(c) }
  }

  override fun activeHazardById(id: String, nowUtc: String): Hazard? {
    helper.readableDatabase.rawQuery(
      // Column order must match [rowToHazard].
      """
      SELECT $HAZARD_COLUMNS
      FROM hazards
      WHERE id = ? AND (expires_at IS NULL OR expires_at > ?)
      LIMIT 1
      """.trimIndent(),
      arrayOf(id, nowUtc),
    ).use { c -> return if (c.moveToFirst()) rowToHazard(c) else null }
  }

  override fun hasActiveHazard(id: String, nowUtc: String): Boolean =
    helper.readableDatabase.rawQuery(
      "SELECT 1 FROM hazards WHERE id = ? AND (expires_at IS NULL OR expires_at > ?) LIMIT 1",
      arrayOf(id, nowUtc),
    ).use { it.moveToFirst() }

  override fun pendingReports(): List<QueuedReport> =
    helper.readableDatabase
      .rawQuery("SELECT payload FROM reports WHERE uploaded = 0 ORDER BY _id ASC", emptyArray())
      .use { c ->
        val reports = ArrayList<QueuedReport>(c.count)
        while (c.moveToNext()) reports.add(gson.fromJson(c.getString(0), QueuedReport::class.java))
        reports
      }

  /**
   * Upserts hazards by id — the apply rule of both the snapshot loader and deltas. The OSM twin of
   * a DGT/SCT camera is never kept, whichever of the two arrives first ([CameraTwins]).
   */
  override fun upsert(hazards: Collection<Hazard>) {
    if (hazards.isEmpty()) return
    val carried = ArrayList<Carry>()
    val db = helper.writableDatabase
    db.beginTransaction()
    try {
      write(db, hazards, carried)
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    keep(db, carried)
  }

  /** An answer to give to the row that took a leaving row's place, once the write is committed. */
  private class Carry(val toId: String, val answer: UserDirection)

  /** After the transaction: the preferences are only touched for rows that really are in the store now. */
  private fun keep(db: SQLiteDatabase, carried: List<Carry>) {
    if (db.inTransaction()) return
    for (c in carried) {
      if (db.rawQuery("SELECT 1 FROM hazards WHERE id = ?", arrayOf(c.toId)).use { it.moveToFirst() }) directions.setIfAbsent(c.toId, c.answer)
    }
  }

  /**
   * The upsert itself, inside the caller's transaction on the caller's open database. [complete]:
   * these rows say all there is to say, so what they leave out is taken off the stored rows too.
   */
  private fun write(db: SQLiteDatabase, hazards: Collection<Hazard>, carried: MutableList<Carry>, complete: Boolean = false) {
    if (hazards.isEmpty()) return
    run {
      val incoming = hazards.map(cameraDirections::applyTo).map { if (complete) it else keepKnown(db, it) }
      val plan = CameraTwins.plan(incoming) { storedNear(db, it) }
      val leaving = answeredRows(db, plan.deleteIds, merged = true)
      plan.deleteIds.forEach { db.delete("hazards", "id = ?", arrayOf(it)) }
      val stmt = db.compileStatement(SQL_UPSERT)
      plan.write.forEach { h ->
        stmt.bindString(1, h.id)
        stmt.bindString(2, h.type.wireName)
        stmt.bindDouble(3, h.lat)
        stmt.bindDouble(4, h.lon)
        if (h.heading != null) stmt.bindLong(5, h.heading.toLong()) else stmt.bindNull(5)
        stmt.bindString(6, h.createdAt)
        if (h.expiresAt != null) stmt.bindString(7, h.expiresAt) else stmt.bindNull(7)
        stmt.bindLong(8, h.confirms.toLong())
        stmt.bindLong(9, h.dismisses.toLong())
        if (h.osmId != null) stmt.bindString(10, h.osmId) else stmt.bindNull(10)
        if (h.road != null) stmt.bindString(11, h.road) else stmt.bindNull(11)
        stmt.bindString(12, gson.toJson(h))
        val bounds = LineBounds.of(h)
        for (k in 0 until 4) if (bounds != null) stmt.bindDouble(13 + k, bounds[k]) else stmt.bindNull(13 + k)
        stmt.execute()
      }
      carried.addAll(carryAnswers(db, leaving))
    }
  }

  /**
   * [h] with the direction and section line its stored row has and it lacks. The Catalan radar file
   * gives neither: written as it is, it took both off the trip pack's rows, and a camera without
   * them also counts as the twin of the other carriageway's OpenStreetMap camera, which then went.
   */
  private fun keepKnown(db: SQLiteDatabase, h: Hazard): Hazard {
    if (h.heading != null && h.line != null || !CameraTwins.isOfficialCamera(h)) return h
    val old = db.rawQuery("SELECT $HAZARD_COLUMNS FROM hazards WHERE id = ?", arrayOf(h.id)).use { c ->
      if (c.moveToFirst()) rowToHazard(c) else null
    } ?: return h
    if (WatchedZone.meters(h.lat, h.lon, old.lat, old.lon) > CameraDirections.MOVED_M) return h
    // The shipped list has the last word: a camera it says watches both ways gets no direction back.
    return cameraDirections.applyTo(h.copy(heading = h.heading ?: old.heading, line = h.line ?: old.line))
  }

  /**
   * A row about to leave that the driver has answered about, and the ids that stand around it now.
   * [merged]: it leaves because the official row of the same camera arrives in this very write.
   */
  private class Leaving(val row: Hazard, val neighboursBefore: Set<String>, val merged: Boolean)

  /** The rows among [ids] that the driver has answered a direction question about, as stored now. */
  private fun answeredRows(db: SQLiteDatabase, ids: Collection<String>, merged: Boolean): List<Leaving> {
    if (ids.isEmpty()) return emptyList()
    val answered = directions.all().keys
    if (answered.isEmpty()) return emptyList()
    return ids.filter { it in answered }.mapNotNull { id ->
      db.rawQuery("SELECT $HAZARD_COLUMNS FROM hazards WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) rowToHazard(c) else null }
    }.map { row -> Leaving(row, storedNear(db, row).mapTo(HashSet()) { it.id }, merged) }
  }

  /**
   * The driver's answer about a camera whose row has just left the store goes to the row that took
   * its place: a row that was not there before, same type, within 50 m, heading compatible
   * ([CameraTwins.areTwins]), and exactly one such row (a neighbour that stood there all along is
   * another camera). An id change (osm-r to osm-n) or a merge into the official row must not cost the
   * driver what they told the app. With no such row, or several, nothing moves. The answer under
   * the old id is never deleted, and a row that already has an answer keeps its own.
   *
   * Standing close is not enough to be the same camera: a row without a heading is compatible with
   * anything, the other carriageway's camera included. So the two must also be known to be one:
   * the official row this row was merged into, or two headings that agree. (An OpenStreetMap
   * relation and its device node have unrelated numbers and no row names the other, so an id
   * change without headings carries nothing: the driver is asked again.) And "other side" never goes to a row without a heading.
   * Returns what to write once the transaction is committed ([keep]).
   */
  private fun carryAnswers(db: SQLiteDatabase, left: List<Leaving>): List<Carry> {
    if (left.isEmpty()) return emptyList()
    val out = ArrayList<Carry>()
    val answers = directions.all()
    for (leaving in left) {
      val old = leaving.row
      val answer = answers[old.id] ?: continue
      if (db.rawQuery("SELECT 1 FROM hazards WHERE id = ?", arrayOf(old.id)).use { it.moveToFirst() }) continue // it is back
      val heirs = storedNear(db, old).filter { it.id !in leaving.neighboursBefore && CameraTwins.areTwins(old, it) }
      val heir = heirs.singleOrNull() ?: continue
      val one = leaving.merged || (old.heading != null && heir.heading != null)
      if (!one) continue
      if (answer == UserDirection.OPPOSITE && heir.heading == null) continue
      out.add(Carry(heir.id, answer))
    }
    return out
  }

  /**
   * Marks queued reports as uploaded after `POST /reports/batch`. Only ids that
   * appear in [clientIds] are flipped (per-item statuses); a failed batch leaves
   * the queue untouched for retry.
   */
  override fun markReportsUploaded(clientIds: Collection<String>) {
    if (clientIds.isEmpty()) return
    val db = helper.writableDatabase
    db.beginTransaction()
    try {
      val stmt = db.compileStatement("UPDATE reports SET uploaded = 1 WHERE client_id = ?")
      clientIds.forEach { clientId ->
        stmt.bindString(1, clientId)
        stmt.execute()
        // The server now owns this report (it comes back as its own row): drop the local twin.
        db.delete("hazards", "id = ?", arrayOf(HazardReporter.LOCAL_ID_PREFIX + clientId))
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  /** The driver's own radar marks ([RadarHere]) that still hold at [nowUtc]. */
  override fun marks(nowUtc: String): List<Hazard> =
    helper.readableDatabase.rawQuery(
      "SELECT $HAZARD_COLUMNS FROM hazards WHERE id LIKE ? AND (expires_at IS NULL OR expires_at > ?)",
      arrayOf(RadarHere.MARK_PREFIX + "%", nowUtc),
    ).use { collectHazards(it) }

  /** Deletes one mark of the driver's; any other row is left alone. */
  fun deleteMark(id: String): Boolean =
    RadarHere.isMark(id) && helper.writableDatabase.delete("hazards", "id = ?", arrayOf(id)) > 0

  /** Queue one report for the next LAN sync. */
  override fun queueReport(report: QueuedReport) {
    helper.writableDatabase.compileStatement(SQL_QUEUE).apply {
      bindString(1, report.clientId)
      bindString(2, gson.toJson(report))
      execute()
    }
  }

  /**
   * Makes the rows under one live-feed id prefix (e.g. `dgt-live-`) exactly [hazards]: upserts
   * them and deletes every row of that prefix that is gone from the feed (incident cleared).
   * One transaction, so the map never sees a half-applied feed.
   */
  fun replaceLiveSource(idPrefix: String, hazards: Collection<Hazard>) {
    val carried = ArrayList<Carry>()
    val db = helper.writableDatabase
    db.beginTransaction()
    try {
      write(db, hazards, carried)
      val keep = hazards.mapTo(HashSet()) { it.id }
      val stale = ArrayList<String>()
      db.rawQuery("SELECT id FROM hazards WHERE id LIKE ?", arrayOf("$idPrefix%")).use { c ->
        while (c.moveToNext()) c.getString(0).let { if (it !in keep) stale.add(it) }
      }
      stale.forEach { db.delete("hazards", "id = ?", arrayOf(it)) }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    keep(db, carried)
  }

  /** Deletes every hazard row whose `expires_at` has passed (prune after apply). */
  override fun pruneExpired(nowUtc: String) {
    helper.writableDatabase.execSQL(
      "DELETE FROM hazards WHERE expires_at IS NOT NULL AND expires_at <= ?",
      arrayOf(nowUtc),
    )
  }

  /**
   * SCA-180 Rev 3 §R3 — records a local confirm/dismiss vote on a hazard. Offline-first:
   * the vote is written to the on-device store only, so the alerter card never blocks on
   * the backend and never errors when it is unreachable. Returns false if the row is gone.
   */
  fun recordVote(id: String, nowUtc: String, confirm: Boolean): Boolean {
    val current = activeHazardById(id, nowUtc) ?: return false
    val updated = if (confirm) current.copy(confirms = current.confirms + 1)
    else current.copy(dismisses = current.dismisses + 1)
    upsert(listOf(updated))
    return true
  }

  override fun hasRegionBundle(regionId: String): Boolean =
    helper.readableDatabase.rawQuery("SELECT 1 FROM region_rows WHERE region_id = ? LIMIT 1", arrayOf(regionId))
      .use { it.moveToFirst() } ||
      // An applied bundle with zero rows still counts: remembered by its marker row.
      helper.readableDatabase.rawQuery("SELECT 1 FROM region_bundles WHERE region_id = ?", arrayOf(regionId))
        .use { it.moveToFirst() }

  /** Makes [regionId]'s rows exactly [hazards], keeping rows other sources or regions brought. */
  override fun applyRegionBundle(regionId: String, hazards: List<Hazard>) {
    replaceRegion(regionId, hazards, keepMarker = true)
  }

  /** Rows the app fetched itself for one (source, tile): replaced as a group, like a region bundle. */
  override fun applyOpenArea(areaId: String, hazards: List<Hazard>) {
    replaceRegion(areaId, hazards, keepMarker = true)
  }

  override fun removeRegionBundle(regionId: String) {
    replaceRegion(regionId, emptyList(), keepMarker = false)
  }

  private fun replaceRegion(regionId: String, hazards: List<Hazard>, keepMarker: Boolean) {
    val carried = ArrayList<Carry>()
    val db = helper.writableDatabase
    db.beginTransaction()
    try {
      val previous = HashMap<String, Boolean>()
      db.rawQuery("SELECT hazard_id, owned FROM region_rows WHERE region_id = ?", arrayOf(regionId)).use { c ->
        while (c.moveToNext()) previous[c.getString(0)] = c.getInt(1) != 0
      }
      val plan = RegionBundlePolicy.plan(
        hazards.map { it.id },
        previous,
        existsInStore = { id ->
          db.rawQuery("SELECT 1 FROM hazards WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() }
        },
        linkedElsewhere = { id ->
          db.rawQuery(
            "SELECT 1 FROM region_rows WHERE hazard_id = ? AND region_id != ? LIMIT 1",
            arrayOf(id, regionId),
          ).use { it.moveToFirst() }
        },
      )
      // Rows that leave go first: an official camera this very bundle drops must not count as
      // cover for the OpenStreetMap row that takes its place ([CameraTwins]), or neither is left.
      val leaving = answeredRows(db, plan.delete, merged = false)
      plan.delete.forEach { db.delete("hazards", "id = ?", arrayOf(it)) }
      write(db, hazards, carried, complete = regionId == TripPack.REGION_ID)
      carried.addAll(carryAnswers(db, leaving))
      plan.handOver.forEach {
        db.execSQL(
          "UPDATE region_rows SET owned = 1 WHERE hazard_id = ? AND region_id = " +
            "(SELECT region_id FROM region_rows WHERE hazard_id = ? AND region_id != ? LIMIT 1)",
          arrayOf(it, it, regionId),
        )
      }
      db.delete("region_rows", "region_id = ?", arrayOf(regionId))
      val stmt = db.compileStatement("INSERT INTO region_rows (region_id, hazard_id, owned) VALUES (?, ?, ?)")
      plan.links.forEach { (id, owned) ->
        stmt.bindString(1, regionId)
        stmt.bindString(2, id)
        stmt.bindLong(3, if (owned) 1 else 0)
        stmt.executeInsert()
      }
      if (keepMarker) {
        db.execSQL("INSERT OR REPLACE INTO region_bundles (region_id) VALUES (?)", arrayOf(regionId))
      } else {
        db.delete("region_bundles", "region_id = ?", arrayOf(regionId))
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    keep(db, carried)
  }

  fun close() {
    helper.close()
  }

  /** Stored rows of [h]'s type around it, for [CameraTwins] (only cameras without a line ask). */
  private fun storedNear(db: SQLiteDatabase, h: Hazard): List<Hazard> {
    if (!CameraTwins.mergeable(h)) return emptyList()
    val dLat = CameraTwins.SEARCH_DEG
    val dLon = dLat / maxOf(0.2, Math.cos(Math.toRadians(h.lat)))
    return db.rawQuery(
      "SELECT $HAZARD_COLUMNS FROM hazards WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? AND type = ?",
      arrayOf((h.lat - dLat).toString(), (h.lat + dLat).toString(), (h.lon - dLon).toString(),
        (h.lon + dLon).toString(), h.type.wireName),
    ).use { collectHazards(it) }
  }

  private fun collectHazards(c: Cursor): List<Hazard> {
    val hazards = ArrayList<Hazard>(c.count)
    while (c.moveToNext()) hazards.add(rowToHazard(c))
    return hazards
  }

  /** Every row any part of the app reads comes through here, so a broken line stops here ([LineBounds.sane]). */
  private fun rowToHazard(c: Cursor): Hazard {
    val row = LineBounds.sane(gson.fromJson(c.getString(11), Hazard::class.java))
    return motorwayCameras.applyTo(cameraDirections.applyTo(row))
  }

  /**
   * Every [HazardStore] has its own helper, and several open at app start. Android reads the database
   * version before it takes the write lock, so two helpers opening at once could both see the old
   * version and both run [onCreate] or [onUpgrade]: the second one then failed ("duplicate column
   * name", "table already exists") and its caller lost its pack apply or its warning. Two guards:
   * opening is serialised across all helpers of the process ([OPEN_LOCK]), so the second one reads
   * the version the first one left; and every step is safe to run on a database that already has it.
   */
  private class DbHelper(context: Context, name: String) : SQLiteOpenHelper(context, name, null, DB_VERSION) {
    override fun getWritableDatabase(): SQLiteDatabase = synchronized(OPEN_LOCK) { super.getWritableDatabase() }

    override fun getReadableDatabase(): SQLiteDatabase = synchronized(OPEN_LOCK) { super.getReadableDatabase() }

    override fun onCreate(db: SQLiteDatabase) {
      if (hasTable(db, "hazards")) {
        // Not a new database after all: another opener created it since the version was read.
        // Only make sure of its tables and columns; no step that rewrites rows runs here.
        createRegionTables(db)
        addLineBounds(db)
        return
      }
      db.execSQL(
        """
        CREATE TABLE hazards (
          id TEXT PRIMARY KEY NOT NULL,
          type TEXT NOT NULL,
          lat REAL NOT NULL,
          lon REAL NOT NULL,
          heading INTEGER,
          created_at TEXT NOT NULL,
          expires_at TEXT,
          confirms INTEGER NOT NULL DEFAULT 0,
          dismisses INTEGER NOT NULL DEFAULT 0,
          osm_id TEXT,
          road TEXT,
          payload TEXT NOT NULL,
          min_lat REAL,
          max_lat REAL,
          min_lon REAL,
          max_lon REAL
        )
        """.trimIndent(),
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS idx_hazards_geo ON hazards (lat, lon)")
      createLineIndex(db)
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS reports (
          _id INTEGER PRIMARY KEY AUTOINCREMENT,
          client_id TEXT NOT NULL UNIQUE,
          uploaded INTEGER NOT NULL DEFAULT 0,
          payload TEXT NOT NULL
        )
        """.trimIndent(),
      )
      createRegionTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
      // The version as it is now, inside the upgrade's transaction: [oldVersion] was read before
      // the lock and another opener may have upgraded since. Steps already done are not repeated.
      val from = maxOf(oldVersion, db.version)
      if (from < 2) createRegionTables(db)
      if (from < 3) clearOsmLines(db)
      if (from < 4) dropOsmTwins(db)
      if (from < 5) addLineBounds(db)
    }

    private fun hasTable(db: SQLiteDatabase, table: String): Boolean =
      db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table)).use { it.moveToFirst() }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> =
      db.rawQuery("PRAGMA table_info($table)", null).use { c ->
        val name = c.getColumnIndexOrThrow("name")
        val out = HashSet<String>()
        while (c.moveToNext()) out.add(c.getString(name))
        out
      }

    /** Only the rows with a line are in it, so a search reads a few hundred short entries at most. */
    private fun createLineIndex(db: SQLiteDatabase) {
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS idx_hazards_line ON hazards (min_lat, max_lat, min_lon, max_lon) WHERE min_lat IS NOT NULL",
      )
    }

    /**
     * v5: the bounding box of each row's line ([LineBounds]). Before it a watched zone was found
     * only near its midpoint, so most zones never warned at their entry. Adds columns and fills
     * them: no row and no report is touched otherwise. Safe on a database that already has them
     * (see the class comment): only missing columns are added, and filling them again gives the same.
     */
    private fun addLineBounds(db: SQLiteDatabase) {
      val present = columns(db, "hazards")
      for (column in listOf("min_lat", "max_lat", "min_lon", "max_lon")) {
        if (column !in present) db.execSQL("ALTER TABLE hazards ADD COLUMN $column REAL")
      }
      val gson = HazardGson.create()
      val boxes = ArrayList<Pair<String, DoubleArray>>()
      db.rawQuery("SELECT id, payload FROM hazards WHERE payload LIKE '%\"line\"%'", null).use { c ->
        while (c.moveToNext()) {
          // A row that cannot be read keeps its point search, as before.
          val box = runCatching { LineBounds.of(gson.fromJson(c.getString(1), Hazard::class.java)) }.getOrNull()
          if (box != null) boxes.add(c.getString(0) to box)
        }
      }
      for ((id, b) in boxes) {
        db.execSQL("UPDATE hazards SET min_lat = ?, max_lat = ?, min_lon = ?, max_lon = ? WHERE id = ?", arrayOf<Any>(b[0], b[1], b[2], b[3], id))
      }
      createLineIndex(db)
    }

    /**
     * v4: phones stored the OpenStreetMap row and the DGT/SCT row of the same camera side by side
     * (they warned twice). Delete the OSM twin where an official row covers it ([CameraTwins.isOfficial]).
     * User reports (their own table) and rows of other types stay.
     */
    private fun dropOsmTwins(db: SQLiteDatabase) {
      val gson = HazardGson.create()
      val rows = ArrayList<Hazard>()
      db.rawQuery(
        // Every camera row: which of them are official and which are OpenStreetMap's is [CameraTwins]'s to say.
        "SELECT payload FROM hazards WHERE type IN (?, ?)",
        arrayOf(HazardType.FIXED_CAMERA.wireName, HazardType.RED_LIGHT_CAMERA.wireName),
      ).use { c ->
        while (c.moveToNext()) runCatching { gson.fromJson(c.getString(0), Hazard::class.java) }.getOrNull()?.let(rows::add)
      }
      for (id in CameraTwins.coveredOsmIds(rows)) db.delete("hazards", "id = ?", arrayOf(id))
    }

    /**
     * v3: OpenStreetMap rows stored before 2026-12-22 could carry a false section line (a maxspeed
     * relation's from/to, or a camera network's first entry and first exit), painted as a red
     * section. Drop every OSM line; the trip pack and the next fetch put back the real sections.
     * Rows and user reports stay.
     */
    private fun clearOsmLines(db: SQLiteDatabase) {
      val fixed = ArrayList<Pair<String, String>>()
      db.rawQuery("SELECT id, payload FROM hazards WHERE id LIKE 'osm-%' AND payload LIKE '%\"line\"%'", null).use { c ->
        while (c.moveToNext()) StaleLines.withoutLine(c.getString(1))?.let { fixed.add(c.getString(0) to it) }
      }
      for ((id, payload) in fixed) db.execSQL("UPDATE hazards SET payload = ? WHERE id = ?", arrayOf(payload, id))
    }

    /** v2: which map region's bundle brought which hazard row (RegionBundles.kt). */
    private fun createRegionTables(db: SQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS region_rows (
          region_id TEXT NOT NULL,
          hazard_id TEXT NOT NULL,
          owned INTEGER NOT NULL,
          PRIMARY KEY (region_id, hazard_id)
        )
        """.trimIndent(),
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS idx_region_rows_hazard ON region_rows (hazard_id)")
      db.execSQL("CREATE TABLE IF NOT EXISTS region_bundles (region_id TEXT PRIMARY KEY NOT NULL)")
    }

    companion object {
      private const val DB_VERSION = 5

      /** One opener at a time in this process, whichever helper it uses. */
      private val OPEN_LOCK = Any()
    }
  }
}

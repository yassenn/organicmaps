package app.scarpirates.hazards

import android.content.Context
import android.database.sqlite.SQLiteDatabase

/** A database file as an older app version left it, for the migration tests. */
internal object OldDatabase {
  /** The tables of database versions 2 to 4 (they differ in their rows, not in their columns). */
  fun create(context: Context, version: Int, rows: List<Hazard>, reports: List<QueuedReport> = emptyList()) {
    val file = context.getDatabasePath("hazards.db")
    file.parentFile!!.mkdirs()
    val db = SQLiteDatabase.openOrCreateDatabase(file, null)
    val gson = HazardGson.create()
    try {
      db.execSQL(
        "CREATE TABLE hazards (id TEXT PRIMARY KEY NOT NULL, type TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, " +
          "heading INTEGER, created_at TEXT NOT NULL, expires_at TEXT, confirms INTEGER NOT NULL DEFAULT 0, " +
          "dismisses INTEGER NOT NULL DEFAULT 0, osm_id TEXT, road TEXT, payload TEXT NOT NULL)",
      )
      db.execSQL("CREATE INDEX idx_hazards_geo ON hazards (lat, lon)")
      db.execSQL(
        "CREATE TABLE reports (_id INTEGER PRIMARY KEY AUTOINCREMENT, client_id TEXT NOT NULL UNIQUE, " +
          "uploaded INTEGER NOT NULL DEFAULT 0, payload TEXT NOT NULL)",
      )
      db.execSQL(
        "CREATE TABLE region_rows (region_id TEXT NOT NULL, hazard_id TEXT NOT NULL, owned INTEGER NOT NULL, " +
          "PRIMARY KEY (region_id, hazard_id))",
      )
      db.execSQL("CREATE INDEX idx_region_rows_hazard ON region_rows (hazard_id)")
      db.execSQL("CREATE TABLE region_bundles (region_id TEXT PRIMARY KEY NOT NULL)")
      for (h in rows) {
        db.execSQL(
          "INSERT INTO hazards VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
          arrayOf(h.id, h.type.wireName, h.lat, h.lon, h.heading, h.createdAt, h.expiresAt, h.confirms, h.dismisses,
            h.osmId, h.road, gson.toJson(h)),
        )
      }
      for (r in reports) db.execSQL("INSERT INTO reports (client_id, payload) VALUES (?, ?)", arrayOf(r.clientId, gson.toJson(r)))
      db.version = version
    } finally {
      db.close()
    }
  }
}

/** Every active row of the store, by id. */
internal fun HazardStore.ids(): Set<String> =
  activeHazardsInBox("2026-12-25T00:00:00Z", -90.0, -180.0, 90.0, 180.0).mapTo(HashSet()) { it.id }

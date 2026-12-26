package app.scarpirates.nearby

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Read side of the on-device nearby-place store. A JVM fake implements it in tests. */
interface NearbyPlaceStoreReader {
    /** Fuel stations inside the given bbox (degrees). */
    fun fuelInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<FuelStation>

    /** SOS providers inside the given bbox (degrees). */
    fun sosInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<SosProvider>

    fun fuelCount(): Int

    fun sosCount(): Int
}

/** Write side of the on-device nearby-place store. */
interface NearbyPlaceStoreWriter {
    /** Applies rows by id (`INSERT OR REPLACE` semantics) — the snapshot contract. */
    fun upsertFuel(stations: Collection<FuelStation>)

    /** See [upsertFuel]. */
    fun upsertSos(providers: Collection<SosProvider>)

    /** Drops everything (used when a re-seed must start from a clean slate). */
    fun clearAll()
}

/**
 * On-device store — the only runtime source of truth for fuel stations and SOS
 * providers kept by this module. Nothing is bundled any more: the sample rows that
 * earlier versions seeded are deleted on upgrade (see [NearbyDemoRows]). Read by the map layer.
 *
 * One table for both kinds with a `kind` column and the parsed JSON payload kept
 * verbatim, so a future delta that adds fields round-trips without a schema
 * migration (the same approach [app.scarpirates.hazards.HazardStore] takes).
 * A separate database file from `hazards.db` keeps the two layers independent.
 */
class SqliteNearbyPlaceStore(context: Context) : NearbyPlaceStoreReader, NearbyPlaceStoreWriter {
    private val helper = DbHelper(context.applicationContext, DB_NAME)
    private val gson = NearbyGson.create()

    override fun fuelInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<FuelStation> =
        payloadsInBox(NearbyKind.FUEL.wireName, minLat, minLon, maxLat, maxLon)
            .map { gson.fromJson(it, FuelStation::class.java) }

    override fun sosInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<SosProvider> =
        payloadsInBox(NearbyKind.SOS.wireName, minLat, minLon, maxLat, maxLon)
            .map { gson.fromJson(it, SosProvider::class.java) }

    override fun fuelCount(): Int = count(NearbyKind.FUEL.wireName)

    override fun sosCount(): Int = count(NearbyKind.SOS.wireName)

    override fun upsertFuel(stations: Collection<FuelStation>) {
        upsert(NearbyKind.FUEL.wireName, stations.map { Row(it.id, it.lat, it.lon, gson.toJson(it)) })
    }

    override fun upsertSos(providers: Collection<SosProvider>) {
        upsert(NearbyKind.SOS.wireName, providers.map { Row(it.id, it.lat, it.lon, gson.toJson(it)) })
    }

    override fun clearAll() {
        helper.writableDatabase.execSQL("DELETE FROM places")
    }

    fun close() {
        helper.close()
    }

    private fun payloadsInBox(
        kind: String,
        minLat: Double,
        minLon: Double,
        maxLat: Double,
        maxLon: Double,
    ): List<String> =
        helper.readableDatabase.rawQuery(
            """
            SELECT payload FROM places
            WHERE kind = ? AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
            """.trimIndent(),
            arrayOf(
                kind,
                minLat.toString(), maxLat.toString(),
                minLon.toString(), maxLon.toString(),
            ),
        ).use { c ->
            val payloads = ArrayList<String>(c.count)
            while (c.moveToNext()) payloads.add(c.getString(0))
            payloads
        }

    private fun count(kind: String): Int =
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM places WHERE kind = ?", arrayOf(kind))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun upsert(kind: String, rows: List<Row>) {
        if (rows.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(SQL_UPSERT)
            rows.forEach { row ->
                stmt.bindString(1, kind)
                stmt.bindString(2, row.id)
                stmt.bindDouble(3, row.lat)
                stmt.bindDouble(4, row.lon)
                stmt.bindString(5, row.payload)
                stmt.execute()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Internal row shape; the payload keeps the parsed fields losslessly. */
    private data class Row(val id: String, val lat: Double, val lon: Double, val payload: String)

    private class DbHelper(context: Context, name: String) : SQLiteOpenHelper(context, name, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE places (
                  kind TEXT NOT NULL,
                  id TEXT NOT NULL,
                  lat REAL NOT NULL,
                  lon REAL NOT NULL,
                  payload TEXT NOT NULL,
                  PRIMARY KEY (kind, id)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_places_geo ON places (kind, lat, lon)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // v2: same schema; the invented sample rows seeded by v1 installs are deleted.
            if (oldVersion < 2) deleteDemoRows(db)
        }

        private fun deleteDemoRows(db: SQLiteDatabase) {
            val ids = db.rawQuery("SELECT DISTINCT id FROM places", null).use { c ->
                val all = ArrayList<String>(c.count)
                while (c.moveToNext()) all.add(c.getString(0))
                all
            }
            for (id in NearbyDemoRows.demoIds(ids)) db.delete("places", "id = ?", arrayOf(id))
        }

        companion object {
            private const val DB_VERSION = 2
        }
    }

    companion object {
        private const val DB_NAME = "nearby.db"

        /** Opens the store once so a pending upgrade (sample rows removed) runs. Never throws. */
        @JvmStatic
        fun migrate(context: Context) {
            try {
                val store = SqliteNearbyPlaceStore(context)
                try {
                    store.helper.writableDatabase
                } finally {
                    store.close()
                }
            } catch (_: Exception) {
                // A locked or broken store must never break app startup.
            }
        }

        private const val SQL_UPSERT =
            "INSERT INTO places (kind, id, lat, lon, payload) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT(kind, id) DO UPDATE SET lat = excluded.lat, lon = excluded.lon, " +
                "payload = excluded.payload"
    }
}
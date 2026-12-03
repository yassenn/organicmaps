package app.scarpirates.hazards

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** Write side of the hazard store (upserts and pruning). */
interface HazardStoreWriter {
  /** Applies rows by id (`INSERT OR REPLACE` semantics) — the snapshot contract. */
  fun upsert(hazards: Collection<Hazard>)

  /** Deletes rows whose `expires_at` has passed. */
  fun pruneExpired(nowUtc: String)
}

sealed class SnapshotLoadResult {
  data class Success(val header: SnapshotHeader, val rowsLoaded: Int) : SnapshotLoadResult()
  data class Failure(val reason: String) : SnapshotLoadResult()

  val isSuccess: Boolean get() = this is Success
}

/**
 * Streaming parser for the offline `*.hazards` snapshot (gzip + UTF-8 JSON Lines):
 * line 1 is the header, lines 2..n are hazard objects applied by id with
 * `INSERT OR REPLACE` (hazard-service/API.md v2, agreed on SCA-6).
 *
 * Memory stays bounded: rows are upserted in batches, never all held at once.
 * Expired rows from the file are pruned after the load so the store only keeps
 * what the map and alerts should show.
 */
object SnapshotLoader {
  /** The format the app implements; a bump in the file means deliberate handling here. */
  private const val SUPPORTED_FORMAT_VERSION = 1
  private const val EXPECTED_KIND = "hazard_snapshot"
  private const val BATCH_SIZE = 1000

  fun load(stream: InputStream, store: HazardStoreWriter, nowUtc: String): SnapshotLoadResult {
    val gson = HazardGson.create()
    val batch = ArrayList<Hazard>(BATCH_SIZE)
    var rowsLoaded = 0
    var header: SnapshotHeader? = null
    try {
      BufferedReader(InputStreamReader(GZIPInputStream(stream), Charsets.UTF_8)).use { reader ->
        var lineNo = 0
        var line: String?
        while (reader.readLine().also { line = it } != null) {
          lineNo++
          if (line.isNullOrBlank()) continue
          if (header == null) {
            val parsed = parseHeader(line!!)
              ?: return SnapshotLoadResult.Failure("invalid snapshot header at line 1")
            header = parsed
            continue
          }
          val hazard = gson.fromJson(line, Hazard::class.java)
          if (hazard == null || hazard.id.isBlank() || hazard.type == null) {
            return SnapshotLoadResult.Failure("invalid hazard row at line $lineNo")
          }
          batch.add(hazard)
          rowsLoaded++
          if (batch.size >= BATCH_SIZE) {
            store.upsert(batch)
            batch.clear()
          }
        }
      }
    } catch (e: IOException) {
      return SnapshotLoadResult.Failure("cannot read snapshot: ${e.message}")
    } catch (e: com.google.gson.JsonSyntaxException) {
      return SnapshotLoadResult.Failure("malformed snapshot JSON: ${e.message}")
    }

    val validHeader = header
      ?: return SnapshotLoadResult.Failure("snapshot has no header line")
    store.upsert(batch)
    store.pruneExpired(nowUtc)
    return SnapshotLoadResult.Success(validHeader, rowsLoaded)
  }

  /** Validates format version and kind; null when the header is unusable. */
  private fun parseHeader(line: String): SnapshotHeader? = try {
    val header = HazardGson.create().fromJson(line, SnapshotHeader::class.java)
    if (header != null &&
      header.formatVersion == SUPPORTED_FORMAT_VERSION &&
      header.kind == EXPECTED_KIND &&
      !header.serverTime.isBlank()
    ) {
      header
    } else {
      null
    }
  } catch (_: Exception) {
    null
  }

  /**
   * Upgrade path for an already-seeded store: copies the `line` of every snapshot row that has
   * one onto the stored row with the same id when that row has none (older snapshots shipped
   * tramo sections without their entry -> exit line, so they could never be painted red).
   * Everything else on the stored row (votes, heading, newer position) is kept. Returns the
   * number of rows updated, or -1 when the file cannot be read.
   */
  fun backfillLines(stream: InputStream, lookup: (String) -> Hazard?, store: HazardStoreWriter): Int {
    val gson = HazardGson.create()
    val updated = ArrayList<Hazard>()
    try {
      BufferedReader(InputStreamReader(GZIPInputStream(stream), Charsets.UTF_8)).use { reader ->
        reader.readLine() ?: return -1 // header
        while (true) {
          val line = reader.readLine() ?: break
          if (!line.contains("\"line\"")) continue
          val row = try { gson.fromJson(line, Hazard::class.java) } catch (_: Exception) { null } ?: continue
          val rowLine = row.line?.takeIf { it.size >= 2 } ?: continue
          val stored = lookup(row.id)
          when {
            stored == null -> updated.add(row)
            stored.line == null -> updated.add(stored.copy(line = rowLine))
          }
        }
      }
    } catch (e: IOException) {
      return -1
    }
    if (updated.isNotEmpty()) store.upsert(updated)
    return updated.size
  }
}

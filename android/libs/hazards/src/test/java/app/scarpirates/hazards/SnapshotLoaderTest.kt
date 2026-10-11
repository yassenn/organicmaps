package app.scarpirates.hazards

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotLoaderTest {
  private val store = FakeStore()

  @Test
  fun loadsHeaderAndRows() {
    val stream = gzip(
      headerJson() +
        hazardJson("dgt-1", "fixed_camera", "2026-10-11T15:58:25Z", null) +
        hazardJson("r-1", "police", "2026-10-11T15:58:25Z", "2026-10-11T18:00:00Z"),
    )
    val result = SnapshotLoader.load(stream, store, NOW)
    assertTrue("expected success, got $result", result.isSuccess)
    val success = result as SnapshotLoadResult.Success
    assertEquals(2, success.rowsLoaded)
    assertEquals("2026-10-11T16:51:50Z", success.header.serverTime)
    assertEquals(2, store.hazards.size)
    // Wire data survives the load: id, wire type, expiry.
    val police = store.hazards["r-1"]!!
    assertEquals(HazardType.POLICE, police.type)
    assertEquals("2026-10-11T18:00:00Z", police.expiresAt)
  }

  @Test
  fun rejectsWrongFormatVersion() {
    val stream = gzip("""{"format_version": 2, "kind": "hazard_snapshot", "server_time": "2026-10-11T16:51:50Z", "bbox": [27.5, -18.5, 44.5, 4.5], "count": 0}""")
    val result = SnapshotLoader.load(stream, store, NOW)
    assertEquals("invalid snapshot header at line 1", (result as SnapshotLoadResult.Failure).reason)
  }

  @Test
  fun rejectsWrongKind() {
    val stream = gzip("""{"format_version": 1, "kind": "bookmark_snapshot", "server_time": "2026-10-11T16:51:50Z", "bbox": [27.5, -18.5, 44.5, 4.5], "count": 0}""")
    val result = SnapshotLoader.load(stream, store, NOW)
    assertEquals("invalid snapshot header at line 1", (result as SnapshotLoadResult.Failure).reason)
  }

  @Test
  fun failsOnNonGzipInput() {
    val result = SnapshotLoader.load(ByteArrayInputStream("not gzip".toByteArray()), store, NOW)
    assertTrue((result as SnapshotLoadResult.Failure).reason.startsWith("cannot read snapshot"))
  }

  @Test
  fun prunesExpiredRowsAfterLoad() {
    val stream = gzip(
      headerJson() +
        hazardJson("r-expired", "police", "2026-10-11T15:58:25Z", "2026-10-11T15:00:00Z") +
        hazardJson("r-live", "police", "2026-10-11T15:58:25Z", "2026-10-12T15:00:00Z"),
    )
    val result = SnapshotLoader.load(stream, store, NOW)
    assertTrue(result.isSuccess)
    // The expired row was upserted but pruned before the load returns.
    assertEquals(setOf("r-live"), store.hazards.keys)
  }

  @Test
  fun unknownTypeRowDoesNotCrash() {
    val stream = gzip(
      headerJson() +
        """{"id":"x-1","type":"cows_on_road","lat":40.4,"lon":-3.7,"created_at":"2026-10-11T15:58:25Z","confirms":0,"dismisses":0}""",
    )
    val result = SnapshotLoader.load(stream, store, NOW)
    assertTrue(result.isSuccess)
    assertEquals(HazardType.HAZARD, store.hazards["x-1"]?.type)
  }

  // --- helpers ---

  private fun headerJson(): String =
    """{"format_version": 1, "kind": "hazard_snapshot", "server_time": "2026-10-11T16:51:50Z", "bbox": [27.5, -18.5, 44.5, 4.5], "count": 2}""" + "\n"

  private fun hazardJson(id: String, type: String, createdAt: String, expiresAt: String?): String {
    val expires = if (expiresAt != null) ",\"expires_at\":\"$expiresAt\"" else ""
    return "{\"id\":\"$id\",\"type\":\"$type\",\"lat\":40.41,\"lon\":-3.70,\"heading\":180," +
      "\"created_at\":\"$createdAt\"$expires,\"confirms\":0,\"dismisses\":0}\n"
  }

  private fun gzip(vararg lines: String): ByteArrayInputStream {
    val bytes = ByteArrayOutputStream()
    GZIPOutputStream(bytes).use { it.write(lines.joinToString("").toByteArray(Charsets.UTF_8)) }
    return ByteArrayInputStream(bytes.toByteArray())
  }

  private class FakeStore : HazardStoreWriter {
    val hazards = LinkedHashMap<String, Hazard>()
    var pruned = false

    override fun upsert(hazards: Collection<Hazard>) {
      this.hazards.putAll(hazards.associateBy { it.id })
    }

    override fun pruneExpired(nowUtc: String) {
      hazards.entries.removeIf { h ->
        val expiresAt = h.value.expiresAt
        expiresAt != null && expiresAt <= nowUtc
      }
      pruned = true
    }
  }

  private companion object {
    val NOW = "2026-10-11T17:00:00Z"
  }
}

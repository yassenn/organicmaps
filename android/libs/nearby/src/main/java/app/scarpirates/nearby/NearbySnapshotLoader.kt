package app.scarpirates.nearby

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** First line of a `*.places` snapshot (contract v1). */
data class NearbySnapshotHeader(
    @SerializedName("format_version") val formatVersion: Int,
    val kind: String,
    @SerializedName("server_time") val serverTime: String,
    val count: Int = -1,
)

sealed class NearbySnapshotLoadResult {
    /**
     * [skipped] counts rows that parsed but were unusable (missing id/name/coords);
     * they are ignored rather than failing the whole snapshot, so one bad row
     * cannot cost a region its fuel stations.
     */
    data class Success(
        val header: NearbySnapshotHeader,
        val fuelLoaded: Int,
        val sosLoaded: Int,
        val skipped: Int,
    ) : NearbySnapshotLoadResult()

    data class Failure(val reason: String) : NearbySnapshotLoadResult()

    val isSuccess: Boolean get() = this is Success
}

/**
 * Streaming parser for the offline `*.places` snapshot (gzip + UTF-8 JSON Lines):
 * line 1 is the header, lines 2..n are `kind`-discriminated place rows applied by
 * `id` with `INSERT OR REPLACE` (see the SCA-149 wave-4 places contract).
 *
 * Memory stays bounded: rows are upserted in batches, never all held at once.
 */
object NearbySnapshotLoader {
    /** The format this app implements; a bump in the file means deliberate handling here. */
    const val SUPPORTED_FORMAT_VERSION = 1
    const val EXPECTED_KIND = "place_snapshot"
    private const val BATCH_SIZE = 1000

    fun load(stream: InputStream, store: NearbyPlaceStoreWriter): NearbySnapshotLoadResult {
        val gson = NearbyGson.create()
        val fuel = ArrayList<FuelStation>(BATCH_SIZE)
        val sos = ArrayList<SosProvider>(BATCH_SIZE)
        var fuelLoaded = 0
        var sosLoaded = 0
        var skipped = 0
        var header: NearbySnapshotHeader? = null

        try {
            BufferedReader(InputStreamReader(GZIPInputStream(stream), Charsets.UTF_8)).use { reader ->
                var lineNo = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    lineNo++
                    if (line.isBlank()) continue

                    if (header == null) {
                        header = parseHeader(gson, line)
                            ?: return NearbySnapshotLoadResult.Failure("invalid snapshot header at line 1")
                        continue
                    }

                    when (val row = parseRow(gson, line)) {
                        is Row.Fuel -> {
                            fuel.add(row.station)
                            fuelLoaded++
                            if (fuel.size >= BATCH_SIZE) {
                                store.upsertFuel(fuel)
                                fuel.clear()
                            }
                        }

                        is Row.Sos -> {
                            sos.add(row.provider)
                            sosLoaded++
                            if (sos.size >= BATCH_SIZE) {
                                store.upsertSos(sos)
                                sos.clear()
                            }
                        }

                        Row.Unusable -> skipped++
                    }
                }
            }
        } catch (e: IOException) {
            return NearbySnapshotLoadResult.Failure("cannot read snapshot: ${e.message}")
        } catch (e: JsonParseException) {
            return NearbySnapshotLoadResult.Failure("malformed snapshot JSON: ${e.message}")
        }

        val validHeader = header ?: return NearbySnapshotLoadResult.Failure("snapshot has no header line")
        store.upsertFuel(fuel)
        store.upsertSos(sos)
        return NearbySnapshotLoadResult.Success(validHeader, fuelLoaded, sosLoaded, skipped)
    }

    /** Validates format version and kind; null when the header is unusable. */
    private fun parseHeader(gson: Gson, line: String): NearbySnapshotHeader? {
        val header = try {
            gson.fromJson(line, NearbySnapshotHeader::class.java)
        } catch (_: JsonParseException) {
            null
        } ?: return null

        return if (header.formatVersion == SUPPORTED_FORMAT_VERSION &&
            header.kind == EXPECTED_KIND &&
            !header.serverTime.isNullOrBlank()
        ) {
            header
        } else {
            null
        }
    }

    private sealed class Row {
        data class Fuel(val station: FuelStation) : Row()
        data class Sos(val provider: SosProvider) : Row()
        object Unusable : Row()
    }

    private fun parseRow(gson: Gson, line: String): Row {
        // Malformed JSON is a corrupt snapshot and fails the whole load (the caller
        // catches JsonParseException). A structurally odd *row* — a number where a
        // string belongs, say — is only skipped.
        val obj: JsonObject = JsonParser.parseString(line).asJsonObject
        return try {
            rowFrom(gson, obj)
        } catch (_: RuntimeException) {
            Row.Unusable
        }
    }

    private fun rowFrom(gson: Gson, obj: JsonObject): Row {
        return when (NearbyKind.fromWireName(obj.stringOrNull("kind"))) {
            NearbyKind.FUEL ->
                if (hasRequiredFields(obj)) {
                    val station = gson.fromJson(obj, FuelStation::class.java)
                    if (station.isValid) Row.Fuel(station) else Row.Unusable
                } else {
                    Row.Unusable
                }

            NearbyKind.SOS ->
                if (hasRequiredFields(obj)) {
                    val provider = gson.fromJson(obj, SosProvider::class.java)
                    if (provider.isValid) Row.Sos(provider) else Row.Unusable
                } else {
                    Row.Unusable
                }

            // A future kind from a newer source; ignore it instead of failing the load.
            null -> Row.Unusable
        }
    }

    /**
     * Required keys are checked on the raw object because Gson leaves a missing
     * primitive at its JVM default (0.0), which would otherwise look like a valid
     * "Null Island" station.
     */
    private fun hasRequiredFields(obj: JsonObject): Boolean =
        listOf("id", "name", "lat", "lon").all { obj.has(it) && !obj.get(it).isJsonNull } &&
            obj.get("id").asString.isNotBlank() &&
            obj.get("name").asString.isNotBlank()

    private fun JsonObject.stringOrNull(key: String): String? =
        if (has(key) && !get(key).isJsonNull) get(key).asString else null
}
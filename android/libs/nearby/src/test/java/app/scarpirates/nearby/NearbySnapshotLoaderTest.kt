package app.scarpirates.nearby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class NearbySnapshotLoaderTest {
    private class FakeStore : NearbyPlaceStoreWriter {
        val fuel = ArrayList<FuelStation>()
        val sos = ArrayList<SosProvider>()

        override fun upsertFuel(stations: Collection<FuelStation>) {
            fuel.addAll(stations)
        }

        override fun upsertSos(providers: Collection<SosProvider>) {
            sos.addAll(providers)
        }

        override fun clearAll() {
            fuel.clear()
            sos.clear()
        }
    }

    private fun gzip(vararg lines: String): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(lines.joinToString("\n").toByteArray(Charsets.UTF_8)) }
        return ByteArrayInputStream(out.toByteArray())
    }

    private val header =
        """{"format_version":1,"kind":"place_snapshot","server_time":"2026-10-13T00:00:00Z","count":3}"""

    @Test
    fun loadsFuelAndSosRows() {
        val store = FakeStore()
        val result = NearbySnapshotLoader.load(
            gzip(
                header,
                """{"kind":"fuel","id":"f1","name":"Repsol","lat":40.1,"lon":-3.1,"prices":{"euro95":1.6}}""",
                """{"kind":"sos","id":"s1","name":"Bomberos","lat":40.2,"lon":-3.2,"category":"fire_station"}""",
            ),
            store,
        )
        assertTrue(result is NearbySnapshotLoadResult.Success)
        assertEquals(1, store.fuel.size)
        assertEquals(1, store.sos.size)
        assertEquals(1.6, store.fuel[0].priceFor(FuelType.EURO95)!!, 1e-9)
        assertEquals(SosCategory.FIRE_STATION, store.sos[0].category)
    }

    @Test
    fun unknownKindAndBadRowsAreSkippedNotFatal() {
        val store = FakeStore()
        val result = NearbySnapshotLoader.load(
            gzip(
                header,
                """{"kind":"charging","id":"c1","name":"Charger","lat":40.0,"lon":-3.0}""",
                """{"kind":"fuel","id":"","name":"NoId","lat":40.0,"lon":-3.0}""",
                """{"kind":"fuel","id":"f1","name":"Good","lat":40.1,"lon":-3.1}""",
            ),
            store,
        )
        val success = result as NearbySnapshotLoadResult.Success
        assertEquals(1, success.fuelLoaded)
        // Two unusable rows: the unknown "charging" kind and the blank-id fuel row.
        assertEquals(2, success.skipped)
        assertEquals(listOf("f1"), store.fuel.map { it.id })
    }

    @Test
    fun unknownSosCategoryBecomesOther() {
        val store = FakeStore()
        NearbySnapshotLoader.load(
            gzip(
                header,
                """{"kind":"sos","id":"s1","name":"Unknown","lat":40.2,"lon":-3.2,"category":"flood_siren"}""",
            ),
            store,
        )
        assertEquals(SosCategory.OTHER, store.sos[0].category)
    }

    @Test
    fun badHeaderFails() {
        val store = FakeStore()
        val result = NearbySnapshotLoader.load(
            gzip("""{"format_version":2,"kind":"place_snapshot","server_time":"2026-10-13T00:00:00Z"}"""),
            store,
        )
        assertTrue(result is NearbySnapshotLoadResult.Failure)
    }
}

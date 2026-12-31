package app.organicmaps.datamove

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.scarpirates.hazards.Hazard
import app.scarpirates.hazards.HazardDirectionStore
import app.scarpirates.hazards.HazardStore
import app.scarpirates.hazards.HazardType
import app.scarpirates.hazards.RadarHere
import app.scarpirates.hazards.UserDirection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataMoveTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val bookmark = File(context.filesDir, "bookmarks/My places.kml")
    private val settings = File(context.filesDir, "settings.ini")
    private val learnedTimes = File(context.filesDir, "drive_times.txt")
    private val habits = File(context.noBackupFilesDir, "driving_habits.txt")
    private val trips = File(context.noBackupFilesDir, "trips.txt")
    private val currentTrip = File(context.noBackupFilesDir, "trips.txt.now")

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val defaultPrefs get() = prefs(context.packageName + "_preferences")

    private fun File.fill(text: String) {
        parentFile!!.mkdirs()
        writeText(text)
    }

    private fun mark(id: String) = Hazard(
        id = RadarHere.MARK_PREFIX + id,
        type = HazardType.FIXED_CAMERA,
        lat = 36.1,
        lon = -5.4,
        createdAt = "2026-12-01T00:00:00Z",
    )

    private fun <T> withStore(block: (HazardStore) -> T): T {
        val store = HazardStore(context)
        try {
            return block(store)
        } finally {
            store.close()
        }
    }

    private fun marks() = withStore { store -> store.marks("2026-12-28T00:00:00Z").map { it.id } }

    private fun fillApp() {
        bookmark.fill("<kml>Home</kml>")
        val kept = "StoragePath=/data/app.debug/files/\nGpsTrackingEnabled=true\n"
        settings.fill("MeasurementUnits=Metric\n${kept}Night3d=true\n")
        learnedTimes.fill("learned")
        habits.fill("habits")
        trips.fill("trips")
        currentTrip.fill("just driven")
        File(context.filesDir, "timetables/es.sctt").fill("big")
        withStore { it.upsert(listOf(mark("one"))) }
        HazardDirectionStore(context).set("osm-n1", UserDirection.OPPOSITE)
        defaultPrefs.edit().putBoolean("on", true).putInt("int", 7).putLong("long", Long.MAX_VALUE)
            .putFloat("float", 0.1f).putString("text", "ñ\"\n").putStringSet("set", setOf("a", "b")).commit()
        prefs("OrganicMapsPrefs").edit().putString("OsmOAuth2Token", "secret-token").putInt("LaunchNumber", 3)
            .commit()
        prefs("scar_fuel").edit().putBoolean("state_permission_asked", true).putInt("tank", 40).commit()
        prefs("hazards_settings").edit().putString("hazards_provider_key_x", "secret-source").commit()
        prefs("secure").edit().putString("key", "secret-key").commit()
    }

    /** As in another installation: other data in the same places. */
    private fun changeApp() {
        bookmark.delete()
        File(context.filesDir, "bookmarks/Other.kml").fill("other")
        settings.fill("MeasurementUnits=Foot\n")
        learnedTimes.fill("nothing")
        habits.delete()
        trips.fill("other trips")
        currentTrip.delete()
        withStore {
            it.deleteMark(mark("one").id)
            it.upsert(listOf(mark("two")))
        }
        HazardDirectionStore(context).clear("osm-n1")
        defaultPrefs.edit().clear().putString("other", "x").commit()
        prefs("OrganicMapsPrefs").edit().clear().putString("OsmOAuth2Token", "own login").putInt("old", 1).commit()
        prefs("scar_fuel").edit().clear().commit()
        prefs("auto_self_install").edit().putBoolean("used", true).commit()
    }

    private fun export(versionCode: Int = 100): ByteArray =
        ByteArrayOutputStream().also { DataMove.export(context, versionCode, "1.0", 1234L) { it } }.toByteArray()

    private fun stage(file: ByteArray, versionCode: Int = 100) =
        DataMove.stage(context, versionCode, ByteArrayInputStream(file))

    private fun refusalOf(file: ByteArray, versionCode: Int = 100) =
        assertThrows(DataMove.RefusedException::class.java) { stage(file, versionCode) }.refusal

    private fun entriesOf(file: ByteArray): Map<String, ByteArray> = ZipInputStream(file.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
    }

    private fun zipOf(entries: Map<String, ByteArray>) = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
            }
        }
    }.toByteArray()

    private fun assertOldData() {
        assertEquals("<kml>Home</kml>", bookmark.readText())
        assertFalse(File(context.filesDir, "bookmarks/Other.kml").exists())
        assertEquals("MeasurementUnits=Metric\nNight3d=true\n", settings.readText())
        assertEquals("learned", learnedTimes.readText())
        assertEquals("habits", habits.readText())
        assertEquals("trips", trips.readText())
        assertEquals("just driven", currentTrip.readText())
        assertEquals("a drive that is over", 0L, currentTrip.lastModified())
        assertEquals(listOf(mark("one").id), marks())
        assertEquals(UserDirection.OPPOSITE, HazardDirectionStore(context).get("osm-n1"))
        val expected = mapOf(
            "on" to true,
            "int" to 7,
            "long" to Long.MAX_VALUE,
            "float" to 0.1f,
            "text" to "ñ\"\n",
            "set" to setOf("a", "b"),
        )
        assertEquals(expected, defaultPrefs.all)
        assertEquals(3, prefs("OrganicMapsPrefs").getInt("LaunchNumber", 0))
        assertEquals(mapOf("tank" to 40), prefs("scar_fuel").all)
    }

    @Test
    fun `everything the driver has built up arrives`() {
        fillApp()
        val file = export()
        assertEquals(DataMove.Origin("1.0", 1234L), DataMove.verify(context, 100, file.inputStream()))
        changeApp()

        stage(file, versionCode = 101)
        assertEquals("nothing", learnedTimes.readText()) // not before the restart
        DataMove.applyConfirmed(context)
        assertEquals("nothing", learnedTimes.readText()) // nor without the driver's yes
        DataMove.confirm(context)
        DataMove.applyConfirmed(context)

        assertOldData()
        // These belong to the installation.
        assertTrue(prefs("auto_self_install").getBoolean("used", false))
        assertEquals(mapOf("OsmOAuth2Token" to "own login", "LaunchNumber" to 3), prefs("OrganicMapsPrefs").all)
        // Once only.
        learnedTimes.writeText("newer")
        DataMove.applyConfirmed(context)
        assertEquals("newer", learnedTimes.readText())
    }

    @Test
    fun `an import that was cut off goes on at the next start`() {
        fillApp()
        val file = export()
        changeApp()
        stage(file)
        DataMove.confirm(context)
        // As if the process had died after the places and the first of the settings.
        val dir = File(context.noBackupFilesDir, "data_move.confirmed")
        File(context.filesDir, "bookmarks").deleteRecursively()
        assertTrue(File(dir, "files/bookmarks").renameTo(File(context.filesDir, "bookmarks")))
        settings.delete()

        DataMove.applyConfirmed(context)
        assertOldData()
    }

    @Test
    fun `the copy of the database is whole while the app writes`() {
        fillApp()
        val store = HazardStore(context)
        store.upsert(listOf(mark("open")))
        val file = export()
        store.upsert(listOf(mark("later")))
        store.close()
        stage(file)
        DataMove.confirm(context)
        DataMove.applyConfirmed(context)
        assertEquals(setOf(mark("one").id, mark("open").id), marks().toSet())
        assertFalse(File(context.cacheDir, "data_move.db").exists())
    }

    @Test
    fun `secrets and what can be fetched again stay out`() {
        fillApp()
        val entries = entriesOf(export())
        val all = entries.values.joinToString { it.decodeToString() }
        assertFalse("secret-token" in all)
        assertFalse("secret-key" in all)
        assertFalse("secret-source" in all)
        assertNull(entries["files/timetables/es.sctt"])
        assertTrue("files/bookmarks/My places.kml" in entries)
    }

    @Test
    fun `a new app without data can be saved too`() {
        val file = export()
        stage(file)
        DataMove.confirm(context)
        DataMove.applyConfirmed(context)
        assertFalse(bookmark.exists())
    }

    @Test
    fun `other and damaged files change nothing`() {
        fillApp()
        val file = export()
        val entries = entriesOf(file)
        assertEquals(DataMove.Refusal.NOT_OUR_FILE, refusalOf("not a zip".toByteArray()))
        assertEquals(DataMove.Refusal.NOT_OUR_FILE, refusalOf(ByteArray(0)))
        assertEquals(DataMove.Refusal.NOT_OUR_FILE, refusalOf(zipOf(mapOf("photo.jpg" to ByteArray(9)))))
        for (name in listOf("files/../databases/x", "files/bookmarks/../../x", "/etc/x", "files/other.txt")) {
            assertEquals(DataMove.Refusal.NOT_OUR_FILE, refusalOf(zipOf(entries + (name to ByteArray(1)))))
        }
        assertEquals(DataMove.Refusal.DAMAGED, refusalOf(zipOf(entries - "files/drive_times.txt")))
        assertEquals(DataMove.Refusal.DAMAGED, refusalOf(zipOf(entries + ("hazards.db" to ByteArray(5000) { 1 }))))
        val brokenPreferences = listOf(
            "{",
            """{"a":1}""",
            """{"a":{"b":1}}""",
            """{"a":{"b":["float","x"]}}""",
            """{"a":{"b":["other",1]}}""",
            """{"a/b":{}}""",
            """{"secure":{}}""",
        )
        for (preferences in brokenPreferences) {
            val changed = entries + ("preferences.json" to preferences.toByteArray())
            assertEquals(DataMove.Refusal.DAMAGED, refusalOf(zipOf(changed)))
        }
        assertEquals(DataMove.Refusal.FROM_NEWER_VERSION, refusalOf(file, versionCode = 99))
        for (length in listOf(file.size / 4, file.size / 2, file.size * 3 / 4)) {
            assertThrows(java.io.IOException::class.java) { stage(file.copyOf(length)) }
        }
        assertFalse(File(context.noBackupFilesDir, "data_move.staged").exists())
        assertThrows(java.io.IOException::class.java) { DataMove.confirm(context) }
        DataMove.applyConfirmed(context)
        assertEquals("learned", learnedTimes.readText())
    }

    @Test
    fun `an old zip with another alphabet is refused`() {
        val zip = zipOf(mapOf("xxxx.jpg" to ByteArray(9)))
        val name = "xxxx.jpg".toByteArray()
        for (at in 0..zip.size - name.size) {
            if (zip.copyOfRange(at, at + name.size).contentEquals(name)) zip[at] = 0xE9.toByte()
        }
        assertEquals(DataMove.Refusal.NOT_OUR_FILE, refusalOf(zip))
    }

    @Test
    fun `an import that fails halfway neither stops the app nor comes back`() {
        fillApp()
        stage(export())
        DataMove.confirm(context)
        val dir = File(context.noBackupFilesDir, "data_move.confirmed")
        File(dir, "preferences.json").writeText("{")
        DataMove.applyConfirmed(context)
        assertFalse(dir.exists())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    /** A database that Android finds damaged is deleted by default; the driver's own must never be. */
    @Test
    fun `a damaged database is left where it is`() {
        val database = context.getDatabasePath("hazards.db")
        database.fill("x".repeat(5000))
        assertThrows(java.io.IOException::class.java) {
            DataMove.export(context, 100, "1.0", 0L) { throw AssertionError("An old file must stay as it is") }
        }
        assertTrue(database.exists())
        SQLiteDatabase.deleteDatabase(database)
    }
}

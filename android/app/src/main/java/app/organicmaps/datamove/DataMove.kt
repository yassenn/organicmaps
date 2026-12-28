package app.organicmaps.datamove

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import app.organicmaps.sdk.util.log.Logger
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Moves what the driver has built up in this app (saved places, radar answers, own radar marks, settings, learned
 * drives) into another installation of it, through one file that they save and open themselves. Two builds with
 * different application ids or signing keys can't read each other's data in any other way.
 *
 * The file is a plain zip. Maps are not in it (gigabytes, downloaded again), nor are account tokens.
 *
 * Importing has two steps, because a running app holds its settings in memory and would write them back over the new
 * ones: [stage] unpacks and checks the file, [confirm] marks it as wanted, and [applyConfirmed] puts it in place at the
 * next start, before anything has read any setting.
 */
object DataMove {
    enum class Refusal { NOT_OUR_FILE, DAMAGED, FROM_NEWER_VERSION }

    class RefusedException(val refusal: Refusal, cause: Throwable? = null) : IOException(refusal.name, cause)

    /** What a checked file says about itself. */
    data class Origin(val versionName: String, val createdAtMs: Long)

    private const val TAG = "DataMove"
    private const val FORMAT = 1

    private const val MANIFEST = "manifest.json"
    private const val PREFERENCES = "preferences.json"
    private const val DATABASE = "hazards.db"
    private const val FILES = "files/"
    private const val HABITS = "driving_habits.txt"

    private const val SETTINGS = "settings.ini"

    /** The place of the maps names the other installation's folder. */
    private const val STORAGE_PATH_LINE = "StoragePath="

    /** Files and whole folders under filesDir. What the app can fetch or make again is left out. */
    private val MOVED_FILES = listOf(
        "bookmarks",
        "drive_times.txt",
        "fuel/user_prices.json",
        "hazard_bundles",
        "power_manager_config",
        SETTINGS,
        "voice-prompts",
    )

    /** Preferences that belong to this installation, not to the driver. "secure" holds secrets. */
    private val KEPT_PREFERENCES = setOf("secure", "auto_self_install", "_has_set_default_values")
    private val KEPT_PREFERENCES_PREFIXES = listOf("androidx.", "com.google.", "WebView")

    /** The OpenStreetMap account in the main preferences, see OsmOAuth. A file that travels must not log anyone in. */
    private const val ACCOUNT_KEY_PREFIX = "Osm"

    /** The default preferences are named after the application id, which differs between the two installations. */
    private const val DEFAULT_PREFERENCES = "default"

    private const val STAGED = "data_move.staged"
    private const val CONFIRMED = "data_move.confirmed"

    /** The snapshot of the database needs SQLite 3.27. */
    @JvmStatic
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    fun isAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** Writes the file to [output] and closes it. */
    @WorkerThread
    @RequiresApi(Build.VERSION_CODES.R)
    @Throws(IOException::class)
    fun export(context: Context, versionCode: Int, versionName: String, nowMs: Long, output: OutputStream) {
        val snapshot = File(context.cacheDir, "data_move.db")
        try {
            val entries = LinkedHashMap<String, () -> InputStream>()
            val preferences = readPreferences(context).toString().toByteArray()
            entries[PREFERENCES] = { preferences.inputStream() }
            if (snapshotDatabase(context, snapshot)) entries[DATABASE] = { snapshot.inputStream() }
            for (path in listMovedFiles(context.filesDir)) {
                val file = File(context.filesDir, path)
                entries[FILES + path] = if (path == SETTINGS) ({ movedSettings(file) }) else ({ file.inputStream() })
            }
            File(context.noBackupFilesDir, HABITS).let { if (it.isFile) entries[HABITS] = { it.inputStream() } }

            val manifest = JSONObject()
                .put("format", FORMAT)
                .put("version_code", versionCode)
                .put("version_name", versionName)
                .put("created_at_ms", nowMs)
                .put("entries", JSONArray(entries.keys))
            ZipOutputStream(output.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest.toString().toByteArray())
                for ((name, open) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    open().use { it.copyTo(zip) }
                }
                zip.closeEntry()
            }
        } finally {
            snapshot.delete()
        }
    }

    /** Reads a file just written back to its end and checks it as an import would. Changes nothing. */
    @WorkerThread
    @Throws(IOException::class)
    fun verify(context: Context, versionCode: Int, input: InputStream): Origin {
        val dir = File(context.cacheDir, "data_move.check")
        try {
            return unpack(input, dir, versionCode)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Unpacks and checks the file. Nothing of this app changes until [confirm] and a restart. */
    @WorkerThread
    @Throws(IOException::class)
    fun stage(context: Context, versionCode: Int, input: InputStream): Origin {
        val dir = File(context.noBackupFilesDir, STAGED)
        var isComplete = false
        try {
            return unpack(input, dir, versionCode).also { isComplete = true }
        } finally {
            if (!isComplete) dir.deleteRecursively()
        }
    }

    /** The staged data replaces this app's own at the next start. The caller restarts the app. */
    @Throws(IOException::class)
    fun confirm(context: Context) {
        val confirmed = File(context.noBackupFilesDir, CONFIRMED)
        confirmed.deleteRecursively()
        if (!File(context.noBackupFilesDir, STAGED).renameTo(confirmed)) throw IOException("Can't confirm the import")
    }

    fun discard(context: Context) {
        File(context.noBackupFilesDir, STAGED).deleteRecursively()
    }

    /**
     * At the start of the process, before anything reads a setting, a file or the database. Everything is moved by
     * renaming and is gone from the staged folder once it is in place, so when the process dies halfway the next start
     * goes on where this one stopped.
     */
    @JvmStatic
    fun applyConfirmed(context: Context) {
        val dir = File(context.noBackupFilesDir, CONFIRMED)
        if (!dir.exists()) return
        try {
            for (path in MOVED_FILES) replace(File(dir, FILES + path), File(context.filesDir, path))
            replace(File(dir, HABITS), File(context.noBackupFilesDir, HABITS))
            val database = File(dir, DATABASE)
            if (database.exists()) {
                val target = context.getDatabasePath(DATABASE)
                SQLiteDatabase.deleteDatabase(target) // with its journals, which would corrupt the new one
                replace(database, target)
            }
            val preferences = File(dir, PREFERENCES)
            if (preferences.exists()) {
                writePreferences(context, JSONObject(preferences.readText()))
                preferences.delete()
            }
            Logger.i(TAG, "The moved data is in place")
        } catch (e: IOException) {
            Logger.e(TAG, "The moved data is only partly in place", e)
        } catch (e: JSONException) {
            Logger.e(TAG, "The moved data is only partly in place", e)
        }
        // Also after a failure: tried again at a later start, it would undo what the driver did in between.
        dir.deleteRecursively()
    }

    @Throws(IOException::class)
    private fun replace(source: File, target: File) {
        if (!source.exists()) return
        target.deleteRecursively()
        target.parentFile?.mkdirs()
        if (!source.renameTo(target)) throw IOException("Can't put ${target.name} in place")
    }

    private fun listMovedFiles(root: File): List<String> = MOVED_FILES.flatMap { path ->
        File(root, path).walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }
            .map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()
    }

    private fun isMovedFile(path: String) = MOVED_FILES.any { path == it || path.startsWith("$it/") }

    private fun isKnownEntry(name: String) = name == PREFERENCES || name == DATABASE || name == HABITS ||
        name.startsWith(FILES) && isMovedFile(name.removePrefix(FILES)) && ".." !in name.split('/')

    private fun movedSettings(file: File): InputStream =
        file.readLines().filterNot { it.startsWith(STORAGE_PATH_LINE) }.joinToString("") { it + "\n" }
            .byteInputStream()

    // By default Android deletes a database that it finds damaged.
    private fun open(file: File, flags: Int) = SQLiteDatabase.openDatabase(file.path, null, flags) { }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun snapshotDatabase(context: Context, snapshot: File): Boolean {
        val source = context.getDatabasePath(DATABASE)
        if (!source.exists()) return false
        snapshot.delete()
        try {
            // A consistent copy, whatever the rest of the app is writing meanwhile.
            open(source, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("VACUUM INTO ?", arrayOf(snapshot.path))
            }
        } catch (e: SQLiteException) {
            throw IOException("Can't copy the database", e)
        }
        return true
    }

    @Throws(IOException::class)
    private fun unpack(input: InputStream, dir: File, versionCode: Int): Origin {
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("Can't create a folder for the import")
        ZipInputStream(input.buffered()).use { zip ->
            // The manifest comes first, so any other file is refused before it is unpacked.
            if (zip.nextEntry?.name != MANIFEST) throw RefusedException(Refusal.NOT_OUR_FILE)
            try {
                val manifest = JSONObject(zip.readBytes().decodeToString())
                if (manifest.getInt("format") > FORMAT || manifest.getInt("version_code") > versionCode) {
                    throw RefusedException(Refusal.FROM_NEWER_VERSION)
                }
                val origin = Origin(manifest.getString("version_name"), manifest.getLong("created_at_ms"))
                val missing = manifest.getJSONArray("entries").let { all -> List(all.length(), all::getString) }
                    .toMutableSet()
                while (true) {
                    val name = (zip.nextEntry ?: break).name
                    if (!isKnownEntry(name)) throw RefusedException(Refusal.NOT_OUR_FILE)
                    val file = File(dir, name)
                    file.parentFile?.mkdirs()
                    file.outputStream().use {
                        zip.copyTo(it) // checks the CRC at the end of the entry
                        it.fd.sync()
                    }
                    missing -= name
                }
                if (missing.isNotEmpty()) throw RefusedException(Refusal.DAMAGED)
                JSONObject(File(dir, PREFERENCES).readText())
                checkDatabase(File(dir, DATABASE))
                return origin
            } catch (e: JSONException) {
                throw RefusedException(Refusal.DAMAGED, e)
            } catch (e: ZipException) {
                throw RefusedException(Refusal.DAMAGED, e)
            } catch (e: EOFException) {
                throw RefusedException(Refusal.DAMAGED, e)
            }
        }
    }

    @Throws(RefusedException::class)
    private fun checkDatabase(file: File) {
        if (!file.exists()) return
        val isSound = try {
            open(file, SQLiteDatabase.OPEN_READONLY).use { database ->
                database.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }
            }
        } catch (_: SQLiteException) {
            false
        }
        if (!isSound) throw RefusedException(Refusal.DAMAGED)
    }

    private fun defaultPreferencesName(context: Context) = context.packageName + "_preferences"

    /** Every preference with its type: {name: {key: [type, value]}}. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun readPreferences(context: Context): JSONObject {
        val result = JSONObject()
        val files = File(context.dataDir, "shared_prefs").listFiles { file -> file.extension == "xml" }.orEmpty()
        for (name in files.map { it.nameWithoutExtension }.sorted()) {
            if (name in KEPT_PREFERENCES || KEPT_PREFERENCES_PREFIXES.any(name::startsWith)) continue
            val values = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                if (key.startsWith(ACCOUNT_KEY_PREFIX)) continue
                val typed = when (value) {
                    is Boolean -> JSONArray().put("boolean").put(value)
                    is Int -> JSONArray().put("int").put(value)
                    is Long -> JSONArray().put("long").put(value)
                    is Float -> JSONArray().put("float").put(value.toString())
                    is String -> JSONArray().put("string").put(value)
                    is Set<*> -> JSONArray().put("set").put(JSONArray(value))
                    else -> continue
                }
                values.put(key, typed)
            }
            result.put(if (name == defaultPreferencesName(context)) DEFAULT_PREFERENCES else name, values)
        }
        return result
    }

    @Throws(IOException::class, JSONException::class)
    private fun writePreferences(context: Context, preferences: JSONObject) {
        for (name in preferences.keys()) {
            val values = preferences.getJSONObject(name)
            val file = if (name == DEFAULT_PREFERENCES) defaultPreferencesName(context) else name
            val editor = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear()
            for (key in values.keys()) {
                val typed = values.getJSONArray(key)
                when (typed.getString(0)) {
                    "boolean" -> editor.putBoolean(key, typed.getBoolean(1))
                    "int" -> editor.putInt(key, typed.getInt(1))
                    "long" -> editor.putLong(key, typed.getLong(1))
                    "float" -> editor.putFloat(key, typed.getString(1).toFloat())
                    "string" -> editor.putString(key, typed.getString(1))
                    "set" -> editor.putStringSet(key, typed.getJSONArray(1).let { List(it.length(), it::getString) }.toSet())
                }
            }
            // Now, not later: the staged copy is deleted next.
            if (!editor.commit()) throw IOException("Can't write the preferences $name")
        }
    }
}

package app.organicmaps.timetables

import android.content.Context
import app.organicmaps.sdk.util.concurrency.ThreadPool
import app.organicmaps.sdk.util.log.Logger
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Where timetable files come from: the app package now, a download per map region when there is a host for it. */
interface TimetableSource {
  /** Names of the files it has, such as "es.sctt", each with a version that changes with the content. */
  fun list(): Map<String, String>

  fun open(name: String): InputStream
}

/** Files packaged with the app in assets/timetables. None are packaged by default: see tools/python/timetables. */
class PackagedTimetables(private val context: Context) : TimetableSource {
  override fun list(): Map<String, String> {
    val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
    return context.assets.list(FOLDER).orEmpty().filter { it.endsWith(TimetableFiles.EXTENSION) }
        .associateWith { version }
  }

  override fun open(name: String): InputStream = context.assets.open("$FOLDER/$name")

  private companion object {
    const val FOLDER = "timetables"
  }
}

/** The folder routing::TimetableStore reads. The core notices new files by itself at the next route. */
class TimetableFiles(private val folder: File) {
  /**
   * Copies what is new in [source]. A file is replaced in one step, so the core never sees half of one and keeps
   * reading the old one while it has it open. A file the source had before and has no more is removed. Whatever
   * fails leaves the old file and is tried again next time.
   */
  @Synchronized
  fun update(source: TimetableSource): Int {
    var updated = 0
    val offered = source.list()
    for (versionFile in folder.listFiles { file -> file.name.endsWith(VERSION) }.orEmpty()) {
      val name = versionFile.name.removeSuffix(VERSION)
      if (name in offered) continue
      val file = File(folder, name)
      if (!file.exists() || file.delete()) versionFile.delete()
    }
    for ((name, version) in offered) {
      if (name != File(name).name || !name.endsWith(EXTENSION)) continue
      val file = File(folder, name)
      val versionFile = File(folder, "$name$VERSION")
      if (file.exists() && versionFile.exists() && versionFile.readText() == version) continue
      val part = File(folder, "$name.part")
      try {
        folder.mkdirs()
        source.open(name).use { input -> part.outputStream().use { input.copyTo(it) } }
        if (!part.renameTo(file)) throw IOException("Can't replace $name")
        versionFile.writeText(version)
        ++updated
      } catch (e: IOException) {
        Logger.w(TAG, "The timetable $name is not updated", e)
        part.delete()
      }
    }
    return updated
  }

  companion object {
    const val EXTENSION = ".sctt"
    private const val VERSION = ".version"
    private const val TAG = "TimetableFiles"

    /** At the start of the app, on a background thread. */
    @JvmStatic
    fun updateInBackground(context: Context) {
      val app = context.applicationContext
      ThreadPool.getStorage().execute {
        try {
          TimetableFiles(File(app.filesDir, "timetables")).update(PackagedTimetables(app))
        } catch (e: Exception) {
          Logger.e(TAG, "Can't update the timetables", e)  // Routes work without them.
        }
      }
    }
  }
}

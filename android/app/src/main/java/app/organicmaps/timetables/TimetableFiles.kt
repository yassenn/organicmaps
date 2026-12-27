package app.organicmaps.timetables

import android.content.Context
import app.organicmaps.sdk.util.log.Logger
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

/** Where timetable files come from: the app package now, a download per map region when there is a host for it. */
interface TimetableSource {
  /** The version changes with the content. The size is the one of the whole, unpacked file. */
  data class Info(val version: String, val size: Long)

  /** The files it has by name, such as "es.sctt". */
  fun list(): Map<String, Info>

  fun open(name: String): InputStream
}

/** Files packaged with the app in assets/timetables, compressed. See the build property timetablesDir. */
class PackagedTimetables(private val context: Context) : TimetableSource {
  override fun list(): Map<String, TimetableSource.Info> =
      context.assets.list(FOLDER).orEmpty().filter { it.endsWith(TimetableFiles.EXTENSION) }.associateWith { name ->
        // Written by the task packTimetables: hash and size.
        val (hash, size) = open(name + TimetableFiles.VERSION).bufferedReader().use { it.readText() }.trim().split(" ")
        TimetableSource.Info(hash, size.toLong())
      }

  override fun open(name: String): InputStream = context.assets.open("$FOLDER/$name")

  private companion object {
    const val FOLDER = "timetables"
  }
}

/** The folder routing::TimetableStore reads. The core notices new files by itself at the next route. */
class TimetableFiles(private val folder: File, private val freeBytes: () -> Long = { folder.usableSpace }) {
  /**
   * Copies what is new in [source]. A file is replaced in one step, so the core never sees half of one and keeps
   * reading the old one while it has it open. A file the source had before and has no more is removed. Whatever
   * fails leaves the old file and is tried again next time.
   */
  @Synchronized
  fun update(source: TimetableSource): Int {
    var updated = 0
    val offered = source.list()
    // Left when the app was stopped while it unpacked.
    folder.listFiles { file -> file.name.endsWith(PART) }.orEmpty().forEach { it.delete() }
    for (versionFile in folder.listFiles { file -> file.name.endsWith(VERSION) }.orEmpty()) {
      val name = versionFile.name.removeSuffix(VERSION)
      if (name in offered) continue
      val file = File(folder, name)
      if (!file.exists() || file.delete()) versionFile.delete()
    }
    for ((name, info) in offered) {
      if (name != File(name).name || !name.endsWith(EXTENSION)) continue
      val file = File(folder, name)
      val versionFile = File(folder, "$name$VERSION")
      if (file.exists() && versionFile.exists() && versionFile.readText() == info.version) continue
      val part = File(folder, "$name$PART")
      try {
        folder.mkdirs()
        if (freeBytes() < info.size + SPARE_BYTES) throw IOException("Not enough free space")
        source.open(name).use { input ->
          part.outputStream().use { output ->
            input.copyTo(output, 1 shl 16)
            output.fd.sync()  // The file must be whole before it gets its name, even if the power goes.
          }
        }
        if (part.length() != info.size) throw IOException("${part.length()} bytes instead of ${info.size}")
        if (!part.renameTo(file)) throw IOException("Can't replace $name")
        versionFile.writeText(info.version)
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
    const val VERSION = ".version"
    private const val PART = ".part"
    /** Never fills the phone up to the last byte. */
    private const val SPARE_BYTES = 50L shl 20
    private const val TAG = "TimetableFiles"

    /** At the start of the app. On a thread of its own, since the first time may take some seconds. */
    @JvmStatic
    fun updateInBackground(context: Context) {
      val app = context.applicationContext
      thread(name = "timetables", priority = Thread.MIN_PRIORITY) {
        try {
          TimetableFiles(File(app.filesDir, "timetables")).update(PackagedTimetables(app))
        } catch (e: Exception) {
          Logger.e(TAG, "Can't update the timetables", e)  // Routes work without them.
        }
      }
    }
  }
}

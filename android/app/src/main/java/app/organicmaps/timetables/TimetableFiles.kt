package app.organicmaps.timetables

import android.content.Context
import app.organicmaps.sdk.util.log.Logger
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Files that come with the app. Newer ones are downloaded, see [TimetableUpdater]. */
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

/** The start of a timetable file, see tools/python/timetables/ttformat.py. [built] is a time in UTC seconds. */
internal data class TimetableHeader(val region: String, val built: Long, val fileSize: Long) {
  val builtDay get() = Math.floorDiv(built, 86_400L)

  companion object {
    /** The layout this app reads, the same as kVersion in libs/timetable/timetable.cpp. */
    const val FORMAT = 1
    private const val SIZE = 64
    private const val MAGIC = "SCARTTB1"

    /** null for anything else than a timetable of this layout. */
    fun read(input: InputStream): TimetableHeader? {
      val bytes = ByteArray(SIZE)
      try {
        DataInputStream(input).readFully(bytes)
      } catch (_: EOFException) {
        return null
      }
      val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      if (String(bytes, 0, 8, Charsets.ISO_8859_1) != MAGIC || data.getInt(8) != FORMAT) return null
      val region = String(bytes, 40, 8, Charsets.ISO_8859_1).trimEnd('\u0000')
      return TimetableHeader(region, data.getLong(48), data.getLong(16))
    }

    /** null also for a file that is not whole. */
    fun read(file: File): TimetableHeader? = try {
      file.inputStream().use { read(it) }?.takeIf { it.fileSize == file.length() }
    } catch (_: IOException) {
      null
    }
  }
}

/** The folder routing::TimetableStore reads. The core notices new files by itself at the next route. */
class TimetableFiles(private val folder: File, private val freeBytes: () -> Long = { folder.usableSpace }) {
  /**
   * Copies what is new in [source]. A file is replaced in one step, so the core never sees half of one and keeps
   * reading the old one while it has it open. A file the source had before and has no more is removed. Whatever
   * fails leaves the old file and is tried again next time. A newer file from the internet stays.
   */
  fun update(source: TimetableSource): Int = synchronized(LOCK) {
    var updated = 0
    val offered = source.list()
    // Left when the app was stopped while it unpacked.
    folder.listFiles { file -> file.name.endsWith(PART) }.orEmpty().forEach { it.delete() }
    for (versionFile in folder.listFiles { file -> file.name.endsWith(VERSION) }.orEmpty()) {
      val name = versionFile.name.removeSuffix(VERSION)
      if (name in offered || (isDownloaded(name) && TimetableHeader.read(File(folder, name)) != null)) continue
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
        val current = TimetableHeader.read(file)
        if (current != null) {
          val packed = source.open(name).use { TimetableHeader.read(it) }
          // At the same time it is mostly the same file, and the day of the list is worth keeping.
          val isKept = packed != null &&
              (packed.built < current.built || (packed.built == current.built && isDownloaded(name)))
          if (isKept) continue
        }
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
    updated
  }

  /** The regions with a file that this app can read, and the day (since 1970) each file was made. */
  fun getMadeDays(): Map<String, Long> =
      folder.listFiles { file -> file.name.endsWith(EXTENSION) }.orEmpty().mapNotNull { file ->
        val header = TimetableHeader.read(file) ?: return@mapNotNull null
        // The list on the server may name a later day than the file, which was built the evening before.
        val listed = readVersion(file.name).split(" ").takeIf { it.size == 2 && it[0] == DOWNLOADED }?.get(1)
        file.name.removeSuffix(EXTENSION) to maxOf(header.builtDay, listed?.toLongOrNull() ?: 0)
      }.toMap()

  /** All regions with a file, even one that this app can not read. */
  fun getRegions(): Set<String> =
      folder.list().orEmpty().filter { it.endsWith(EXTENSION) }.map { it.removeSuffix(EXTENSION) }.toSet()

  fun getFile(region: String) = File(folder, "$region$EXTENSION")

  /** Where a download is written to. Only one runs at a time, see [TimetableUpdater]. */
  internal fun getDownload(region: String) = File(folder, "$region$EXTENSION$DOWNLOAD")

  internal fun removeDownloads() {
    folder.listFiles { file -> file.name.endsWith(DOWNLOAD) }.orEmpty().forEach { it.delete() }
  }

  internal fun hasSpaceFor(size: Long): Boolean {
    folder.mkdirs()
    return freeBytes() >= size + SPARE_BYTES
  }

  /** Puts a checked download into use, unless the app has unpacked a newer file meanwhile. */
  internal fun install(region: String, madeDay: Long, isReadable: (File) -> Boolean): Boolean = synchronized(LOCK) {
    val file = getFile(region)
    if ((getMadeDays()[region] ?: -1) >= madeDay && isReadable(file)) return false
    if (!getDownload(region).renameTo(file)) throw IOException("Can't replace ${file.name}")
    File(folder, "${file.name}$VERSION").writeText("$DOWNLOADED $madeDay")
    true
  }

  /** Whether the file of the app package is exactly this one. */
  internal fun isPacked(region: String, sha256: String) = readVersion("$region$EXTENSION").startsWith("$sha256 ")

  private fun isDownloaded(name: String) = readVersion(name).startsWith("$DOWNLOADED ")

  private fun readVersion(name: String): String = try {
    File(folder, "$name$VERSION").readText()
  } catch (_: IOException) {
    ""
  }

  companion object {
    const val EXTENSION = ".sctt"
    const val VERSION = ".version"
    private const val PART = ".part"
    private const val DOWNLOAD = ".download"
    private const val DOWNLOADED = "downloaded"
    /** For all objects of this class: they share the folder. */
    private val LOCK = Any()
    /** Never fills the phone up to the last byte. */
    private const val SPARE_BYTES = 50L shl 20
    private const val TAG = "TimetableFiles"

    fun of(context: Context) = TimetableFiles(File(context.filesDir, "timetables"))

    /** At the start of the app. On a thread of its own, since the first time may take some seconds. */
    @JvmStatic
    fun updateInBackground(context: Context) {
      val app = context.applicationContext
      thread(name = "timetables", priority = Thread.MIN_PRIORITY) {
        try {
          of(app).update(PackagedTimetables(app))
          TimetableUpdates.onAppStart(app)
        } catch (e: Exception) {
          Logger.e(TAG, "Can't update the timetables", e)  // Routes work without them.
        }
      }
    }
  }
}

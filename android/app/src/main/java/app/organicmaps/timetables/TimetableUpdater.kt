package app.organicmaps.timetables

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import kotlin.concurrent.withLock
import org.json.JSONException
import org.json.JSONObject

/** The published files. Throws [IOException] when it can't be reached. */
fun interface TimetableServer {
  /** null when there is no such file. */
  fun open(name: String): InputStream?
}

/** Plain GET requests that say nothing about the user, the phone or the app. */
class HttpTimetableServer(private val address: String = ADDRESS, private val scheme: String = "https") :
    TimetableServer {
  override fun open(name: String): InputStream? {
    val connection = URL("$address$name").openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 15_000
      connection.readTimeout = 30_000
      // The default one names the model of the phone.
      connection.setRequestProperty("User-Agent", "Mozilla/5.0")
      connection.setRequestProperty("Accept-Encoding", "identity")
      val code = connection.responseCode
      // Redirects are followed, but never from https to another scheme.
      if (connection.url.protocol != scheme) throw IOException("Not $scheme")
      if (code == HttpURLConnection.HTTP_NOT_FOUND) {
        connection.disconnect()
        return null
      }
      if (code != HttpURLConnection.HTTP_OK) throw IOException("Answer $code")
      return object : FilterInputStream(connection.inputStream) {
        // Without disconnect(), close() would read the rest of a file that is not wanted any more.
        override fun close() = connection.disconnect()
      }
    } catch (e: Exception) {
      connection.disconnect()
      throw if (e is IOException) e else IOException(e)
    }
  }

  private companion object {
    const val ADDRESS = "https://github.com/yassenn/organicmaps/releases/download/timetables/"
  }
}

/** A file in the list on the server. [madeDay] counts from 1970. */
data class ListedTimetable(
    val region: String,
    val madeDay: Long,
    val name: String,
    val size: Long,
    val sha256: String,
    val packedSize: Long,
    val packedSha256: String,
)

/** Finds newer timetables on the server and puts them into use after all checks. Blocks: not for the ui thread. */
class TimetableUpdater(
    private val files: TimetableFiles,
    private val server: TimetableServer,
    /** The day until which most of a file is valid, null when the map engine can't read it. */
    private val validUntil: (File) -> Long?,
    /** The regions that come with the app. Others are only updated when they are on the phone already. */
    private val packedRegions: Set<String> = setOf(),
) {
  /** The file is not what the list says. Another try would get the same one. */
  class BadFileException(message: String) : IOException(message)

  class NoSpaceException : IOException("Not enough free space")

  /** The connection costs money now. */
  class NotFreeException : IOException("Not a free connection")

  class CancelledException : IOException("Cancelled")

  data class Found(val newer: List<ListedTimetable>, val needsNewerApp: Boolean = false)

  /** Whether it is time to look for newer timetables: they come about once a month. */
  fun isDue(today: Long): Boolean {
    val days = files.getMadeDays()
    return getRegions().any { region ->
      val made = days[region] ?: return@any true
      val end = validUntil(files.getFile(region))
      today - made >= MAX_AGE_DAYS || end == null || end - today <= NEAR_END_DAYS
    }
  }

  /** A new region in the list is not for this phone, so that the downloads do not grow unnoticed. */
  private fun getRegions() = packedRegions + files.getRegions()

  fun check(): Found {
    val text = server.open(LIST)?.use { String(readAll(it, MAX_LIST_BYTES), Charsets.UTF_8) } ?: return Found(listOf())
    val list = parse(text) ?: return Found(listOf(), needsNewerApp = true)
    val regions = getRegions()
    return Found(list.filter { it.region in regions && isNewer(it) })
  }

  private fun isNewer(file: ListedTimetable): Boolean {
    val made = files.getMadeDays()[file.region] ?: return true
    return (file.madeDay > made && !files.isPacked(file.region, file.sha256)) || !isReadable(files.getFile(file.region))
  }

  private fun isReadable(file: File) = validUntil(file) != null

  /**
   * Downloads one file and puts it into use, unless that has happened while this call waited for another download.
   * [onBytes] gets the downloaded bytes so far.
   */
  fun download(file: ListedTimetable, isCancelled: () -> Boolean, isFree: () -> Boolean = { true },
               onBytes: (Long) -> Unit = {}) {
    DOWNLOAD_LOCK.withLock {
      if (!isNewer(file)) return
      if (isCancelled()) throw CancelledException()
      if (!isFree()) throw NotFreeException()
      files.removeDownloads()
      if (!files.hasSpaceFor(file.size)) throw NoSpaceException()
      val target = files.getDownload(file.region)
      try {
        val input = server.open(file.name) ?: throw IOException("${file.name} is gone")
        input.use { unpack(it, file, target, isCancelled, isFree, onBytes) }
        val header = TimetableHeader.read(target)
        if (header?.region != file.region || !isReadable(target)) {
          throw BadFileException("${file.name} is not a timetable of ${file.region}")
        }
        val current = files.getFile(file.region)
        if (header.built < (TimetableHeader.read(current)?.built ?: 0) && isReadable(current)) {
          throw BadFileException("${file.name} is older than the list says")
        }
        files.install(file.region, file.madeDay, ::isReadable)
      } finally {
        target.delete()
      }
    }
  }

  private fun unpack(input: InputStream, file: ListedTimetable, target: File, isCancelled: () -> Boolean,
                     isFree: () -> Boolean, onBytes: (Long) -> Unit) {
    val packed = CheckedInput(input, file.packedSize, isCancelled, isFree, onBytes)
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    try {
      val unpacked = GZIPInputStream(packed, BUFFER)
      target.outputStream().use { output ->
        val buffer = ByteArray(BUFFER)
        while (true) {
          val count = unpacked.read(buffer)
          if (count < 0) break
          size += count
          if (size > file.size) throw BadFileException("${file.name} is larger than it should be")
          digest.update(buffer, 0, count)
          output.write(buffer, 0, count)
        }
        output.fd.sync()  // The file must be whole before it gets its name, even if the power goes.
      }
      while (packed.read(ByteArray(BUFFER)) >= 0) Unit
    } catch (e: ZipException) {
      throw BadFileException("${file.name} is damaged: ${e.message}")
    }
    if (packed.count < file.packedSize) throw IOException("${file.name} is cut off")
    if (packed.sha256() != file.packedSha256 || size != file.size || digest.hex() != file.sha256) {
      throw BadFileException("${file.name} is not the one of the list")
    }
  }

  /** Counts and hashes what goes through. */
  private class CheckedInput(input: InputStream, private val limit: Long, private val isCancelled: () -> Boolean,
                             private val isFree: () -> Boolean, private val onBytes: (Long) -> Unit) :
      FilterInputStream(input) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var nextFreeCheck = FREE_CHECK_BYTES
    var count = 0L
      private set

    override fun read(): Int {
      val one = ByteArray(1)
      return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (isCancelled()) throw CancelledException()
      // A VPN can carry a download on over mobile data.
      if (count >= nextFreeCheck) {
        if (!isFree()) throw NotFreeException()
        nextFreeCheck = count + FREE_CHECK_BYTES
      }
      val size = super.read(b, off, len)
      if (size <= 0) return size
      count += size
      if (count > limit) throw BadFileException("More bytes than the list says")
      digest.update(b, off, size)
      onBytes(count)
      return size
    }

    fun sha256() = digest.hex()
  }

  companion object {
    private const val LIST = "timetables.json"
    private const val MAX_LIST_BYTES = 256 shl 10
    private const val MAX_FILES = 100
    private const val MAX_PACKED_BYTES = 100L shl 20
    private const val MAX_BYTES = 300L shl 20
    private const val BUFFER = 1 shl 16
    private const val FREE_CHECK_BYTES = 256L shl 10
    private const val MAX_AGE_DAYS = 28
    private const val NEAR_END_DAYS = 14
    private val REGION = Regex("[a-z]{2,8}")
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val DOWNLOAD_LOCK = ReentrantLock()

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    /** What an app that was stopped has left. Does nothing while a download runs. */
    fun removeLeftovers(files: TimetableFiles) {
      if (!DOWNLOAD_LOCK.tryLock()) return
      try {
        files.removeDownloads()
      } finally {
        DOWNLOAD_LOCK.unlock()
      }
    }

    private fun readAll(input: InputStream, limit: Int): ByteArray {
      val bytes = ByteArray(limit + 1)
      var size = 0
      while (size < bytes.size) {
        val count = input.read(bytes, size, bytes.size - size)
        if (count < 0) return bytes.copyOf(size)
        size += count
      }
      throw BadFileException("The list is too long")
    }

    /** The files of the list that look right, null when the list is for another version of the app. */
    internal fun parse(text: String): List<ListedTimetable>? {
      try {
        val list = JSONObject(text)
        if (list.getInt("format") != TimetableHeader.FORMAT) return null
        val array = list.getJSONArray("files")
        return (0 until minOf(array.length(), MAX_FILES)).mapNotNull { parseFile(array.getJSONObject(it)) }
            .distinctBy { it.region }
      } catch (e: JSONException) {
        throw BadFileException("The list can't be read: ${e.message}")
      }
    }

    private fun parseFile(file: JSONObject): ListedTimetable? {
      val region = file.getString("region")
      val name = file.getString("name")
      val made = try {
        LocalDate.parse(file.getString("made")).toEpochDay()
      } catch (_: DateTimeParseException) {
        return null
      }
      val result = ListedTimetable(region, made, name, file.getLong("size"), file.getString("sha256"),
          file.getLong("packed_size"), file.getString("packed_sha256"))
      val isRight = REGION.matches(region) && Regex("$region-[0-9]{8}\\.sctt\\.gz").matches(name) &&
          SHA256.matches(result.sha256) && SHA256.matches(result.packedSha256) && result.size in 1..MAX_BYTES &&
          result.packedSize in 1..MAX_PACKED_BYTES
      return result.takeIf { isRight }
    }
  }
}

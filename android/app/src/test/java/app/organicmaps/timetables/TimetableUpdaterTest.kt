package app.organicmaps.timetables

import android.app.Application
import app.organicmaps.timetables.TimetableUpdates.Step
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimetableUpdaterTest {
  @get:Rule val temporary = TemporaryFolder()

  /** Answers as GitHub does, on this computer. A body is announced with its whole length even when it is cut. */
  private class FakeServer : AutoCloseable {
    val answers = HashMap<String, ByteArray>()
    val cutAfter = HashMap<String, Int>()
    val requests = CopyOnWriteArrayList<String>()
    private val socket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    val address = "http://127.0.0.1:${socket.localPort}/"

    init {
      thread(isDaemon = true) {
        while (!socket.isClosed) {
          try {
            socket.accept().use { client ->
              val lines = client.getInputStream().bufferedReader(Charsets.ISO_8859_1).let { reader ->
                generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
              }
              if (lines.isEmpty()) return@use
              requests += lines.joinToString("\n")
              val path = lines[0].split(" ")[1].removePrefix("/")
              val out = client.getOutputStream()
              val moved = path.removePrefix("moved/")
              val body = answers[moved]
              when {
                body == null -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                moved == path ->
                    out.write("HTTP/1.1 302 Found\r\nLocation: ${address}moved/$path\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                else -> {
                  out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                  out.write(body, 0, cutAfter[moved] ?: body.size)
                }
              }
              out.flush()
            }
          } catch (_: IOException) {}
        }
      }
    }

    override fun close() = socket.close()
  }

  private val server = FakeServer()
  private lateinit var folder: File
  private lateinit var files: TimetableFiles

  @Before
  fun setUp() {
    folder = File(temporary.root, "timetables")
    files = TimetableFiles(folder)
  }

  @After fun tearDown() = server.close()

  private fun day(date: String) = LocalDate.parse(date).toEpochDay()

  private fun timetable(region: String, built: String, extra: Int = 5000, format: Int = 1): ByteArray {
    val data = ByteBuffer.allocate(64 + extra).order(ByteOrder.LITTLE_ENDIAN)
    data.put("SCARTTB1".toByteArray()).putInt(format).putInt(64).putLong(64L + extra)
    data.position(40)
    data.put(region.toByteArray())
    data.putLong(48, day(built) * 86400 + 6 * 3600)
    for (i in 64 until 64 + extra) data.put(i, (i * i % 251).toByte())
    return data.array()
  }

  private fun pack(data: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(data) } }
      .toByteArray()

  private fun sha(data: ByteArray) =
      MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

  private fun entry(region: String, made: String, data: ByteArray, change: Map<String, Any> = mapOf()): String {
    val packed = pack(data)
    val name = "$region-${made.replace("-", "")}.sctt.gz"
    server.answers[name] = packed
    val fields = mapOf<String, Any>("region" to region, "made" to made, "name" to name, "size" to data.size,
        "sha256" to sha(data), "packed_size" to packed.size, "packed_sha256" to sha(packed), "trips" to 5) + change
    return fields.entries.joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + if (v is String) "\"$v\"" else "$v" }
  }

  private fun publish(vararg entries: String, format: Int = 1) {
    server.answers["timetables.json"] = "{\"format\":$format,\"files\":[${entries.joinToString(",")}]}".toByteArray()
  }

  /** Puts a file into the folder as the app does with a packed one. */
  private fun unpack(region: String, data: ByteArray) = files.update(packed(region, data))

  private fun packed(region: String, data: ByteArray) = object : TimetableSource {
    override fun list() = mapOf("$region.sctt" to TimetableSource.Info(sha(data), data.size.toLong()))
    override fun open(name: String): InputStream = ByteArrayInputStream(data)
  }

  private fun updater(valid: (File) -> Long? = { if (it.exists()) day("2027-06-01") else null }) =
      TimetableUpdater(files, HttpTimetableServer(server.address, "http"), valid, setOf("es"))

  private fun update(updater: TimetableUpdater = updater(), isFree: Boolean = true) =
      TimetableUpdates.update(updater, { isFree }) {}

  private fun installed(region: String = "es") = files.getFile(region).readBytes()

  private fun assertNoLeftovers() = assertTrue(folder.list().orEmpty().none { "download" in it || "part" in it })

  @Test
  fun `a newer file is downloaded and used`() {
    val new = timetable("es", "2027-02-01")
    unpack("es", timetable("es", "2027-01-01"))
    publish(entry("es", "2027-02-01", new))
    val percents = mutableListOf<Int>()
    val state = TimetableUpdates.update(updater(), { true }) { percents += it.percent }
    assertEquals(Step.UPDATED, state.step)
    assertEquals(100, percents.last())
    assertArrayEquals(new, installed())
    assertEquals(mapOf("es" to day("2027-02-01")), files.getMadeDays())
    assertNoLeftovers()
    // The second time there is nothing to do.
    assertEquals(Step.UP_TO_DATE, update().step)
    assertEquals(1, server.requests.count { "GET /es" in it })
  }

  @Test
  fun `an older or equal file is not downloaded`() {
    val data = timetable("es", "2027-01-05")
    unpack("es", data)
    for (made in listOf("2027-01-01", "2027-01-05")) {
      publish(entry("es", made, timetable("es", made)))
      assertEquals(Step.UP_TO_DATE, update().step)
    }
    assertArrayEquals(data, installed())
    assertTrue(server.requests.none { "/es-" in it })
  }

  @Test
  fun `a file built the evening before it was listed is downloaded once`() {
    unpack("es", timetable("es", "2027-01-01"))
    publish(entry("es", "2027-02-02", timetable("es", "2027-02-01")))
    assertEquals(Step.UPDATED, update().step)
    assertEquals(Step.UP_TO_DATE, update().step)
  }

  @Test
  fun `the packed file is not downloaded again`() {
    val data = timetable("es", "2027-02-01")
    unpack("es", data)
    // The same file, listed the day after.
    publish(entry("es", "2027-02-02", data))
    assertEquals(Step.UP_TO_DATE, update().step)
    // Another one of the same time is kept at the next start of the app.
    val other = timetable("es", "2027-02-01", extra = 6000)
    publish(entry("es", "2027-02-02", other))
    assertEquals(Step.UPDATED, update().step)
    assertEquals(0, unpack("es", data))
    assertArrayEquals(other, installed())
    assertEquals(Step.UP_TO_DATE, update().step)
  }

  @Test
  fun `an old file with a new date in the list is not used`() {
    val data = timetable("es", "2027-02-01")
    unpack("es", data)
    publish(entry("es", "2027-03-01", timetable("es", "2027-01-01")))
    assertEquals(Step.FAILED, update().step)
    assertArrayEquals(data, installed())
  }

  @Test
  fun `two updates at once download once`() {
    unpack("es", timetable("es", "2027-01-01"))
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    val steps = CopyOnWriteArrayList<Step>()
    // Both know the list before one of them starts.
    val barrier = CyclicBarrier(2)
    (1..2).map {
      thread { steps += TimetableUpdates.update(updater(), object : () -> Boolean {
        private var isFirst = true
        override fun invoke(): Boolean {
          if (isFirst) barrier.await(20, TimeUnit.SECONDS)
          isFirst = false
          return true
        }
      }) {}.step }
    }.forEach { it.join() }
    assertEquals(listOf(Step.UPDATED, Step.UPDATED), steps)
    assertEquals(1, server.requests.count { "GET /es-" in it })
  }

  @Test
  fun `a connection that is not free any more asks for the rest`() {
    unpack("ma", timetable("ma", "2027-01-01"))
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")),
        entry("ma", "2027-02-01", timetable("ma", "2027-02-01")))
    var questions = 0
    val state = TimetableUpdates.update(updater(), { ++questions <= 2 }) {}
    assertEquals(Step.ASK, state.step)
    assertEquals(server.answers.getValue("ma-20270201.sctt.gz").size.toLong(), state.bytes)
    assertEquals(mapOf("es" to day("2027-02-01"), "ma" to day("2027-01-01")), files.getMadeDays())
  }

  @Test
  fun `a download stops when the connection is not free any more`() {
    val old = timetable("es", "2027-01-01")
    unpack("es", old)
    val new = timetable("es", "2027-02-01", extra = 2 shl 20)
    Random(1).nextBytes(new, 64, new.size)  // Can't be packed.
    publish(entry("es", "2027-02-01", new))
    val size = server.answers.getValue("es-20270201.sctt.gz").size.toLong()
    var isFree = true
    val percents = mutableListOf<Int>()
    val state = TimetableUpdates.update(updater(), { isFree }) {
      percents += it.percent
      if (it.percent >= 30) isFree = false
    }
    assertEquals(TimetableUpdates.State(Step.ASK, bytes = size), state)
    assertTrue("$percents", percents.last() in 30..60)
    assertArrayEquals(old, installed())
    assertNoLeftovers()
    // By itself: it is free before the download and not during it.
    var questions = 0
    assertTrue("Try again later", updateByItself { ++questions == 1 })
    assertEquals(2, questions)
    assertArrayEquals(old, installed())
    assertNoLeftovers()
    assertEquals(Step.UPDATED, update().step)
    assertArrayEquals(new, installed())
  }

  @Test
  fun `the question has the size of all that yes downloads`() {
    unpack("ma", timetable("ma", "2027-01-01"))
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01"), mapOf("sha256" to "0".repeat(64))),
        entry("ma", "2027-02-01", timetable("ma", "2027-02-01")))
    var questions = 0
    val state = TimetableUpdates.update(updater(), { ++questions <= 2 }) {}
    assertEquals(Step.ASK, state.step)
    // The first file was not right, "yes" gets it again.
    assertEquals(updater().check().newer.sumOf { it.packedSize }, state.bytes)
    assertEquals(server.answers.filterKeys { it.endsWith(".gz") }.values.sumOf { it.size.toLong() }, state.bytes)
  }

  @Test
  fun `only regions of this phone are updated`() {
    unpack("ma", timetable("ma", "2027-01-01"))
    publish(entry("fr", "2027-02-01", timetable("fr", "2027-02-01")),
        entry("es", "2027-02-01", timetable("es", "2027-02-01")),
        entry("ma", "2027-02-01", timetable("ma", "2027-02-01")))
    // es comes with the app, ma is on the phone, fr is new.
    assertEquals(listOf("es", "ma"), updater().check().newer.map { it.region })
  }

  @Test
  fun `another layout needs a newer app`() {
    val old = timetable("es", "2027-01-01")
    unpack("es", old)
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")), format = 2)
    assertEquals(Step.NEEDS_NEWER_APP, update().step)
    // Also when only the file itself has it.
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01", format = 2)))
    assertEquals(Step.FAILED, update().step)
    assertArrayEquals(old, installed())
    assertNoLeftovers()
  }

  @Test
  fun `a file that is not the listed one is not used`() {
    val old = timetable("es", "2027-01-01")
    val new = timetable("es", "2027-02-01")
    unpack("es", old)
    val packed = pack(new)
    for (change in listOf<Map<String, Any>>(
        mapOf("sha256" to "0".repeat(64)),
        mapOf("packed_sha256" to "0".repeat(64)),
        mapOf("size" to new.size - 1),  // Larger than listed.
        mapOf("size" to new.size + 1),
        mapOf("packed_size" to packed.size - 1),
    )) {
      publish(entry("es", "2027-02-01", new, change))
      assertEquals("$change", Step.FAILED, update().step)
      assertArrayEquals(old, installed())
      assertNoLeftovers()
    }
    // Not packed at all, a timetable of another region, and one that the map engine can't read.
    publish(entry("es", "2027-02-01", new))
    server.answers["es-20270201.sctt.gz"] = ByteArray(packed.size) { 1 }
    assertEquals(Step.FAILED, update().step)
    publish(entry("es", "2027-02-01", timetable("ma", "2027-02-01")))
    assertEquals(Step.FAILED, update().step)
    publish(entry("es", "2027-02-01", new))
    val reader = updater { file -> if (file.name == "es.sctt") day("2027-06-01") else null }
    assertEquals(Step.FAILED, update(reader).step)
    assertArrayEquals(old, installed())
    assertNoLeftovers()
  }

  @Test
  fun `a cut-off download keeps the old file and can be done again`() {
    val old = timetable("es", "2027-01-01")
    val new = timetable("es", "2027-02-01")
    unpack("es", old)
    publish(entry("es", "2027-02-01", new))
    for (length in listOf(0, 5, pack(new).size / 2, pack(new).size - 1)) {
      server.cutAfter["es-20270201.sctt.gz"] = length
      assertEquals("$length", Step.NO_CONNECTION, update().step)
      assertArrayEquals(old, installed())
      assertNoLeftovers()
    }
    server.cutAfter.clear()
    assertEquals(Step.UPDATED, update().step)
  }

  @Test
  fun `nothing published yet is no error`() {
    assertEquals(Step.UP_TO_DATE, update().step)
    assertFalse(updateByItself())
  }

  @Test
  fun `no connection and a broken list`() {
    server.answers["timetables.json"] = "<html>".toByteArray()
    assertEquals(Step.FAILED, update().step)
    server.answers["timetables.json"] = ByteArray(300 shl 10) { ' '.code.toByte() }
    assertEquals(Step.FAILED, update().step)
    server.close()
    assertEquals(Step.NO_CONNECTION, update().step)
    assertTrue("Try again later", updateByItself())
  }

  @Test
  fun `bad names and sizes are not accepted`() {
    val data = timetable("es", "2027-02-01")
    for (change in listOf<Map<String, Any>>(
        mapOf("region" to "../es"),
        mapOf("region" to "ES"),
        mapOf("name" to "../es-20270201.sctt.gz"),
        mapOf("name" to "https://x.example/es-20270201.sctt.gz"),
        mapOf("name" to "ma-20270201.sctt.gz"),
        mapOf("made" to "tomorrow"),
        mapOf("sha256" to "abc"),
        mapOf("size" to (1L shl 40)),
        mapOf("size" to -1),
        mapOf("packed_size" to (1L shl 40)),
    )) {
      publish(entry("es", "2027-02-01", data, change))
      assertTrue("$change", updater().check().newer.isEmpty())
    }
  }

  @Test
  fun `without space nothing is downloaded`() {
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    files = TimetableFiles(folder) { 1000 }
    assertEquals(Step.NO_SPACE, update().step)
    assertTrue(server.requests.none { "/es-" in it })
  }

  @Test
  fun `a stopped download leaves nothing`() {
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    val file = updater().check().newer.single()
    assertThrows(TimetableUpdater.CancelledException::class.java) { updater().download(file, { true }) }
    assertNoLeftovers()
    // An app that was killed can't clean up, its next start does.
    folder.mkdirs()
    File(folder, "es.sctt.download").writeText("half")
    TimetableUpdater.removeLeftovers(files)
    assertNoLeftovers()
  }

  @Test
  fun `mobile data asks first and says how much`() {
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    val state = update(isFree = false)
    assertEquals(Step.ASK, state.step)
    assertEquals(server.answers.getValue("es-20270201.sctt.gz").size.toLong(), state.bytes)
    assertTrue(server.requests.none { "/es-" in it })
  }

  @Test
  fun `an app update brings only newer files`() {
    val downloaded = timetable("es", "2027-02-01")
    unpack("es", timetable("es", "2027-01-01"))
    publish(entry("es", "2027-02-01", downloaded))
    update()
    // The next start, an app update with older data, and one without any.
    assertEquals(0, unpack("es", timetable("es", "2027-01-01")))
    assertEquals(0, unpack("es", timetable("es", "2027-01-20")))
    unpack("ma", timetable("ma", "2027-01-20"))
    assertArrayEquals(downloaded, installed())
    // Newer data wins and is the packed one from then on.
    val packed = timetable("es", "2027-03-01")
    assertEquals(1, unpack("es", packed))
    assertArrayEquals(packed, installed())
    assertEquals(mapOf("es" to day("2027-03-01")), files.getMadeDays().filterKeys { it == "es" })
    assertEquals(0, unpack("es", packed))
  }

  @Test
  fun `a download of a layout this app can't read makes way`() {
    folder.mkdirs()
    File(folder, "es.sctt").writeBytes(timetable("es", "2027-05-01", format = 2))
    File(folder, "es.sctt.version").writeText("downloaded ${day("2027-05-01")}")
    val packed = timetable("es", "2027-03-01")
    assertEquals(1, unpack("es", packed))
    assertArrayEquals(packed, installed())
  }

  @Test
  fun `who reads the old file can go on`() {
    val old = timetable("es", "2027-01-01")
    unpack("es", old)
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    files.getFile("es").inputStream().use { reader ->
      val start = ByteArray(1000).also { reader.read(it) }
      assertEquals(Step.UPDATED, update().step)
      assertArrayEquals(old, start + reader.readBytes())
    }
  }

  private fun updateByItself(today: String = "2027-02-01", updater: TimetableUpdater = updater(),
                             isFree: () -> Boolean = { true }) =
      TimetableUpdates.updateByItself(RuntimeEnvironment.getApplication(), updater, day(today), isFree) { false }

  @Test
  fun `by itself it asks only when it is time`() {
    unpack("es", timetable("es", "2027-01-01"))
    assertFalse(updater().isDue(day("2027-01-28")))
    assertTrue(updater().isDue(day("2027-01-29")))
    val ending = updater { day("2027-01-20") }
    assertFalse(ending.isDue(day("2027-01-05")))
    assertTrue(ending.isDue(day("2027-01-06")))
    assertTrue(ending.isDue(day("2027-01-25")))
    updateByItself("2027-01-15")
    assertTrue(server.requests.isEmpty())
    val new = timetable("es", "2027-01-30")
    publish(entry("es", "2027-01-30", new))
    assertFalse(updateByItself())
    assertArrayEquals(new, installed())
  }

  @Test
  fun `by itself it does not download the same bad file each week`() {
    unpack("es", timetable("es", "2027-01-01"))
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01"), mapOf("sha256" to "0".repeat(64))))
    repeat(3) { assertFalse(updateByItself()) }
    assertEquals(1, server.requests.count { "GET /es-" in it })
  }

  @Test
  fun `requests say nothing about the user`() {
    publish(entry("es", "2027-02-01", timetable("es", "2027-02-01")))
    update()
    val names = server.requests.flatMap { it.lines().drop(1) }.map { it.substringBefore(":").lowercase() }.toSet()
    assertTrue("$names", setOf("user-agent", "accept-encoding", "host", "connection", "accept").containsAll(names))
    assertTrue(server.requests.all { "User-Agent: Mozilla/5.0\n" in "$it\n" && "?" !in it.lines()[0] })
  }

  @Test
  fun `only https in the app`() {
    publish()
    assertThrows(IOException::class.java) { HttpTimetableServer(server.address).open("timetables.json") }
  }

  @Test
  fun `the layout is the one of the map engine and the tool`() {
    val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "libs/timetable").exists() }
    val format = TimetableHeader.FORMAT
    assertTrue("kVersion = $format;" in File(root, "libs/timetable/timetable.cpp").readText())
    assertTrue("\nVERSION = $format\n" in File(root, "tools/python/timetables/ttformat.py").readText())
    assertNull(TimetableHeader.read(ByteArrayInputStream(ByteArray(10))))
  }

  @Test
  fun `the row in the settings has a text for each step`() {
    val context = RuntimeEnvironment.getApplication()
    val days = listOf(day("2027-01-05"), day("2027-02-01"))
    val texts = Step.entries.map { TimetableUpdates.getText(context, TimetableUpdates.State(it, 40, 5, days)) }
    assertEquals("ASK and IDLE only show the dates", Step.entries.size - 1, texts.toSet().size)
    assertTrue("$texts", texts.all { "Jan 5, 2027 – Feb 1, 2027" in it })
    assertTrue(TimetableUpdates.getText(context, TimetableUpdates.State(Step.IDLE, madeDays = listOf())).isNotEmpty())
    // Nothing wrong is said before the dates are known.
    assertEquals("", TimetableUpdates.getText(context, TimetableUpdates.State(Step.IDLE)))
  }
}

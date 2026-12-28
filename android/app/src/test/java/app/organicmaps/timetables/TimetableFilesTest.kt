package app.organicmaps.timetables

import android.app.Application
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Resources
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimetableFilesTest {
  @get:Rule val temporary = TemporaryFolder()

  private class Source(val files: Map<String, String>, val version: String, val isBroken: Boolean = false) :
      TimetableSource {
    override fun list() = files.mapValues { TimetableSource.Info(version, it.value.length.toLong()) }

    override fun open(name: String): InputStream {
      val content = files.getValue(name).byteInputStream()
      if (!isBroken) return content
      return object : InputStream() {
        override fun read() = content.read().also { if (it < 0) throw IOException("Lost connection") }
      }
    }
  }

  @Test
  fun `only new versions are copied`() {
    val folder = File(temporary.root, "timetables")
    val files = TimetableFiles(folder)
    assertEquals(1, files.update(Source(mapOf("es.sctt" to "one"), "1")))
    assertEquals(0, files.update(Source(mapOf("es.sctt" to "other"), "1")))
    assertEquals("one", File(folder, "es.sctt").readText())
    assertEquals(1, files.update(Source(mapOf("es.sctt" to "two"), "2")))
    assertEquals("two", File(folder, "es.sctt").readText())
  }

  @Test
  fun `a broken copy keeps the old file and is tried again`() {
    val folder = File(temporary.root, "timetables")
    val files = TimetableFiles(folder)
    files.update(Source(mapOf("es.sctt" to "one"), "1"))
    assertEquals(0, files.update(Source(mapOf("es.sctt" to "two"), "2", isBroken = true)))
    assertEquals("one", File(folder, "es.sctt").readText())
    assertFalse(File(folder, "es.sctt.part").exists())
    assertEquals(1, files.update(Source(mapOf("es.sctt" to "two"), "2")))
  }

  @Test
  fun `a file that is offered no more is removed, others stay`() {
    val folder = File(temporary.root, "timetables")
    val files = TimetableFiles(folder)
    files.update(Source(mapOf("es.sctt" to "one", "ma.sctt" to "two"), "1"))
    File(folder, "own.sctt").writeText("copied by hand")
    files.update(Source(mapOf("ma.sctt" to "two"), "1"))
    assertEquals(setOf("ma.sctt", "ma.sctt.version", "own.sctt"), folder.list().orEmpty().toSet())
  }

  @Test
  fun `an interrupted unpack is done again`() {
    val folder = File(temporary.root, "timetables").apply { mkdirs() }
    // The app was killed while it unpacked, or right before it noted the version.
    File(folder, "es.sctt.part").writeText("on")
    File(folder, "ma.sctt").writeText("tw")
    val files = TimetableFiles(folder)
    assertEquals(2, files.update(Source(mapOf("es.sctt" to "one", "ma.sctt" to "two"), "1")))
    assertEquals("one", File(folder, "es.sctt").readText())
    assertEquals("two", File(folder, "ma.sctt").readText())
    assertFalse(File(folder, "es.sctt.part").exists())
    // A shorter file than announced is not taken either.
    val short = object : TimetableSource {
      override fun list() = mapOf("es.sctt" to TimetableSource.Info("2", 100))
      override fun open(name: String) = "cut".byteInputStream()
    }
    assertEquals(0, files.update(short))
    assertEquals("one", File(folder, "es.sctt").readText())
  }

  @Test
  fun `without space the old file stays`() {
    val folder = File(temporary.root, "timetables")
    TimetableFiles(folder).update(Source(mapOf("es.sctt" to "one"), "1"))
    val source = Source(mapOf("es.sctt" to "two"), "2")
    assertEquals(0, TimetableFiles(folder) { 1L shl 20 }.update(source))
    assertEquals("one", File(folder, "es.sctt").readText())
    assertEquals(1, TimetableFiles(folder) { 1L shl 30 }.update(source))
  }

  @Test
  fun `a file of 38 MB is unpacked with little memory`() {
    val folder = File(temporary.root, "timetables")
    val size = 38 shl 20
    val source = object : TimetableSource {
      override fun list() = mapOf("es.sctt" to TimetableSource.Info("1", size.toLong()))
      override fun open(name: String) = object : InputStream() {
        var left = size
        override fun read() = if (left-- > 0) 7 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
          assertTrue("$len", len <= 1 shl 16)
          if (left <= 0) return -1
          return minOf(len, left).also { left -= it }
        }
      }
    }
    assertEquals(1, TimetableFiles(folder).update(source))
    assertEquals(size.toLong(), File(folder, "es.sctt").length())
  }

  @Test
  fun `nothing is written outside the folder`() {
    val folder = File(temporary.root, "timetables")
    assertEquals(0, TimetableFiles(folder).update(Source(mapOf("../es.sctt" to "x", "es.txt" to "x"), "1")))
    assertTrue(temporary.root.list().orEmpty().isEmpty())
  }

  @Test
  fun `an app without packaged timetables is fine`() {
    // The assets of Android itself hold nothing of the app, whether or not this build packs timetables.
    val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
      override fun getAssets(): AssetManager = Resources.getSystem().assets
    }
    val source = PackagedTimetables(context)
    assertTrue(source.list().isEmpty())
    val folder = File(temporary.root, "timetables")
    assertEquals(0, TimetableFiles(folder).update(source))
    assertFalse(folder.exists())
    // What a former version of the app had packed goes away.
    TimetableFiles(folder).update(Source(mapOf("es.sctt" to "one"), "1"))
    assertEquals(0, TimetableFiles(folder).update(source))
    assertTrue(folder.list().orEmpty().isEmpty())
  }
}

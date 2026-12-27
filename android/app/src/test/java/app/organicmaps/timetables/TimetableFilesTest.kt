package app.organicmaps.timetables

import android.app.Application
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
    override fun list() = files.mapValues { version }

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
  fun `nothing is written outside the folder`() {
    val folder = File(temporary.root, "timetables")
    assertEquals(0, TimetableFiles(folder).update(Source(mapOf("../es.sctt" to "x", "es.txt" to "x"), "1")))
    assertTrue(temporary.root.list().orEmpty().isEmpty())
  }

  @Test
  fun `an app without packaged timetables is fine`() {
    assertTrue(PackagedTimetables(RuntimeEnvironment.getApplication()).list().isEmpty())
  }
}

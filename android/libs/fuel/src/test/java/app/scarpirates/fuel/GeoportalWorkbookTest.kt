package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * The spreadsheet reader against hand-built files of the same shape as the Geoportal download:
 * OLE2 container, BIFF8 workbook, shared strings (some split over CONTINUE records), LABELSST cells.
 * The real 7.9 MB file is too large to keep in the repository; the reader was also run on it
 * (README).
 */
class GeoportalWorkbookTest {
  private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
  private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
  private fun record(id: Int, body: ByteArray) = le16(id) + le16(body.size) + body

  private fun narrow(s: String) = le16(s.length) + byteArrayOf(0) + s.toByteArray(Charsets.ISO_8859_1)
  private fun wide(s: String) = le16(s.length) + byteArrayOf(1) + s.toByteArray(Charsets.UTF_16LE)
  private fun cell(row: Int, col: Int, index: Int) = record(0x00FD, le16(row) + le16(col) + le16(0) + le32(index))

  /** Strings: 0 "Provincia", 1 "Latitud", 2 "Álava" (wide), 3 a string split over a CONTINUE, 4 rich text. */
  private fun workbook(): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(record(0x0809, ByteArray(16))) // BOF globals
    val split = "CALLE MAYOR, 12"
    val head = split.substring(0, 6)
    val tail = split.substring(6)
    val rich = le16(4) + byteArrayOf(0x08) + le16(1) + "BOLD".toByteArray(Charsets.ISO_8859_1) + ByteArray(4)
    val sst = le32(5) + le32(5) + narrow("Provincia") + narrow("Latitud") + wide("Álava") +
      le16(split.length) + byteArrayOf(0) + head.toByteArray(Charsets.ISO_8859_1)
    out.write(record(0x00FC, sst))
    // The continuation starts with its own flag byte and switches to 16-bit text.
    out.write(record(0x003C, byteArrayOf(1) + tail.toByteArray(Charsets.UTF_16LE) + rich))
    out.write(record(0x000A, ByteArray(0))) // EOF globals
    out.write(record(0x0809, ByteArray(16))) // BOF sheet 1
    out.write(cell(0, 0, 0))
    out.write(cell(0, 1, 1))
    out.write(cell(2, 0, 2))
    out.write(cell(2, 1, 3))
    out.write(cell(2, 3, 4))
    out.write(cell(3, 0, 99)) // string index out of range: ignored
    out.write(record(0x000A, ByteArray(0))) // EOF sheet 1
    out.write(record(0x0809, ByteArray(16))) // a second sheet must not overwrite the first
    out.write(cell(0, 0, 1))
    out.write(record(0x000A, ByteArray(0)))
    return out.toByteArray()
  }

  private fun assertRows(rows: List<List<String?>>) {
    assertEquals(listOf("Provincia", "Latitud"), rows[0])
    assertEquals(emptyList<String?>(), rows[1])
    assertEquals("Álava", rows[2][0])
    assertEquals("CALLE MAYOR, 12", rows[2][1])
    assertNull(rows[2][2])
    assertEquals("BOLD", rows[2][3])
    assertEquals(3, rows.size)
  }

  @Test
  fun workbookStream() = assertRows(GeoportalWorkbook.readWorkbookStream(workbook()))

  /** Minimal OLE2 file: 512-byte sectors, one FAT sector, one directory sector, optional mini stream. */
  private fun ole2(stream: ByteArray, mini: Boolean): ByteArray {
    val sector = 512
    fun pad(b: ByteArray, to: Int) = b + ByteArray((to - b.size % to) % to)
    val fat = IntArray(sector / 4) { -1 }
    val sectors = ArrayList<ByteArray>()
    fun addChain(data: ByteArray): Int {
      val padded = pad(data, sector)
      val first = sectors.size
      val count = padded.size / sector
      for (i in 0 until count) {
        sectors.add(padded.copyOfRange(i * sector, (i + 1) * sector))
        fat[first + i] = if (i == count - 1) -2 else first + i + 1
      }
      return first
    }
    // Sector 0: FAT, sector 1: directory.
    sectors.add(ByteArray(sector))
    sectors.add(ByteArray(sector))
    fat[0] = -3
    fat[1] = -2
    var rootStart = -2
    var rootSize = 0
    var miniFatStart = -2
    val streamStart: Int
    if (mini) {
      val miniData = pad(stream, 64)
      val miniFat = IntArray(sector / 4) { -1 }
      val count = miniData.size / 64
      for (i in 0 until count) miniFat[i] = if (i == count - 1) -2 else i + 1
      rootStart = addChain(miniData)
      rootSize = miniData.size
      miniFatStart = addChain(miniFat.flatMap { le32(it).asList() }.toByteArray())
      streamStart = 0
    } else {
      streamStart = addChain(stream)
    }
    fun entry(name: String, type: Int, start: Int, size: Int): ByteArray {
      val e = ByteArray(128)
      val n = name.toByteArray(Charsets.UTF_16LE)
      n.copyInto(e)
      le16(n.size + 2).copyInto(e, 64)
      e[66] = type.toByte()
      le32(start).copyInto(e, 116)
      le32(size).copyInto(e, 120)
      return e
    }
    val dir = entry("Root Entry", 5, rootStart, rootSize) + entry("Other", 2, -2, 0) +
      entry("Workbook", 2, streamStart, stream.size)
    sectors[1] = pad(dir, sector)
    sectors[0] = fat.flatMap { le32(it).asList() }.toByteArray()

    val header = ByteArray(sector)
    byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
      .copyInto(header)
    le16(9).copyInto(header, 30)
    le16(6).copyInto(header, 32)
    le32(1).copyInto(header, 44) // FAT sectors
    le32(1).copyInto(header, 48) // first directory sector
    le32(4096).copyInto(header, 56) // mini stream cutoff
    le32(miniFatStart).copyInto(header, 60)
    le32(-2).copyInto(header, 68) // no DIFAT sectors
    for (i in 0 until 109) le32(if (i == 0) 0 else -1).copyInto(header, 76 + 4 * i)
    val out = ByteArrayOutputStream()
    out.write(header)
    sectors.forEach { out.write(it) }
    return out.toByteArray()
  }

  @Test
  fun smallStreamInTheMiniStream() = assertRows(GeoportalWorkbook.readRows(ole2(workbook(), mini = true)))

  @Test
  fun largeStreamInRegularSectors() {
    // Pad the workbook past the 4096-byte cutoff with a record the reader skips.
    val big = workbook().let { it.copyOfRange(0, 20) + record(0x1234, ByteArray(5000)) + it.copyOfRange(20, it.size) }
    assertRows(GeoportalWorkbook.readRows(ole2(big, mini = false)))
  }

  @Test
  fun rowsFeedTheParser() {
    val rows = GeoportalWorkbook.readRows(ole2(workbook(), mini = true))
    // Header found, the one data row has no usable position: rejected, not a crash.
    val feed = SpainFeeds.parseGeoportalRows(rows)
    assertEquals(0, feed.stations.size)
    assertEquals(1, feed.rejected)
  }

  @Test
  fun damagedFilesFailCleanly() {
    val good = ole2(workbook(), mini = true)
    val cases = listOf(
      ByteArray(0),
      ByteArray(600),
      "<html>not found</html>".toByteArray(),
      good.copyOfRange(0, 700),
      good.copyOf().also { it[48] = 0x7F }, // directory sector far outside the file
      good.copyOf().also { for (i in 512 until 1024) it[i] = 0 }, // FAT of zeros: a chain that loops on sector 0
    )
    for ((n, bytes) in cases.withIndex()) {
      try {
        GeoportalWorkbook.readRows(bytes)
        fail("case $n should not be readable")
      } catch (_: FeedException) {
      }
    }
    try {
      GeoportalWorkbook.readWorkbookStream(workbook().copyOfRange(0, 60))
      fail("truncated workbook should fail")
    } catch (_: FeedException) {
    }
  }
}

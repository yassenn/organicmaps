package app.scarpirates.fuel

import java.nio.charset.StandardCharsets

/**
 * A small reader for the one old binary spreadsheet this app needs: the Geoportal Gasolineras
 * price file (`preciosEESS_es.xls`). It is an OLE2 compound file holding a BIFF8 `Workbook`
 * stream with a single sheet whose cells are all shared strings.
 *
 * Only what that file uses is read: the shared string table (SST and its CONTINUE records) and
 * LABELSST cells of the first sheet. Everything else is skipped. Malformed input ends in a
 * [FeedException], never in an endless loop or an out-of-range read.
 */
object GeoportalWorkbook {
  private const val RECORD_BOF = 0x0809
  private const val RECORD_EOF = 0x000A
  private const val RECORD_SST = 0x00FC
  private const val RECORD_CONTINUE = 0x003C
  private const val RECORD_LABELSST = 0x00FD
  private const val MAX_COLUMNS = 256

  /** Rows of the first sheet of an `.xls` file; cells that are not text are null. */
  @JvmStatic
  fun readRows(xls: ByteArray): List<List<String?>> {
    val stream = Ole2.readStream(xls, "Workbook") ?: Ole2.readStream(xls, "Book")
      ?: throw FeedException("No workbook stream in the file")
    return readWorkbookStream(stream)
  }

  /** Rows of the first sheet of a bare BIFF8 workbook stream. */
  @JvmStatic
  fun readWorkbookStream(stream: ByteArray): List<List<String?>> {
    try {
      return readRecords(stream)
    } catch (e: IndexOutOfBoundsException) {
      throw FeedException("Truncated workbook: ${e.message}")
    } catch (e: NegativeArraySizeException) {
      throw FeedException("Damaged workbook")
    }
  }

  private fun readRecords(b: ByteArray): List<List<String?>> {
    var strings: List<String> = emptyList()
    val rows = ArrayList<Array<String?>?>()
    var position = 0
    var substream = 0 // 1 = workbook globals, 2 = first sheet
    while (position + 4 <= b.size) {
      val id = u16(b, position)
      val length = u16(b, position + 2)
      val body = position + 4
      if (body + length > b.size) throw FeedException("Truncated workbook record")
      var next = body + length
      when (id) {
        RECORD_BOF -> substream++
        RECORD_EOF -> if (substream >= 2) return finish(rows)
        RECORD_SST -> {
          val segments = ArrayList<IntArray>()
          segments.add(intArrayOf(body, length))
          while (next + 4 <= b.size && u16(b, next) == RECORD_CONTINUE) {
            val continued = u16(b, next + 2)
            if (next + 4 + continued > b.size) throw FeedException("Truncated string table")
            segments.add(intArrayOf(next + 4, continued))
            next += 4 + continued
          }
          strings = readSharedStrings(b, segments)
        }
        RECORD_LABELSST -> if (substream == 2 && length >= 10) {
          val row = u16(b, body)
          val column = u16(b, body + 2)
          val index = u32(b, body + 6)
          if (column < MAX_COLUMNS && index >= 0 && index < strings.size) {
            while (rows.size <= row) rows.add(null)
            var cells = rows[row]
            if (cells == null || cells.size <= column) {
              val grown = arrayOfNulls<String>(Math.max(column + 1, (cells?.size ?: 0) * 2).coerceAtMost(MAX_COLUMNS))
              cells?.copyInto(grown)
              cells = grown
              rows[row] = cells
            }
            cells[column] = strings[index]
          }
        }
      }
      position = next
    }
    return finish(rows)
  }

  private fun finish(rows: List<Array<String?>?>): List<List<String?>> =
    rows.map { it?.asList() ?: emptyList() }

  /**
   * Shared string table. A string may run over into the next CONTINUE record; the continuation
   * then starts with a fresh one-byte flag saying whether the rest is 8-bit or 16-bit text.
   */
  private fun readSharedStrings(b: ByteArray, segments: List<IntArray>): List<String> {
    val cursor = Cursor(b, segments)
    cursor.skip(4) // total number of string uses
    val unique = cursor.u32()
    if (unique < 0 || unique > 5_000_000) throw FeedException("Damaged string table")
    val out = ArrayList<String>(unique)
    val text = StringBuilder()
    for (i in 0 until unique) {
      cursor.alignToRecordStart()
      var chars = cursor.u16()
      val flags = cursor.u8()
      val richRuns = if (flags and 0x08 != 0) cursor.u16() else 0
      val extra = if (flags and 0x04 != 0) cursor.u32() else 0
      var wide = flags and 0x01 != 0
      text.setLength(0)
      while (chars > 0) {
        if (cursor.atRecordEnd()) {
          cursor.nextRecord()
          wide = cursor.u8() and 0x01 != 0
        }
        val width = if (wide) 2 else 1
        val take = Math.min(chars, cursor.remainingInRecord() / width)
        if (take == 0) throw FeedException("Damaged string table")
        text.append(String(b, cursor.offset(), take * width, if (wide) StandardCharsets.UTF_16LE else StandardCharsets.ISO_8859_1))
        cursor.skipInRecord(take * width)
        chars -= take
      }
      cursor.skip(4L * richRuns + extra)
      out.add(text.toString())
    }
    return out
  }

  /** Reads across the SST record and its CONTINUE records. */
  private class Cursor(private val b: ByteArray, private val segments: List<IntArray>) {
    private var segment = 0
    private var at = 0

    fun atRecordEnd(): Boolean = at >= segments[segment][1]
    fun remainingInRecord(): Int = segments[segment][1] - at
    fun offset(): Int = segments[segment][0] + at

    fun nextRecord() {
      segment++
      at = 0
      if (segment >= segments.size) throw FeedException("String table ends early")
    }

    /** A new string never starts in the last bytes of a record: it starts the next one. */
    fun alignToRecordStart() {
      if (atRecordEnd()) nextRecord()
    }

    fun skipInRecord(count: Int) {
      at += count
    }

    /** Skips bytes that may run over record ends (formatting runs, phonetic data). */
    fun skip(count: Long) {
      var left = count
      if (left < 0) throw FeedException("Damaged string table")
      while (left > 0) {
        if (atRecordEnd()) nextRecord()
        val step = Math.min(left, remainingInRecord().toLong()).toInt()
        at += step
        left -= step
      }
    }

    fun u8(): Int {
      if (atRecordEnd()) nextRecord()
      val value = b[offset()].toInt() and 0xFF
      at++
      return value
    }

    fun u16(): Int = u8() or (u8() shl 8)

    fun u32(): Int = u16() or (u16() shl 16)
  }

  internal fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

  internal fun u32(b: ByteArray, at: Int): Int = u16(b, at) or (u16(b, at + 2) shl 16)
}

/** Just enough of the OLE2 compound file format to pull one named stream out of the root. */
object Ole2 {
  private val MAGIC = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
  private const val END_OF_CHAIN = -2 // 0xFFFFFFFE
  private const val FREE = -1 // 0xFFFFFFFF
  private const val HEADER_DIFAT = 109
  private const val ENTRY_SIZE = 128
  private const val TYPE_STREAM = 2
  private const val TYPE_ROOT = 5

  /** The stream called [name], or null when the file has none. */
  @JvmStatic
  fun readStream(file: ByteArray, name: String): ByteArray? {
    try {
      return read(file, name)
    } catch (e: IndexOutOfBoundsException) {
      throw FeedException("Truncated compound file: ${e.message}")
    } catch (e: NegativeArraySizeException) {
      throw FeedException("Damaged compound file")
    }
  }

  private fun read(f: ByteArray, name: String): ByteArray? {
    if (f.size < 512 || !MAGIC.indices.all { f[it] == MAGIC[it] }) throw FeedException("Not an .xls file")
    val sectorShift = GeoportalWorkbook.u16(f, 30)
    val miniShift = GeoportalWorkbook.u16(f, 32)
    if (sectorShift !in 9..12 || miniShift !in 4..8) throw FeedException("Unsupported compound file")
    val sectorSize = 1 shl sectorShift
    val fatSectors = GeoportalWorkbook.u32(f, 44)
    val firstDirectory = GeoportalWorkbook.u32(f, 48)
    val miniCutoff = GeoportalWorkbook.u32(f, 56)
    val firstMiniFat = GeoportalWorkbook.u32(f, 60)
    var nextDifat = GeoportalWorkbook.u32(f, 68)
    val maxSectors = f.size / sectorSize + 1
    if (fatSectors < 0 || fatSectors > maxSectors) throw FeedException("Damaged compound file")

    fun sectorOffset(sector: Int): Int {
      if (sector < 0 || sector >= maxSectors) throw FeedException("Damaged compound file")
      return (sector + 1) shl sectorShift
    }

    // Sector numbers of the FAT itself: 109 in the header, the rest in DIFAT sectors.
    val fatLocations = ArrayList<Int>(fatSectors)
    var i = 0
    while (i < HEADER_DIFAT && fatLocations.size < fatSectors) {
      fatLocations.add(GeoportalWorkbook.u32(f, 76 + 4 * i))
      i++
    }
    var guard = 0
    while (fatLocations.size < fatSectors && nextDifat != END_OF_CHAIN && nextDifat != FREE) {
      if (++guard > maxSectors) throw FeedException("Damaged compound file")
      val base = sectorOffset(nextDifat)
      val perSector = sectorSize / 4 - 1
      var k = 0
      while (k < perSector && fatLocations.size < fatSectors) {
        fatLocations.add(GeoportalWorkbook.u32(f, base + 4 * k))
        k++
      }
      nextDifat = GeoportalWorkbook.u32(f, base + 4 * perSector)
    }
    val perFatSector = sectorSize / 4
    val fat = IntArray(fatLocations.size * perFatSector)
    for ((n, location) in fatLocations.withIndex()) {
      val base = sectorOffset(location)
      for (k in 0 until perFatSector) fat[n * perFatSector + k] = GeoportalWorkbook.u32(f, base + 4 * k)
    }

    fun chain(first: Int, table: IntArray): List<Int> {
      val sectors = ArrayList<Int>()
      var sector = first
      while (sector != END_OF_CHAIN && sector != FREE) {
        if (sector < 0 || sector >= table.size || sectors.size > table.size) throw FeedException("Damaged compound file")
        sectors.add(sector)
        sector = table[sector]
      }
      return sectors
    }

    fun readRegular(first: Int, size: Long): ByteArray {
      val sectors = chain(first, fat)
      val wanted = if (size < 0) sectors.size.toLong() * sectorSize else size
      if (wanted > sectors.size.toLong() * sectorSize || wanted > Int.MAX_VALUE) throw FeedException("Damaged compound file")
      val out = ByteArray(wanted.toInt())
      var done = 0
      for (sector in sectors) {
        if (done >= out.size) break
        val step = Math.min(sectorSize, out.size - done)
        System.arraycopy(f, sectorOffset(sector), out, done, step)
        done += step
      }
      return out
    }

    val directory = readRegular(firstDirectory, -1)
    var rootStart = END_OF_CHAIN
    var rootSize = 0L
    var foundStart = END_OF_CHAIN
    var foundSize = -1L
    var entry = 0
    while (entry + ENTRY_SIZE <= directory.size) {
      val type = directory[entry + 66].toInt()
      val nameBytes = GeoportalWorkbook.u16(directory, entry + 64)
      val start = GeoportalWorkbook.u32(directory, entry + 116)
      val size = GeoportalWorkbook.u32(directory, entry + 120).toLong() and 0xFFFFFFFFL
      if (type == TYPE_ROOT) {
        rootStart = start
        rootSize = size
      } else if (type == TYPE_STREAM && nameBytes in 2..64 && foundSize < 0) {
        val entryName = String(directory, entry, nameBytes - 2, StandardCharsets.UTF_16LE)
        if (entryName.equals(name, ignoreCase = true)) {
          foundStart = start
          foundSize = size
        }
      }
      entry += ENTRY_SIZE
    }
    if (foundSize < 0) return null
    if (foundSize >= miniCutoff) return readRegular(foundStart, foundSize)

    // Small streams live in the mini stream, which is itself a regular stream owned by the root.
    val miniStream = readRegular(rootStart, rootSize)
    val miniFatBytes = readRegular(firstMiniFat, -1)
    val miniFat = IntArray(miniFatBytes.size / 4) { GeoportalWorkbook.u32(miniFatBytes, 4 * it) }
    val miniSize = 1 shl miniShift
    val out = ByteArray(foundSize.toInt())
    var done = 0
    for (sector in chain(foundStart, miniFat)) {
      if (done >= out.size) break
      val step = Math.min(miniSize, out.size - done)
      System.arraycopy(miniStream, sector shl miniShift, out, done, step)
      done += step
    }
    if (done < out.size) throw FeedException("Damaged compound file")
    return out
  }
}

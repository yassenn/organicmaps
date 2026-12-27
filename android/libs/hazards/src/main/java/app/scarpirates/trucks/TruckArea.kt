package app.scarpirates.trucks

import kotlin.math.floor

/** In the order of hazard-service's truck/tags.py. */
enum class LimitKind { HEIGHT, WEIGHT, AXLE, LENGTH, WIDTH, BAN, UNSUITABLE, UNKNOWN_HEIGHT, UNSIGNED_HEIGHT }

/** What a road says about trucks. [value]: centimetres, 10 kg, or for a ban the weight it starts above (0 = every truck). */
data class TruckLimit(
  val kind: LimitKind,
  val value: Int,
  /** 0 both ways, 1 along the line, 2 against it. */
  val direction: Int = 0,
  val atCertainTimes: Boolean = false,
  /** Trucks with a destination there may pass. */
  val exceptDestination: Boolean = false,
) {
  val isBridgeWithoutHeight: Boolean get() = kind == LimitKind.UNKNOWN_HEIGHT || kind == LimitKind.UNSIGNED_HEIGHT

  /** Lower is stricter for every kind. */
  fun isAtLeastAsStrictAs(other: TruckLimit) = kind == other.kind && value <= other.value &&
    (!atCertainTimes || other.atCertainTimes) && (!exceptDestination || other.exceptDestination)
}

/** A stretch of road. [points]: latitude, longitude, ... in 1e-5 degrees. [spot]: 0..255 along it, or -1 for all of it. */
class TruckStretch(val limits: List<TruckLimit>, val roadNumbers: String, val spot: Int, val points: IntArray)

/**
 * Reads the files hazard-service's truck/pack.py writes (the format is described there), one per
 * 1 x 1 degree area.
 */
object TruckArea {
  const val UNITS = 100_000

  /** "N40W004": the area's south-west corner. */
  fun name(lat: Double, lon: Double): String {
    val y = floor(lat).toInt()
    val x = floor(lon).toInt()
    val ns = if (y >= 0) 'N' else 'S'
    val ew = if (x >= 0) 'E' else 'W'
    return "$ns${Math.abs(y).toString().padStart(2, '0')}$ew${Math.abs(x).toString().padStart(3, '0')}"
  }

  /**
   * The stretches [keep] wants; it gets the points and how many numbers of them count (the array is
   * reused). Throws [IllegalArgumentException] when the file is damaged.
   */
  fun read(data: ByteArray, keep: (IntArray, Int) -> Boolean = { _, _ -> true }): List<TruckStretch> = try {
    Reader(data).read(keep)
  } catch (e: IndexOutOfBoundsException) {
    throw IllegalArgumentException("damaged truck file", e)
  }

  private class Reader(private val data: ByteArray) {
    private var at = 0

    private fun byte(): Int = data[at++].toInt() and 0xff

    private fun number(): Int {
      var n = 0
      var shift = 0
      while (true) {
        val b = byte()
        n = n or ((b and 0x7f) shl shift)
        if (b < 0x80) return n
        shift += 7
        require(shift < 35) { "damaged truck file" }
      }
    }

    private fun signed(): Int = number().let { (it ushr 1) xor -(it and 1) }

    /** How many things follow; each takes a byte at least. */
    private fun count(): Int = number().also { require(it in 0..data.size - at) { "damaged truck file" } }

    fun read(keep: (IntArray, Int) -> Boolean): List<TruckStretch> {
      require(data.size > 4 && String(data, 0, 4, Charsets.US_ASCII) == "TRK1") { "not a truck file" }
      at = 4
      val kinds = LimitKind.entries
      val sets = List(count()) {
        // A kind from a newer file is skipped, not guessed.
        List(count()) {
          val kind = kinds.getOrNull(byte())
          val flags = byte()
          val value = number()
          kind?.let { TruckLimit(it, value, flags and 3, flags and 4 != 0, flags and 8 != 0) }
        }.filterNotNull()
      }
      val roadNumbers = List(count()) {
        val size = count()
        at += size
        String(data, at - size, size, Charsets.UTF_8)
      }
      val out = ArrayList<TruckStretch>()
      var points = IntArray(256)
      var lastLat = 0
      var lastLon = 0
      repeat(count()) {
        val limits = sets[number()]
        val flags = byte()
        val road = if (flags and 16 != 0) roadNumbers[number()] else ""
        val spot = if (flags and 32 != 0) byte() else -1
        val size = 2 * count()
        require(size >= 4) { "damaged truck file" }
        if (size > points.size) points = IntArray(size)
        var lat = lastLat
        var lon = lastLon
        for (i in 0 until size step 2) {
          lat += signed()
          lon += signed()
          points[i] = lat
          points[i + 1] = lon
        }
        lastLat = points[0]
        lastLon = points[1]
        if (limits.isNotEmpty() && keep(points, size)) out.add(TruckStretch(limits, road, spot, points.copyOf(size)))
      }
      return out
    }
  }
}

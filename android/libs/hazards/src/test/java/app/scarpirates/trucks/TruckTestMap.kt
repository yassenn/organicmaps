package app.scarpirates.trucks

import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Roads in metres east and north of 40.2, -3.8, written the way hazard-service's truck/pack.py does. */
internal object TruckTestMap {
  const val LAT = 40.2
  const val LON = -3.8
  private const val PER_LAT = 111_320.0
  private val perLon = PER_LAT * Math.cos(Math.toRadians(LAT))

  fun lat(y: Double) = LAT + y / PER_LAT
  fun lon(x: Double) = LON + x / perLon

  /** (x, y), ... as [lat, lon, ...]. */
  fun route(vararg p: Pair<Number, Number>): DoubleArray =
    p.flatMap { (x, y) -> listOf(lat(y.toDouble()), lon(x.toDouble())) }.toDoubleArray()

  fun road(limits: List<TruckLimit>, vararg p: Pair<Number, Number>, number: String = "", spot: Int = -1) =
    TruckStretch(limits, number, spot, route(*p).map { (it * TruckArea.UNITS).roundToInt() }.toIntArray())

  fun file(vararg roads: TruckStretch): ByteArray {
    val out = ByteArrayOutputStream()
    fun number(value: Int) {
      var n = value
      while (n ushr 7 != 0) { out.write(n and 127 or 128); n = n ushr 7 }
      out.write(n)
    }
    fun signed(n: Int) = number((n shl 1) xor (n shr 31))
    out.write("TRK1".toByteArray())
    number(roads.size)
    for (r in roads) {
      number(r.limits.size)
      for (l in r.limits) {
        out.write(l.kind.ordinal)
        out.write(l.direction or (if (l.atCertainTimes) 4 else 0) or if (l.exceptDestination) 8 else 0)
        number(l.value)
      }
    }
    number(roads.size)
    for (r in roads) r.roadNumbers.toByteArray().let { number(it.size); out.write(it) }
    number(roads.size)
    var last = 0 to 0
    roads.forEachIndexed { i, r ->
      number(i)
      out.write(1 or 16 or if (r.spot >= 0) 32 else 0)
      number(i)
      if (r.spot >= 0) out.write(r.spot)
      number(r.points.size / 2)
      var at = last
      for (k in r.points.indices step 2) {
        signed(r.points[k] - at.first)
        signed(r.points[k + 1] - at.second)
        at = r.points[k] to r.points[k + 1]
      }
      last = r.points[0] to r.points[1]
    }
    return out.toByteArray()
  }
}

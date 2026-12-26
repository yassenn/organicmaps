package app.scarpirates.fuel

import java.text.Normalizer
import java.util.Locale

/**
 * The 52 Spanish provinces of the price feeds: code, feed name and the box their stations were
 * seen in (README, 2026-11-07). Matching a route against the padded boxes happens on the device,
 * so only province codes are ever sent to the price service.
 */
object SpainProvinces {
  class Province(
    val code: String,
    val name: String,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
  ) {
    fun contains(lat: Double, lon: Double, padDeg: Double): Boolean =
      lat >= minLat - padDeg && lat <= maxLat + padDeg && lon >= minLon - padDeg && lon <= maxLon + padDeg
  }

  /** Pad used when deciding which provinces a position or route touches. */
  const val TOUCH_PAD_DEG = 0.1

  /** Wider pad for checking a row against its own province: boxes are observed extents, not borders. */
  const val OWN_PAD_DEG = 0.25

  /** Atlantic time: one hour behind the rest of Spain. */
  private val CANARY = setOf("35", "38")

  @JvmField
  val ALL: List<Province> = listOf(
    Province("01", "ARABA/ÁLAVA", 42.49, -3.12, 43.15, -2.31),
    Province("02", "ALBACETE", 38.15, -2.75, 39.37, -0.94),
    Province("03", "ALICANTE", 37.86, -1.05, 38.86, 0.19),
    Province("04", "ALMERÍA", 36.71, -3.00, 37.86, -1.66),
    Province("05", "ÁVILA", 40.14, -5.34, 41.13, -4.33),
    Province("06", "BADAJOZ", 38.03, -7.17, 39.36, -5.05),
    Province("07", "BALEARS (ILLES)", 38.71, 1.30, 40.01, 4.27),
    Province("08", "BARCELONA", 41.20, 1.40, 42.25, 2.76),
    Province("09", "BURGOS", 41.57, -4.25, 43.17, -2.70),
    Province("10", "CÁCERES", 39.13, -7.30, 40.38, -5.20),
    Province("11", "CÁDIZ", 36.02, -6.43, 36.93, -5.16),
    Province("12", "CASTELLÓN / CASTELLÓ", 39.74, -0.70, 40.66, 0.48),
    Province("13", "CIUDAD REAL", 38.43, -4.97, 39.46, -2.69),
    Province("14", "CÓRDOBA", 37.23, -5.44, 38.57, -4.10),
    Province("15", "CORUÑA (A)", 42.55, -9.27, 43.73, -7.85),
    Province("16", "CUENCA", 39.33, -3.08, 40.45, -1.27),
    Province("17", "GIRONA", 41.68, 1.92, 42.46, 3.28),
    Province("18", "GRANADA", 36.70, -4.28, 37.98, -2.33),
    Province("19", "GUADALAJARA", 40.30, -3.45, 41.21, -1.68),
    Province("20", "GIPUZKOA", 42.95, -2.54, 43.36, -1.75),
    Province("21", "HUELVA", 37.02, -7.41, 38.14, -6.22),
    Province("22", "HUESCA", 41.41, -0.79, 42.77, 0.56),
    Province("23", "JAÉN", 37.41, -4.26, 38.41, -2.56),
    Province("24", "LEÓN", 42.08, -6.92, 43.01, -4.98),
    Province("25", "LLEIDA", 41.37, 0.39, 42.83, 1.85),
    Province("26", "RIOJA (LA)", 41.98, -3.01, 42.58, -1.73),
    Province("27", "LUGO", 42.47, -7.93, 43.69, -7.02),
    Province("28", "MADRID", 40.02, -4.48, 41.13, -3.11),
    Province("29", "MÁLAGA", 36.33, -5.34, 37.27, -3.88),
    Province("30", "MURCIA", 37.39, -1.97, 38.62, -0.71),
    Province("31", "NAVARRA", 41.93, -2.37, 43.31, -0.94),
    Province("32", "OURENSE", 41.83, -8.25, 42.51, -6.98),
    Province("33", "ASTURIAS", 43.04, -7.15, 43.61, -4.56),
    Province("34", "PALENCIA", 41.79, -4.97, 42.89, -4.08),
    Province("35", "PALMAS (LAS)", 27.75, -15.80, 29.15, -13.46),
    Province("36", "PONTEVEDRA", 41.91, -8.88, 42.79, -7.94),
    Province("37", "SALAMANCA", 40.34, -6.82, 41.24, -5.20),
    Province("38", "SANTA CRUZ DE TENERIFE", 27.71, -18.01, 28.83, -16.21),
    Province("39", "CANTABRIA", 42.81, -4.61, 43.49, -3.15),
    Province("40", "SEGOVIA", 40.71, -4.70, 41.44, -3.38),
    Province("41", "SEVILLA", 36.85, -6.32, 38.09, -4.68),
    Province("42", "SORIA", 41.17, -3.19, 42.03, -1.93),
    Province("43", "TARRAGONA", 40.53, 0.28, 41.54, 1.62),
    Province("44", "TERUEL", 40.06, -1.65, 41.22, 0.21),
    Province("45", "TOLEDO", 39.35, -5.33, 40.24, -2.99),
    Province("46", "VALENCIA / VALÈNCIA", 38.74, -1.44, 40.13, -0.07),
    Province("47", "VALLADOLID", 41.18, -5.33, 42.16, -4.11),
    Province("48", "BIZKAIA", 42.99, -3.36, 43.42, -2.50),
    Province("49", "ZAMORA", 41.17, -6.84, 42.09, -5.32),
    Province("50", "ZARAGOZA", 41.12, -2.12, 42.49, 0.25),
    Province("51", "CEUTA", 35.88, -5.34, 35.89, -5.30),
    Province("52", "MELILLA", 35.27, -2.95, 35.30, -2.93),
  )

  private val byCode: Map<String, Province> = ALL.associateBy { it.code }

  /** Whole normalised names and their long parts ("ARABA", "ALAVA") to the code. */
  private val byName: Map<String, String> = HashMap<String, String>().also { map ->
    for (p in ALL) {
      map[normalise(p.name)] = p.code
      for (part in parts(p.name)) map.putIfAbsent(part, p.code)
    }
  }

  @JvmStatic
  fun byCode(code: String?): Province? = byCode[code]

  /** "7" and "07" both give "07"; anything that is not a known code gives null. */
  @JvmStatic
  fun cleanCode(raw: String?): String? {
    val digits = raw?.trim().orEmpty()
    if (digits.isEmpty() || digits.length > 2 || !digits.all { it.isDigit() }) return null
    val code = digits.padStart(2, '0')
    return if (byCode.containsKey(code)) code else null
  }

  /** Province code for a feed name such as "ALBACETE" or "Valencia/València", or null. */
  @JvmStatic
  fun codeForName(name: String?): String? {
    if (name.isNullOrBlank()) return null
    byName[normalise(name)]?.let { return it }
    for (part in parts(name)) byName[part]?.let { return it }
    return null
  }

  /** Codes of every province whose padded box contains the point. */
  @JvmStatic
  fun codesAt(lat: Double, lon: Double, padDeg: Double = TOUCH_PAD_DEG): List<String> =
    ALL.filter { it.contains(lat, lon, padDeg) }.map { it.code }

  /** True when the point lies in some Spanish province box (padded). */
  @JvmStatic
  fun isInSpain(lat: Double, lon: Double, padDeg: Double = TOUCH_PAD_DEG): Boolean =
    ALL.any { it.contains(lat, lon, padDeg) }

  /** Codes touched by any point of a flat `[lat, lon, ...]` list, in first-touched order. */
  @JvmStatic
  /**
   * Provinces whose prices are wanted: those at the position and along the route ahead.
   * The province boxes are padded, so the ones of Ceuta and Melilla reach into Morocco: a position
   * the offline map places in another country asks for none, and a route from there only for
   * provinces it really enters.
   */
  fun codesFor(lat: Double, lon: Double, region: String?, routeAhead: DoubleArray?): Set<String> {
    val codes = LinkedHashSet<String>()
    val abroad = region != null && !region.startsWith("Spain")
    if (!abroad) codes.addAll(codesAt(lat, lon))
    if (routeAhead != null) codes.addAll(if (abroad) codesAlong(routeAhead, 0.0) else codesAlong(routeAhead))
    return codes
  }

  fun codesAlong(latLons: DoubleArray, padDeg: Double = TOUCH_PAD_DEG): List<String> {
    val found = LinkedHashSet<String>()
    var i = 0
    while (i + 1 < latLons.size) {
      for (p in ALL) if (p.code !in found && p.contains(latLons[i], latLons[i + 1], padDeg)) found.add(p.code)
      i += 2
    }
    return found.toList()
  }

  @JvmStatic
  fun isCanary(code: String?): Boolean = code in CANARY

  /** Upper case, accents removed, everything that is not a letter dropped. */
  internal fun normalise(text: String): String {
    val plain = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    return plain.uppercase(Locale.ROOT).filter { it in 'A'..'Z' }
  }

  /** The pieces between "/", "(" and ")" worth matching on their own (articles are too short). */
  private fun parts(name: String): List<String> =
    name.split('/', '(', ')').map { normalise(it) }.filter { it.length >= 4 }
}

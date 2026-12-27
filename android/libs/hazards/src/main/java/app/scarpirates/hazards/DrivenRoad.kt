package app.scarpirates.hazards

/**
 * The number of the road being driven when there is no route to tell it, from the map under the car. It is
 * used to keep quiet about a stretch of another road, so it is given only when it is beyond doubt: two
 * lookups in a row that agree, not long ago, not far from here and on the same way. Everything else is
 * "not known", and then every stretch speaks.
 *
 * Not thread-safe: for the one thread that checks the fixes.
 */
internal class DrivenRoad {
  /** One answer of the map, where and when it was given. */
  private class Seen(val text: String, val lat: Double, val lon: Double, val headingDeg: Double, val atMs: Long) {
    val numbers = numbersIn(text)
  }

  /** The last answer with a number; the next one has to agree with it. */
  private var last: Seen? = null

  /** The numbers two answers in a row agree on, as of [last]; null when they do not. */
  private var sure: String? = null
  /** The last answer was in doubt: another number has to be seen twice again. */
  private var isInDoubt = false
  private var askedAtMs = Long.MIN_VALUE

  /**
   * The number(s) of the road at [fix], or null when not known. [lookup] reads the map (null or empty: no
   * number, or in doubt) and is asked at most every [LOOKUP_MS], only when [isWanted], for a moving car
   * whose direction and place are known well.
   */
  fun numberAt(fix: HazardFix, accuracyM: Float?, atMs: Long, isWanted: Boolean, lookup: (HazardFix) -> String?): String? {
    val heading = fix.headingDeg
    // The map engine is built for finite numbers only.
    val isPlaced = accuracyM != null && accuracyM <= MAX_ACCURACY_M && fix.lat.isFinite() && fix.lon.isFinite() && heading?.isFinite() != false
    val isMoving = fix.speedMps != null && fix.speedMps >= RouteProgress.MIN_BEARING_MPS
    val sinceAsked = atMs - askedAtMs
    if (isWanted && isPlaced && isMoving && heading != null && (askedAtMs == Long.MIN_VALUE || sinceAsked < 0 || sinceAsked >= LOOKUP_MS)) {
      askedAtMs = atMs
      val text = try {
        lookup(fix)
      } catch (_: Throwable) { // no native library, or a map that cannot be read
        null
      }
      onAnswer(Seen(spelled(text), fix.lat, fix.lon, heading, atMs))
    }
    val from = last ?: return null
    return sure?.takeIf { holds(from, fix.lat, fix.lon, heading, atMs) }
  }

  /** The number(s) the map answered just now, at [atMs], even once only: enough to speak, not to keep quiet. */
  fun justSeenAt(atMs: Long): String? = last?.takeIf { it.atMs == atMs }?.text

  private fun onAnswer(now: Seen) {
    if (now.numbers.isEmpty()) {
      // In doubt, as beside every junction: the number known so far lasts a little longer ([holds]).
      isInDoubt = true
      return
    }
    val before = last?.takeIf { (!isInDoubt || sure != null) && holds(it, now.lat, now.lon, now.headingDeg, now.atMs) }
    // Both answers' numbers: where the road has two and one answer gives one, neither is another road's.
    sure = if (before == null || before.numbers.none { it in now.numbers }) null
    else if (before.text == now.text) now.text else "${before.text};${now.text}"
    last = now
    isInDoubt = false
  }

  /** Whether what was [seen] still tells the road at a position. */
  private fun holds(seen: Seen, lat: Double, lon: Double, headingDeg: Double?, atMs: Long): Boolean {
    val movedM = WatchedZone.meters(seen.lat, seen.lon, lat, lon)
    if (movedM > MAX_MOVED_M) return false
    // A car that stands still stays on its road.
    if (movedM > STILL_M && atMs - seen.atMs !in 0..MAX_AGE_MS) return false
    return headingDeg == null || HazardRouteFilter.headingDeltaDeg(seen.headingDeg, headingDeg) <= SAME_WAY_DEG
  }

  fun reset() {
    last = null
    sure = null
    isInDoubt = false
    askedAtMs = Long.MIN_VALUE
  }

  internal companion object {
    const val LOOKUP_MS = 2_000L
    const val MAX_ACCURACY_M = 25f
    /** Long enough to drive through a junction, where the map is in doubt. */
    const val MAX_AGE_MS = 8_000L
    const val MAX_MOVED_M = 300.0
    private const val STILL_M = 30.0
    /** Turned further than this, he may be on the road that crosses. */
    private const val SAME_WAY_DEG = 40.0
    private val EUROPEAN = Regex("E\\d+")

    /** The numbers in a road's text, spelled one way. European ones are signed beside a road's own and tell nothing. */
    fun numbersIn(text: String?): Set<String> = partsOf(text)
      .map { part -> part.filter(Char::isLetterOrDigit).uppercase() }
      .filterTo(HashSet()) { it.isNotEmpty() && !EUROPEAN.matches(it) }

    private fun partsOf(text: String?) = text.orEmpty().split(';', '/', ',').map(String::trim)

    // "N-340a", "N 340", "SG-P-2222", "VG-1.2", "RM-A7", "RN1", "N-VI".
    private val WHOLE = Regex("""[A-Za-z]{1,3}(-[A-Za-z]{1,2})?[- ]?\d{1,4}(\.\d{1,2})?(-?[A-Za-z]\d?)?|N-(VI|IV|V|I{1,3})(-?[A-Za-z])?""")
    private val SPACED = Regex("""^([A-Za-z]{1,3}) +(?=\d)""")

    /** Every number in [text] is one that is understood, with nothing left over. */
    fun isRead(text: String): Boolean = partsOf(text).filter { it.isNotEmpty() }.all(WHOLE::matches)

    /** [text] with "N 340" written "N-340", as the stretches' numbers are. */
    fun spelled(text: String?): String = partsOf(text).joinToString(";") { SPACED.replace(it, "$1-") }
  }
}

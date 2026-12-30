package app.scarpirates.drive

import kotlin.math.abs

/**
 * Brings a random drive to the time the user asked for. The length of the loop is only guessed at
 * first: winding or slow roads can make it take three times as long. So the time of the finished
 * route decides: when it is too far off, the stops move towards the start or away from it.
 *
 * Positions are lat0, lon0, lat1, lon1 and so on, in the order of the stops.
 */
class RandomDriveFit(private val start: LatLon, durationMinutes: Int, private var stops: DoubleArray) {
  private val wantedS = durationMinutes * 60.0
  private var before: DoubleArray? = null
  private var tries = 0

  /**
   * Where the stops [now] on the map must go when their route takes [timeS]; null when nothing is
   * left to do: the time is near enough, enough was tried, or the user has changed the route.
   */
  fun nextStops(now: DoubleArray, timeS: Int): DoubleArray? {
    if (timeS <= 0 || wantedS <= 0 || tries >= MAX_TRIES || !isSame(now, stops)) return null
    val factor = wantedS / timeS
    if (abs(timeS / wantedS - 1) <= TOLERANCE) return null
    tries++
    before = stops
    stops = scaled(stops, factor.coerceIn(MIN_FACTOR, MAX_FACTOR))
    return stops
  }

  /** The stops before the last [nextStops], when no route was found for it and they are [now] on the map. */
  fun stopsBefore(now: DoubleArray): DoubleArray? = before?.takeIf { isSame(now, stops) }

  /** Whether a route's end at [lat], [lon] is where this loop starts and finishes. */
  fun isAtStart(lat: Double, lon: Double) = isSame(doubleArrayOf(lat, lon), doubleArrayOf(start.lat, start.lon))

  private fun scaled(positions: DoubleArray, factor: Double) = DoubleArray(positions.size) { i ->
    val from = if (i % 2 == 0) start.lat else start.lon
    from + (positions[i] - from) * factor
  }

  /** The engine keeps its points in a projection, so they come back with tiny differences. */
  private fun isSame(a: DoubleArray, b: DoubleArray) =
    a.size == b.size && a.indices.all { abs(a[it] - b[it]) < 1e-5 }

  private companion object {
    /** A drive of 30 minutes may take 24 to 36. */
    const val TOLERANCE = 0.2
    /** Every try is a whole route build the user waits for. */
    const val MAX_TRIES = 2
    const val MIN_FACTOR = 0.2
    const val MAX_FACTOR = 3.0
  }
}

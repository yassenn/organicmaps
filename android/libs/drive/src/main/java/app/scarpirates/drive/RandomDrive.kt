package app.scarpirates.drive

import app.organicmaps.sdk.Framework

/**
 * Random Drive (SCA-306 / SCA-309): the user picks a [DriveStyle] and an approximate duration, and
 * this turns it into a start -> vias -> start route request.
 *
 * The target loop distance is derived from the chosen duration at a nominal average driving speed;
 * the native round-trip planner then proposes the via-points, and the ordinary router (with all of
 * the user's routing preferences) builds the actual loop. Nothing here touches the network, so the
 * feature works fully offline.
 */
object RandomDrive {
  /**
   * Turns a chosen duration into the length of the loop. That length is measured in straight lines
   * between the stops and roads are longer, so this is well below the speed driven. A first guess:
   * [RandomDriveFit] corrects it with the time of the finished route.
   */
  const val AVERAGE_SPEED_KMH = 36.0

  /**
   * Via-points per loop. Three gives a rounded loop that still reads as "a drive around" rather than
   * a there-and-back, and keeps the route build cheap.
   */
  const val DEFAULT_VIA_COUNT = 3

  /** Target loop length in metres for a given duration in minutes. Negative durations clamp to 0. */
  @JvmStatic
  fun targetDistanceM(durationMinutes: Int): Double =
      durationMinutes.coerceAtLeast(0) * AVERAGE_SPEED_KMH * 1000.0 / 60.0

  /**
   * Asks the native planner for a loop starting and finishing at [start].
   *
   * @return the proposed plan, or null when the engine cannot propose one (e.g. no map data under
   *     [start]) or the request is invalid.
   */
  @JvmStatic
  fun plan(start: LatLon, style: DriveStyle, durationMinutes: Int, seed: Long): RoundTripPlan? =
      RoundTripPlan.fromNative(
          Framework.nativeBuildRoundTrip(
              start.lat, start.lon, style.nativeValue, targetDistanceM(durationMinutes),
              DEFAULT_VIA_COUNT, seed))
}

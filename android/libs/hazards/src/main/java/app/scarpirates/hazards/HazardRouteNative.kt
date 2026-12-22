package app.scarpirates.hazards

/**
 * Rust implementation of the route-corridor geometry (`libscarhazards.so`, source in
 * `android/libs/hazards/rust`). One JNI call measures every hazard against the whole route,
 * so the per-call overhead is paid once per render, not once per hazard.
 *
 * When the library cannot be loaded or does not answer a known case (host unit tests, a build
 * without the Rust toolchain) [available] is false and callers keep the Kotlin path, which
 * gives the same answers.
 */
object HazardRouteNative {
  /**
   * Checked once: the filter runs on the main thread while driving, where a link error from a
   * broken library would take the app down, so the first call is made here, guarded.
   */
  @JvmStatic
  val available: Boolean = try {
    System.loadLibrary("scarhazards")
    selfTest()
  } catch (_: Throwable) {
    false
  }

  /** Below this much work (hazards x route points) the Kotlin loop is as fast as the JNI call. */
  const val MIN_WORK = 2_000L

  /**
   * Nearest route segment for each hazard of [hazLatLon] (`[lat, lon, ...]`), as
   * `[distanceM, bearingDeg, lateralM]` per hazard in input order. The distance is NaN where
   * `HazardRouteFilter.nearestSegment` would return null. Null when the native code is not
   * available or the route is unusable.
   */
  @JvmStatic
  fun nearestSegments(hazLatLon: DoubleArray, route: DoubleArray): DoubleArray? {
    if (!available || route.size < 4) return null
    val out = DoubleArray(hazLatLon.size / 2 * 3)
    return if (nativeNearestSegments(hazLatLon, route, out)) out else null
  }

  /** A point 0.001 deg north of the middle of an eastbound segment: ~111 m away, bearing 90. */
  private fun selfTest(): Boolean {
    val out = DoubleArray(3)
    return nativeNearestSegments(doubleArrayOf(40.001, -2.995), doubleArrayOf(40.0, -3.0, 40.0, -2.99), out) &&
      Math.abs(out[0] - 111.132) < 0.01 && Math.abs(out[1] - 90.0) < 0.01 && out[2] > 0
  }

  @JvmStatic
  private external fun nativeNearestSegments(hazLatLon: DoubleArray, route: DoubleArray, out: DoubleArray): Boolean
}

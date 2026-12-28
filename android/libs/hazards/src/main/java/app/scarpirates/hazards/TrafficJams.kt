package app.scarpirates.hazards

/**
 * Traffic jams handed to the car router, which adds the time lost in them to the arrival times of all
 * route variants (`Framework.nativeSetTrafficJams`). Only what is known to be going on now counts.
 */
object TrafficJams {
  /** 4 coordinates per jam (fromLat, fromLon, toLat, toLon), and the kinds of `Framework.nativeSetRouteHighlights`. */
  class Result(@JvmField val latlons: DoubleArray, @JvmField val kinds: IntArray)

  /**
   * [freshFeeds] are the live feeds read lately ([DgtLiveSync.freshFeeds]): their jams have no end time and
   * stay in the store without internet, so an old copy says nothing about the road now. Any other
   * jam, the driver's own reports included, counts while it has an end time.
   */
  @JvmStatic
  fun of(hazards: List<Hazard>, freshFeeds: Set<String>): Result {
    val jams = hazards.filter { h ->
      if (h.type != HazardType.TRAFFIC_JAM) return@filter false
      val feed = DgtLiveSync.FEED_SOURCES.find { h.id.startsWith("$it-") }
      if (feed != null) feed in freshFeeds else h.expiresAt != null
    }
    val stretches = HazardRouteHighlights.build(jams)
    return Result(stretches.latlons, stretches.kinds)
  }
}

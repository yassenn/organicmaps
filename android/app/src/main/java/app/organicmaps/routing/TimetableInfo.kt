package app.organicmaps.routing

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What the core knows about the trips of the offline timetables, see libs/map/timetable_json.cpp. */
data class TimetableInfo(
    val status: Status,
    val time: Time,
    val trips: List<Trip>,
) {
  /** The order is the one of routing::TimetableStatus. */
  enum class Status { NOT_USED, TRIPS, NO_TIMETABLE, OUT_OF_DATE, NO_TRIPS, STOPS_ON_THE_WAY }

  data class Time(val isNow: Boolean = true, val isArriveBy: Boolean = false, val utcSeconds: Long = 0)

  /** [clockOffset] is what the clock at the stop is ahead of UTC, in seconds. */
  data class Stop(val name: String, val utcSeconds: Long, val clockOffset: Int)

  data class Leg(
      val isWalk: Boolean,
      val isEstimate: Boolean,
      val isTimeUnknown: Boolean,
      val start: Long,
      val end: Long,
      val meters: Int,
      val type: Int,
      val line: String,
      val headsign: String,
      val operator: String,
      val everyMinutes: Int,
      val stops: List<Stop>,
  )

  data class Trip(
      val index: Int,
      val isActive: Boolean,
      val start: Long,
      val end: Long,
      val rides: Int,
      val firstUnknown: Int,
      val validUntilDay: Long,
      val isUnofficial: Boolean,
      val legs: List<Leg>,
  ) {
    /** Otherwise it is a route from the map and its duration is an estimate. */
    val isFromTimetable get() = legs.isNotEmpty()
    val isEndKnown get() = firstUnknown >= legs.size

    /** Before a ferry whose hours nobody knows there is only a walk, so there is no time to leave either. */
    val isStartKnown get() = isEndKnown || legs.take(firstUnknown).any { !it.isWalk }
    val isAboutTimes get() = legs.any { it.everyMinutes > 0 }
    val changes get() = maxOf(0, rides - 1)
  }

  data class Source(
      val name: String,
      val licence: String,
      val licenceUrl: String,
      val credit: String,
      val creditUrl: String,
      val fetchedDay: Long,
      /** When the data of its operators ends, the first and the last of them. 0 for ferries without times. */
      val firstEndDay: Long,
      val lastEndDay: Long,
      val isUnofficial: Boolean,
  )

  val isActiveTripFromTimetable get() = trips.any { it.isActive && it.isFromTimetable }

  companion object {
    /** null when the route has nothing to do with timetables. */
    @JvmStatic
    fun parse(json: String): TimetableInfo? {
      if (json.isEmpty()) return null
      return try {
        val o = JSONObject(json)
        TimetableInfo(
            Status.entries.getOrElse(o.getInt("status")) { Status.NO_TRIPS },
            Time(o.getBoolean("isNow"), o.getBoolean("isArriveBy"), o.getLong("time")),
            o.getJSONArray("trips").map(::trip),
        )
      } catch (_: JSONException) {
        null
      }
    }

    @JvmStatic
    fun parseSources(json: String): List<Source> = try {
      JSONArray(json).map {
        Source(it.getString("name"), it.getString("licence"), it.getString("licenceUrl"), it.getString("credit"),
            it.getString("creditUrl"), it.getLong("fetched"), it.getLong("firstEnd"), it.getLong("lastEnd"),
            it.getBoolean("unofficial"))
      }
    } catch (_: JSONException) {
      emptyList()
    }

    private fun trip(o: JSONObject) = Trip(
        o.getInt("index"), o.getBoolean("active"), o.getLong("start"), o.getLong("end"), o.getInt("rides"),
        o.getInt("firstUnknown"), o.getLong("validUntil"), o.getBoolean("unofficial"),
        o.getJSONArray("legs").map(::leg),
    )

    private fun leg(o: JSONObject) = Leg(
        o.getBoolean("walk"), o.getBoolean("estimate"), o.getBoolean("unknown"), o.getLong("start"), o.getLong("end"),
        o.getInt("meters"), o.getInt("type"), o.getString("line"), o.getString("headsign"), o.getString("agency"),
        o.getInt("every"),
        o.getJSONArray("stops").map { Stop(it.getString("name"), it.getLong("time"), it.getInt("offset")) },
    )

    private fun <T> JSONArray.map(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
  }
}

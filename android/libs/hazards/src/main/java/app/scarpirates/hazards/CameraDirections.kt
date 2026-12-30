package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import java.io.Reader

/**
 * Which direction of traffic a camera watches, where its own source does not say or says it wrong:
 * the DGT and the Catalan lists carry no direction, and an OpenStreetMap camera tag may give the way
 * the camera looks instead. Worked out beforehand from OpenStreetMap's enforcement relations and the
 * carriageway the camera stands at (hazard-service research/camera-directions). An average-speed
 * section is in it when only one direction is watched: its line alone does not prove that.
 *
 * Applied to every row the store reads, whichever source wrote it last: a region bundle or a feed
 * that knows no direction must not bring a camera of the other carriageway back onto the route.
 */
class CameraDirections private constructor(private val known: Map<String, Known>) {
  /** [heading] null: it watches both directions, or nothing can tell. */
  private class Known(val lat: Double, val lon: Double, val heading: Int?)

  /** [h] with its known direction; as it is when there is none, or when the camera has moved since. */
  fun applyTo(h: Hazard): Hazard {
    val k = known[h.id] ?: return h
    if (h.heading == k.heading || WatchedZone.meters(h.lat, h.lon, k.lat, k.lon) > MOVED_M) return h
    return h.copy(heading = k.heading)
  }

  companion object {
    private const val ASSET_PATH = "hazards/camera-directions.txt"

    /** A camera further than this from where it was known is another one. */
    internal const val MOVED_M = 30.0

    @Volatile internal var loaded: CameraDirections? = null

    /** The list shipped with the app, read once. */
    fun of(context: Context): CameraDirections = loaded ?: synchronized(this) {
      loaded ?: try {
        context.assets.open(ASSET_PATH).bufferedReader().use(::parse).also { loaded = it }
      } catch (e: Exception) {
        // As with the trip pack: a missing or unreadable asset must never break the app.
        Log.w("ScarHazard", "no camera directions", e)
        CameraDirections(emptyMap())
      }
    }

    /** Lines of `id lat lon heading`, -1 for none; # starts a comment. */
    internal fun parse(text: Reader): CameraDirections {
      val known = HashMap<String, Known>()
      text.forEachLine { line ->
        if (line.isBlank() || line.startsWith("#")) return@forEachLine
        val (id, lat, lon, heading) = line.split(' ')
        known[id] = Known(lat.toDouble(), lon.toDouble(), heading.toInt().takeIf { it >= 0 })
      }
      return CameraDirections(known)
    }
  }
}

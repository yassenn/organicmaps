package app.scarpirates.hazards

import android.content.Context
import android.util.Log
import java.io.Reader

/**
 * The fixed cameras that stand on a Spanish motorway (autopista or autovía), where the official sign is blue.
 * Worked out beforehand from OpenStreetMap by tools/python/scar_motorway_cameras.py; a camera that is not in
 * the list keeps the white sign.
 */
class MotorwayCameras private constructor(private val places: Map<String, Pair<Double, Double>>) {
  /** [h], marked when it is on a motorway and has not moved since the list was made. */
  fun applyTo(h: Hazard): Hazard {
    val (lat, lon) = places[h.id] ?: return h
    if (WatchedZone.meters(h.lat, h.lon, lat, lon) > CameraDirections.MOVED_M) return h
    return h.copy(isOnMotorway = true)
  }

  companion object {
    private const val ASSET_PATH = "hazards/motorway-cameras.txt"

    @Volatile internal var loaded: MotorwayCameras? = null

    /** The list shipped with the app, read once. */
    fun of(context: Context): MotorwayCameras = loaded ?: synchronized(this) {
      loaded ?: try {
        context.assets.open(ASSET_PATH).bufferedReader().use(::parse).also { loaded = it }
      } catch (e: Exception) {
        // Only the colour of a sign depends on it.
        Log.w("ScarHazard", "no motorway cameras", e)
        MotorwayCameras(emptyMap())
      }
    }

    /** Lines of `id lat lon`; # starts a comment. */
    internal fun parse(text: Reader): MotorwayCameras {
      val places = HashMap<String, Pair<Double, Double>>()
      text.forEachLine { line ->
        if (line.isBlank() || line.startsWith("#")) return@forEachLine
        val (id, lat, lon) = line.split(' ')
        places[id] = lat.toDouble() to lon.toDouble()
      }
      return MotorwayCameras(places)
    }
  }
}

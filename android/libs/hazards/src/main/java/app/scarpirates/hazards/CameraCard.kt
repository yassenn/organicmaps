package app.scarpirates.hazards

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.organicmaps.sdk.bookmarks.data.MapObject
import java.util.concurrent.Executors

/**
 * What the card of a camera on the phone's map shows, and the driver's answer about its side, which
 * he can give, change or take back there. The answers are those of the approach card
 * ([HazardDirectionStore]). Everything here reads and writes off the main thread.
 */
object CameraCard {
  /**
   * Who published a camera, by the prefix of its id: the app's packs and feeds, and every source of
   * the backend's bundles (SOURCES in hazard-service/import_open.py). A camera whose prefix is
   * missing here has no card, so a new source must be added. [publisher] is a name that needs no
   * translation; null where the card has a text for it, or nothing to say.
   */
  enum class Source(internal val prefix: String, @JvmField val publisher: String? = null) {
    OSM("osm-", "OpenStreetMap"),
    DGT("dgt-", "DGT"),
    SCT("sct-", "Servei Català de Trànsit"),
    MADRID("madrid-"),
    LUFOP("lufop-", "Lufop.net"),
    /** Seen in a street photo: the id names the photo. */
    MAPILLARY("mapillary-", "Mapillary"),
    NORWAY("nvdb-", "Statens vegvesen (NVDB)"),
    NEW_SOUTH_WALES("nsw-", "Transport for NSW"),
    CANBERRA("act-", "ACT Government"),
    WASHINGTON("dc-", "District of Columbia"),
    TORONTO("toronto-", "City of Toronto"),
    CALGARY("calgary-", "City of Calgary"),
    QUEBEC("quebec-", "Gouvernement du Québec"),
    BOTTROP("bottrop-", "Stadt Bottrop"),
    LISBON("lisbon-", "Câmara Municipal de Lisboa"),
    TAIWAN("taiwan-", "National Police Agency (Taiwan)"),
    HONG_KONG("hk-", "Transport Department (Hong Kong)"),
    FRANCE("fr-", "Ministère de l'Intérieur (France)"),

    /** Reported by the driver on this phone. */
    DRIVER(HazardReporter.LOCAL_ID_PREFIX),

    /** Reported by drivers, from the backend. */
    REPORT("r-"),

    /** Made-up rows in the pack of debug builds. */
    TEST("qa-"),
  }

  class Info(
    @JvmField val camera: Hazard,
    /** Null when the id tells nothing. */
    @JvmField val source: Source?,
    /** A stretch of road ([WatchedZone]): checked both ways, so there is no side to choose. */
    @JvmField val isZone: Boolean,
    /** What the driver said; null when he has said nothing, and always for a zone. */
    @JvmField val answer: UserDirection?,
  )

  /** Told on the main thread; null when the camera is no longer in the data. */
  fun interface Done {
    fun onCamera(info: Info?)
  }

  /** One thread: answers are stored in the order of the taps. */
  private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ScarCameraCard") }
  private val mainHandler = Handler(Looper.getMainLooper())

  /**
   * Whether the subtitle of a place page without map types ([hasTypes]) is the id of a camera, which
   * is how the core hands one over. The driver's own marks have a card of their own.
   */
  @JvmStatic
  fun isCameraId(subtitle: String?, hasTypes: Boolean): Boolean =
    !hasTypes && subtitle != null && subtitle.none { it.isWhitespace() } && !RadarHere.isMark(subtitle) &&
      sourceOf(subtitle) != null

  /**
   * For every place the core opens, before anything is done with it: a camera's or an own mark's id
   * goes from the subtitle to [MapObject.getMarkId], so the driver never sees it. A favourite, a
   * track or a route point made at a camera stays what it is.
   */
  @JvmStatic
  fun separateId(place: MapObject) {
    if (place.javaClass != MapObject::class.java || place.routePointInfo != null) return
    val subtitle = place.subtitle
    if (RadarHere.isMark(subtitle) || isCameraId(subtitle, place.hasRawTypes())) place.moveSubtitleToMarkId()
  }

  @JvmStatic
  fun load(context: Context, id: String, done: Done) = run(context, id, done) {}

  /**
   * Stores the driver's [answer] about the camera [id], or takes it back when null, and redraws the
   * map. [done] gets the camera as it then is. A camera without a side, or gone meanwhile, is left alone.
   */
  @JvmStatic
  fun answer(context: Context, id: String, answer: UserDirection?, done: Done) = run(context, id, done) { directions ->
    if (answer == null) directions.clear(id) else directions.set(id, answer)
    HazardMapLayer.requestRefresh()
  }

  private fun run(context: Context, id: String, done: Done, change: (HazardDirectionStore) -> Unit) {
    val app = context.applicationContext
    worker.execute {
      val info = try {
        val camera = find(app, id)
        if (camera == null) null else {
          val directions = HazardDirectionStore(app)
          val isZone = WatchedZone.isZone(camera)
          if (!isZone) change(directions)
          Info(camera, sourceOf(id), isZone, if (isZone) null else directions.get(id))
        }
      } catch (_: Exception) {
        // A locked or broken database costs this card, never the app.
        null
      }
      mainHandler.post { done.onCamera(info) }
    }
  }

  private fun find(context: Context, id: String): Hazard? {
    if (RadarHere.isMark(id)) return null
    val store = HazardStore(context)
    try {
      return store.activeHazardById(id, HazardTimes.nowUtc(System.currentTimeMillis()))
        ?.takeIf { HazardRouteFilter.isCamera(it.type) }
    } finally {
      store.close()
    }
  }

  internal fun sourceOf(id: String): Source? = Source.entries.firstOrNull { id.startsWith(it.prefix) }

  /** Eighth of the compass a heading points to: 0 north, 1 north-east, ... 7 north-west. */
  @JvmStatic
  fun compassEighth(headingDeg: Int): Int = Math.floorMod(Math.round(headingDeg / 45.0).toInt(), 8)

  /** Waits until every tap so far is stored (tests). */
  internal fun awaitWrites() {
    worker.submit {}.get()
  }
}

package app.scarpirates.fuel

import java.io.ByteArrayInputStream
import java.io.InputStreamReader

/** Fetches a URL; null for any failure (no network, time-out, not 200, too large). */
fun interface FuelHttp {
  fun get(url: String, accept: String?, maxBytes: Int): ByteArray?
}

/** What one refresh did. */
class RefreshReport(
  /** Provinces downloaded now. */
  val updated: Set<String>,
  /** Provinces that were recent enough and left alone. */
  val fresh: Set<String>,
  /** Provinces wanted but not obtained. */
  val failed: Set<String>,
  /** The per-province service did not answer and the large all-Spain file was not allowed. */
  val largeFileNeeded: Boolean,
  /** True when the per-province service answered at least once in this refresh. */
  val restAnswered: Boolean,
)

/**
 * Keeps the offline price cache up to date from the two official sources, with no server of
 * ours in between:
 *
 *  1. the Ministry REST service, asked only for the provinces a route or position touches;
 *  2. the Geoportal spreadsheet for all Spain (about 8 MB), only when 1 fails and the caller
 *     allows a large download (Wi-Fi, or the driver said yes).
 *
 * A province is downloaded again at most every [MIN_REFRESH_MS]; a manual refresh may come
 * sooner, but not within [MANUAL_MIN_MS]. After a failure the source rests for [BACKOFF_MS] so
 * a dead service does not cost a time-out every time a list is opened.
 */
class PriceRepository(
  private val cache: PriceCache,
  private val http: FuelHttp,
  private val clock: () -> Long,
) {
  private val lock = Any()
  private var restFailedAtMs = Long.MIN_VALUE
  private var fileFailedAtMs = Long.MIN_VALUE

  /** Cached prices of the provinces that have any; never touches the network. */
  fun cached(provinces: Collection<String>): List<ProvincePrices> = provinces.mapNotNull { cache.read(it) }

  /** Blocking: call from a background thread. One refresh at a time. */
  fun refresh(provinces: Collection<String>, manual: Boolean, allowLargeFile: Boolean): RefreshReport = synchronized(lock) {
    val now = clock()
    val minAge = if (manual) MANUAL_MIN_MS else MIN_REFRESH_MS
    val fresh = LinkedHashSet<String>()
    val wanted = LinkedHashSet<String>()
    for (province in provinces) {
      val fetched = cache.fetchedAtMs(province)
      // A download time in the future (clock changed) does not count as fresh.
      if (fetched != null && now >= fetched && now - fetched < minAge) fresh.add(province) else wanted.add(province)
    }
    val updated = LinkedHashSet<String>()
    var restAnswered = false
    if (wanted.isNotEmpty() && (manual || !resting(restFailedAtMs, now))) {
      for (province in wanted) {
        val prices = fetchProvince(province, now)
        if (prices == null) {
          // One time-out is enough: do not make the driver wait once per province.
          restFailedAtMs = now
          break
        }
        restAnswered = true
        if (cache.write(prices)) updated.add(province)
      }
    }
    val missing = wanted - updated
    var largeFileNeeded = false
    if (missing.isNotEmpty() && !restAnswered) {
      if (!allowLargeFile) {
        largeFileNeeded = true
      } else if (manual || !resting(fileFailedAtMs, now)) {
        val written = fetchAllSpain(now)
        if (written.isEmpty()) fileFailedAtMs = now
        updated.addAll(written.intersect(wanted))
      }
    }
    RefreshReport(updated, fresh, wanted - updated, largeFileNeeded, restAnswered)
  }

  private fun resting(failedAtMs: Long, now: Long): Boolean =
    failedAtMs != Long.MIN_VALUE && now >= failedAtMs && now - failedAtMs < BACKOFF_MS

  private fun fetchProvince(province: String, now: Long): ProvincePrices? {
    val body = http.get(REST_URL + province, "application/json", MAX_REST_BYTES) ?: return null
    return try {
      val feed = SpainFeeds.parseMinistry(InputStreamReader(ByteArrayInputStream(body), Charsets.UTF_8), province)
      // An empty answer for a province would wipe a good cache: treat it as a failure.
      if (feed.stations.isEmpty()) null
      else ProvincePrices(province, StationSource.MINISTRY_REST, now, feed.feedTimeMs, feed.stations)
    } catch (_: Exception) {
      null
    } catch (_: OutOfMemoryError) {
      null
    }
  }

  /** Downloads the all-Spain file and writes every province in it. Returns the codes written. */
  private fun fetchAllSpain(now: Long): Set<String> {
    val body = http.get(FILE_URL, null, MAX_FILE_BYTES) ?: return emptySet()
    val feed = try {
      SpainFeeds.parseGeoportalRows(GeoportalWorkbook.readRows(body))
    } catch (_: Exception) {
      return emptySet()
    } catch (_: OutOfMemoryError) {
      // The all-Spain file is large; a phone short of memory keeps its saved prices instead.
      return emptySet()
    }
    val written = LinkedHashSet<String>()
    for ((province, stations) in feed.stations.groupBy { it.province }) {
      if (province.isEmpty()) continue
      if (cache.write(ProvincePrices(province, StationSource.GEOPORTAL_FILE, now, feed.feedTimeMs, stations)))
        written.add(province)
    }
    return written
  }

  companion object {
    const val REST_URL =
      "https://energia.serviciosmin.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/FiltroProvincia/"
    const val FILE_URL = "https://geoportalgasolineras.es/resources/files/preciosEESS_es.xls"

    /** Shown in the app wherever these prices are. */
    const val CREDIT = "Ministerio para la Transición Ecológica, Geoportal Gasolineras"

    const val MIN_REFRESH_MS = 3 * 60 * 60 * 1000L
    const val MANUAL_MIN_MS = 60 * 1000L
    const val BACKOFF_MS = 15 * 60 * 1000L

    /** Prices described by a feed older than this are marked old wherever they are shown. */
    const val OLD_PRICE_MS = 24 * 60 * 60 * 1000L

    /** Rough size told to the driver before the large download. */
    const val FILE_SIZE_MB = 8

    private const val MAX_REST_BYTES = 8 * 1024 * 1024
    private const val MAX_FILE_BYTES = 32 * 1024 * 1024
  }
}

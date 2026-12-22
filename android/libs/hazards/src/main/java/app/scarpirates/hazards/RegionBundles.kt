package app.scarpirates.hazards

import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder

/**
 * Per-map-region hazard bundles (hazard-service/API.md "Per-map-region hazard bundles").
 *
 * When a map region finishes downloading or updating, the app fetches the radar /
 * surveillance bundle of that same region id from the backend, keeps the file on the
 * device and applies its rows to the hazard store. Deleting the map deletes the bundle
 * and the rows only it brought. The backend is optional: every failure falls back to the
 * cached bundle, or to the bundled snapshot already in the store.
 */

/** Result of one `GET /bundles/{region_id}`. */
sealed class BundleFetchResult {
  /** New content. [etag] feeds `If-None-Match` next time. */
  data class Downloaded(val bytes: ByteArray, val etag: String?, val version: String?) : BundleFetchResult()

  /** 304: the cached copy is current. */
  object NotModified : BundleFetchResult()

  /** 404: unknown region or nothing published there (no data). */
  object NotFound : BundleFetchResult()

  /** Transport/HTTP failure: retry later, use local data meanwhile. */
  data class Failure(val reason: String) : BundleFetchResult()
}

interface RegionBundleApi {
  fun fetch(regionId: String, etag: String?): BundleFetchResult
}

/**
 * Tries backends in order (public server, then LAN): the first answer that is not a failure
 * or a 404 wins. A 404 from every backend is NotFound; any failure otherwise is a Failure, so
 * the worker retries later. ETags are content hashes, so they are valid on every backend.
 */
class FallbackRegionBundleApi(private val apis: List<RegionBundleApi>) : RegionBundleApi {
  init {
    require(apis.isNotEmpty())
  }

  override fun fetch(regionId: String, etag: String?): BundleFetchResult {
    var failure: BundleFetchResult.Failure? = null
    for (api in apis) {
      when (val r = api.fetch(regionId, etag)) {
        is BundleFetchResult.Downloaded, BundleFetchResult.NotModified -> return r
        is BundleFetchResult.Failure -> if (failure == null) failure = r
        BundleFetchResult.NotFound -> {}
      }
    }
    return failure ?: BundleFetchResult.NotFound
  }
}

/** The store side: rows owned per region so a map delete removes only what its bundle added. */
interface RegionBundleStore {
  fun applyRegionBundle(regionId: String, hazards: List<Hazard>)

  fun removeRegionBundle(regionId: String)

  fun hasRegionBundle(regionId: String): Boolean
}

/** France (decree 2012-3): never show where a camera is, only danger zones. */
object RegionBundlePolicy {
  private val CAMERA_TYPES = setOf(HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA, HazardType.RED_LIGHT_CAMERA)

  fun isFrance(regionId: String): Boolean = regionId == "France" || regionId.startsWith("France_")

  /**
   * Rows of a bundle the app may show. The server already sends French regions as
   * `danger_zone` rows only; this drops any camera-type row there anyway, so a stale or
   * misconfigured backend can never put an exact French camera on the map.
   */
  fun allowedRows(regionId: String, rows: List<Hazard>): List<Hazard> =
    if (isFrance(regionId)) rows.filter { it.type !in CAMERA_TYPES } else rows

  /** What a bundle (re)apply or removal changes in the store. */
  data class Plan(
    /** hazard id -> true when this region brought the row (it did not exist before). */
    val links: Map<String, Boolean>,
    /** Rows to delete: brought by this region only and no longer in its bundle. */
    val delete: Set<String>,
    /** Rows another region still links: it takes over ownership. */
    val handOver: Set<String>,
  )

  /**
   * [newIds] = ids in the new bundle (empty = region removed); [previous] = the region's
   * current links; [existsInStore] tells whether a row is already there (bundled seed,
   * LAN sync or another region); [linkedElsewhere] whether another region links it.
   */
  fun plan(
    newIds: Collection<String>,
    previous: Map<String, Boolean>,
    existsInStore: (String) -> Boolean,
    linkedElsewhere: (String) -> Boolean,
  ): Plan {
    val links = LinkedHashMap<String, Boolean>()
    for (id in newIds) links[id] = previous[id] ?: !existsInStore(id)
    val delete = HashSet<String>()
    val handOver = HashSet<String>()
    for ((id, owned) in previous) {
      if (id in links || !owned) continue
      if (linkedElsewhere(id)) handOver.add(id) else delete.add(id)
    }
    return Plan(links, delete, handOver)
  }
}

/** Downloaded bundle files + their validators, under the app's files dir. */
class RegionBundleCache(private val dir: File) {
  data class Meta(val etag: String?, val version: String?, val fetchedAtMillis: Long)

  private fun base(regionId: String) = URLEncoder.encode(regionId, "UTF-8")

  fun file(regionId: String) = File(dir, base(regionId) + ".hazards")

  private fun metaFile(regionId: String) = File(dir, base(regionId) + ".meta")

  fun meta(regionId: String): Meta? {
    val f = metaFile(regionId)
    if (!f.exists() || !file(regionId).exists()) return null
    val lines = f.readLines()
    return Meta(
      lines.getOrNull(0)?.takeIf { it.isNotEmpty() },
      lines.getOrNull(1)?.takeIf { it.isNotEmpty() },
      lines.getOrNull(2)?.toLongOrNull() ?: 0L,
    )
  }

  fun read(regionId: String): ByteArray? = file(regionId).takeIf { it.exists() }?.readBytes()

  /** Writes the bundle then its meta, each via a temp file, so a crash never leaves a torn pair. */
  fun write(regionId: String, bytes: ByteArray, etag: String?, version: String?, nowMillis: Long) {
    dir.mkdirs()
    atomicWrite(file(regionId), bytes)
    atomicWrite(metaFile(regionId), "${etag.orEmpty()}\n${version.orEmpty()}\n$nowMillis\n".toByteArray())
  }

  fun delete(regionId: String) {
    metaFile(regionId).delete()
    file(regionId).delete()
  }

  /** Region ids with a cached bundle. */
  fun regions(): List<String> =
    dir.listFiles { f -> f.name.endsWith(".hazards") }.orEmpty()
      .map { java.net.URLDecoder.decode(it.name.removeSuffix(".hazards"), "UTF-8") }

  private fun atomicWrite(target: File, bytes: ByteArray) {
    val tmp = File(target.parentFile, target.name + ".tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(target)) {
      target.delete()
      check(tmp.renameTo(target)) { "cannot write ${target.name}" }
    }
  }
}

/** Outcome of [RegionBundleSync.onMapReady]. */
enum class BundleSyncOutcome {
  /** New version downloaded and applied. */
  UPDATED,

  /** Server says the cached copy is current. */
  UP_TO_DATE,

  /** Nothing published for this region: local/bundled data only. */
  NO_BUNDLE,

  /** Backend unreachable or bad answer: local data kept, retry later. */
  OFFLINE,
}

/**
 * The fetch/apply/delete logic, free of Android so it is unit-tested on the JVM. [api] is
 * null when no backend is configured: the app then runs on cached/bundled data only.
 */
class RegionBundleSync(
  private val api: RegionBundleApi?,
  private val cache: RegionBundleCache,
  private val store: RegionBundleStore,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  /** A map region finished downloading or updating. */
  fun onMapReady(regionId: String): BundleSyncOutcome {
    val meta = cache.meta(regionId)
    val result = api?.fetch(regionId, meta?.etag) ?: BundleFetchResult.Failure("no backend configured")
    return when (result) {
      is BundleFetchResult.Downloaded -> {
        val rows = parse(result.bytes)
        if (rows == null) {
          applyCached(regionId)
          BundleSyncOutcome.OFFLINE
        } else {
          cache.write(regionId, result.bytes, result.etag, result.version, clock())
          store.applyRegionBundle(regionId, RegionBundlePolicy.allowedRows(regionId, rows))
          BundleSyncOutcome.UPDATED
        }
      }
      BundleFetchResult.NotModified -> {
        // The rows may be gone (store cleared) while the file stayed: re-apply it then.
        if (!store.hasRegionBundle(regionId) && !applyCached(regionId)) {
          // Validators without a usable file: forget them and fetch in full next time.
          cache.delete(regionId)
          return BundleSyncOutcome.OFFLINE
        }
        BundleSyncOutcome.UP_TO_DATE
      }
      BundleFetchResult.NotFound -> {
        applyCached(regionId)
        BundleSyncOutcome.NO_BUNDLE
      }
      is BundleFetchResult.Failure -> {
        applyCached(regionId)
        BundleSyncOutcome.OFFLINE
      }
    }
  }

  /** The map region was deleted: its bundle and the rows only it brought go too. */
  fun onMapDeleted(regionId: String) {
    cache.delete(regionId)
    store.removeRegionBundle(regionId)
  }

  /** Applies the cached file when the store lacks this region's rows. True when applied or present. */
  private fun applyCached(regionId: String): Boolean {
    if (store.hasRegionBundle(regionId)) return true
    val rows = cache.read(regionId)?.let { parse(it) } ?: return false
    store.applyRegionBundle(regionId, RegionBundlePolicy.allowedRows(regionId, rows))
    return true
  }

  /** Snapshot-format bundle -> rows, or null when unreadable (expired rows dropped). */
  private fun parse(bytes: ByteArray): List<Hazard>? {
    val collector = Collector()
    val result = SnapshotLoader.load(ByteArrayInputStream(bytes), collector, HazardTimes.nowUtc())
    if (result !is SnapshotLoadResult.Success) return null
    val now = HazardTimes.nowUtc()
    return collector.rows.filter { !it.isExpired(now) }
  }

  private class Collector : HazardStoreWriter {
    val rows = ArrayList<Hazard>()

    override fun upsert(hazards: Collection<Hazard>) {
      rows.addAll(hazards)
    }

    override fun pruneExpired(nowUtc: String) {}
  }
}

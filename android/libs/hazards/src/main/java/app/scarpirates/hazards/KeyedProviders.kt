package app.scarpirates.hazards

/**
 * Commercial radar providers that need the user's own API key. Each is off until a key is set
 * ([HazardSettings.providerKey]); their data stays on the phone and is never uploaded to our
 * backend ([OpenHazardSource.redistributable] is false), because their terms could not be
 * confirmed to allow storing and sharing it (checked 2026-12-21: HERE's terms page 404'd,
 * TomTom's rendered no terms text). The backend refuses them too.
 *
 * No client is written yet: plugging one in is a [factory] here returning an [OpenHazardSource]
 * with `redistributable = false`; [OpenAreaWorker] then queries it alongside the open sources.
 */
object KeyedProviders {
  class Provider(
    val id: String,
    val name: String,
    /** What it would add over the open sources. */
    val adds: String,
    val factory: ((http: OpenHttp, key: String) -> OpenHazardSource)? = null,
  )

  val ALL = listOf(
    Provider("lufop", "Lufop", "fixed and mobile radars across Europe and Morocco, community mobile reports"),
    Provider("here", "HERE", "safety cameras on HERE's map"),
    Provider("tomtom", "TomTom", "speed cameras and danger zones from TomTom"),
  )

  /** Sources for the providers that have a key and a client. */
  fun enabled(keyOf: (String) -> String, http: OpenHttp): List<OpenHazardSource> =
    ALL.mapNotNull { p ->
      val key = keyOf(p.id)
      if (key.isBlank()) null else p.factory?.invoke(http, key)
    }.onEach { check(!it.redistributable) { "${it.id}: key-based data must never be uploaded" } }
}

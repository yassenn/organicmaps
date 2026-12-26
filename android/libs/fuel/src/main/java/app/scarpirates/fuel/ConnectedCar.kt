package app.scarpirates.fuel

import app.organicmaps.sdk.PositionMarker
import java.text.Normalizer
import java.util.Locale

/** Finds the marker car for the make and model Android Auto tells, if it is one we have. */
object ConnectedCar {
  /** As the car sent it. [make] may be missing. */
  data class Told(val make: String?, val model: String)

  /** What the car told in the running session, or null: not connected, no answer yet, or no model sent. */
  fun told(hub: CarDataHub): Told? {
    val model = live(hub, CarItem.MODEL) ?: return null
    return Told(live(hub, CarItem.MAKE), model)
  }

  /**
   * Id of the car to draw, or null if [car] is none of ours. Whole words only, so a Peugeot 2008 is no 208.
   * "Megane" and "Kuga" are enough by themselves, "208" needs its make; a make that contradicts the model never matches.
   */
  fun markerFor(car: Told): String? {
    val model = words(car.model)
    val make = words(car.make.orEmpty())
    // Some cars put the make into the model name.
    fun isMake(name: String) = name in make || name in model
    fun isMakeUnknown() = make.isEmpty()
    return when {
      "208" in model && isMake("peugeot") -> PositionMarker.CAR_PEUGEOT_208
      "megane" in model && (isMake("renault") || isMakeUnknown()) -> PositionMarker.CAR_RENAULT_MEGANE
      "kuga" in model && (isMake("ford") || isMakeUnknown()) -> PositionMarker.CAR_FORD_KUGA
      else -> null
    }
  }

  private fun live(hub: CarDataHub, item: CarItem): String? =
    hub.view(item).takeIf { it.state == CarItemState.LIVE }?.reading?.text

  private fun words(text: String): Set<String> =
    Normalizer.normalize(text, Normalizer.Form.NFD)
      .replace(Regex("\\p{Mn}+"), "")
      .lowercase(Locale.ROOT)
      .split(Regex("[^a-z0-9]+"))
      .filterTo(HashSet()) { it.isNotEmpty() }
}

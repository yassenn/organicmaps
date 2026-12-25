package app.scarpirates.fuel

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.scar.OfflinePois

/**
 * Emergency numbers of the country (always there, with no signal and no map) and the nearest
 * hospitals, clinics, pharmacies and police stations found in the offline map. A phone number
 * is shown only when the map has one. Tapping opens the dialler; nothing is ever called.
 */
class FuelSosFragment : FuelPage() {
  private val main = Handler(Looper.getMainLooper())
  private var places: List<MapPlace>? = null

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    render()
    findPlaces()
  }

  override fun onDestroyView() {
    main.removeCallbacksAndMessages(null)
    super.onDestroyView()
  }

  private fun render() {
    val context = context ?: return
    if (!hasView) return
    clear()
    val location = FuelCenter.lastLocation()
    val region = location?.let {
      try {
        MapManager.nativeFindCountry(it.latitude, it.longitude)
      } catch (_: Throwable) {
        null
      }
    }
    header(getString(R.string.fuel_sos_numbers))
    if (!EmergencyNumbers.isKnown(region)) note(getString(R.string.fuel_sos_unknown_country))
    for (set in EmergencyNumbers.forRegion(region)) {
      val country = FuelText.country(context, set.country)
      for (number in set.numbers) {
        row(FuelText.service(context, number), country, null, number.number) { dial(number.number) }
      }
    }
    note(getString(R.string.fuel_sos_dial_note))

    header(getString(R.string.fuel_sos_nearby))
    val found = places
    when {
      location == null -> {
        note(getString(R.string.fuel_waiting_location))
        button(getString(R.string.fuel_try_again)) {
          render()
          findPlaces()
        }
      }
      found == null -> note(getString(R.string.fuel_loading))
      found.isEmpty() -> note(getString(R.string.fuel_sos_none, FuelText.km(context, RADIUS_KM)))
      else -> for (place in found) {
        val km = FuelGeo.distanceM(location.latitude, location.longitude, place.lat, place.lon) / 1000.0
        val kind = FuelText.placeKind(context, place.kind)
        row(
          place.name.ifEmpty { kind },
          getString(R.string.fuel_sos_place_line, kind, FuelText.km(context, km)),
          if (place.open == OpenState.CLOSED) getString(R.string.fuel_closed) else null,
          place.phone.ifEmpty { getString(R.string.fuel_sos_no_phone) },
        ) { placeDialog(place, kind) }
      }
    }
  }

  private fun findPlaces() {
    val location = FuelCenter.lastLocation() ?: return
    val lat = location.latitude
    val lon = location.longitude
    busy(true)
    FuelCenter.worker.execute {
      val box = FuelGeo.box(lat, lon, RADIUS_KM * 1000.0)
      val kinds = OfflinePois.KIND_HOSPITAL or OfflinePois.KIND_CLINIC or OfflinePois.KIND_PHARMACY or OfflinePois.KIND_POLICE
      val found = try {
        OfflinePlaces.parse(OfflinePois.nativeFind(box[0], box[1], box[2], box[3], kinds, LIMIT))
      } catch (_: Throwable) {
        emptyList()
      }.filter { FuelGeo.distanceM(lat, lon, it.lat, it.lon) <= RADIUS_KM * 1000.0 }
        .sortedBy { FuelGeo.distanceM(lat, lon, it.lat, it.lon) }
      main.post {
        if (!hasView) return@post
        busy(false)
        places = found
        render()
      }
    }
  }

  private fun placeDialog(place: MapPlace, kind: String) {
    val context = context ?: return
    val lines = ArrayList<String>()
    lines.add(kind)
    if (place.hours.isNotEmpty()) lines.add(getString(R.string.fuel_hours_label, place.hours))
    lines.add(place.phone.ifEmpty { getString(R.string.fuel_sos_no_phone) })
    val name = place.name.ifEmpty { kind }
    val navigating = FuelCenter.routePolyline() != null
    val dialog = AlertDialog.Builder(context)
      .setTitle(name)
      .setMessage(lines.joinToString("\n"))
      .setNegativeButton(R.string.fuel_cancel, null)
      .setPositiveButton(if (navigating) R.string.fuel_add_stop else R.string.fuel_route_there) { _, _ ->
        val outcome = FuelStops.go(name, place.lat, place.lon)
        if (outcome == FuelStops.Outcome.FAILED) Toast.makeText(context, R.string.fuel_stop_failed, Toast.LENGTH_LONG).show()
        else activity?.finish()
      }
    val phone = firstPhone(place.phone)
    if (phone != null) dialog.setNeutralButton(getString(R.string.fuel_sos_call, phone)) { _, _ -> dial(phone) }
    dialog.show()
  }

  /** Opens the dialler with the number filled in. The driver presses call. */
  private fun dial(number: String) {
    try {
      startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    } catch (_: RuntimeException) {
      // No dialler on this device (a tablet): the number stays on screen to be read.
    }
  }

  private companion object {
    const val RADIUS_KM = 25.0
    const val LIMIT = 60

    /** The map may list several numbers; the first is dialled. */
    fun firstPhone(raw: String): String? =
      raw.split(';', ',').map { it.trim() }.firstOrNull { number -> number.count { it.isDigit() } >= 2 }
  }
}

package app.scarpirates.fuel

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Cheapest stations ahead on the route (or around the driver without one): the best three,
 * then the rest. Says plainly when prices are missing, old, typed in or not checked for reach.
 */
class FuelStationsFragment : FuelPage() {
  private val main = Handler(Looper.getMainLooper())
  private var shown: StationList? = null
  private var loads = 0

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    toolbarAction(R.string.fuel_action_refresh) { load(Refresh.MANUAL, false, null) }
    toolbarAction(R.string.fuel_action_settings) { FuelActivity.open(requireContext(), FuelActivity.PAGE_SETTINGS) }
  }

  override fun onStart() {
    super.onStart()
    // Saved prices first, at once; then a quiet update when one is due.
    load(Refresh.NONE, false) { load(Refresh.AUTO, false, null) }
  }

  override fun onStop() {
    main.removeCallbacksAndMessages(null)
    super.onStop()
  }

  private fun load(refresh: Refresh, allowLargeFile: Boolean, then: (() -> Unit)?) {
    val context = context?.applicationContext ?: return
    val input = StationSearch.input()
    if (input == null) {
      clear()
      note(getString(R.string.fuel_waiting_location))
      button(getString(R.string.fuel_try_again)) { load(refresh, allowLargeFile, then) }
      return
    }
    val load = ++loads
    busy(true)
    if (shown == null) {
      clear()
      note(getString(R.string.fuel_loading))
    }
    FuelCenter.worker.execute {
      val result = try {
        StationSearch.run(context, input, refresh, allowLargeFile)
      } catch (_: RuntimeException) {
        null
      }
      main.post {
        if (!hasView || load != loads) return@post
        busy(false)
        if (result != null) show(result)
        then?.invoke()
      }
    }
  }

  private fun show(list: StationList) {
    val context = context ?: return
    shown = list
    clear()
    val now = System.currentTimeMillis()
    val rank = list.rank
    val grade = FuelText.grade(context, list.grade)
    for (line in FuelText.listNotes(context, list, now)) note(line)
    if (list.largeFileNeeded) {
      note(getString(R.string.fuel_large_file_note, PriceRepository.FILE_SIZE_MB))
      button(getString(R.string.fuel_large_file_button, PriceRepository.FILE_SIZE_MB)) { confirmLargeFile() }
    }

    val top = rank.top(TOP)
    if (top.isNotEmpty()) {
      header(getString(if (rank.usedRoute) R.string.fuel_best_on_route else R.string.fuel_best_nearby, grade))
      for (row in top) stationRow(row, rank.usedRoute, now)
    }
    val rest = (rank.priced + rank.unpriced).filter { it !in top }.take(MORE)
    if (rest.isNotEmpty()) {
      header(getString(R.string.fuel_more_stations))
      for (row in rest) stationRow(row, rank.usedRoute, now)
    }
    if (top.isEmpty() && rest.isEmpty()) {
      if (rank.excluded.isEmpty()) note(getString(R.string.fuel_none_found))
      else {
        header(getString(R.string.fuel_closed_or_far))
        for (row in rank.excluded.take(MORE)) stationRow(row, rank.usedRoute, now)
      }
    }
    if (list.pricesAsOfMs != null) note(getString(R.string.fuel_credit, PriceRepository.CREDIT))
  }

  private fun stationRow(row: RankedStation, usedRoute: Boolean, now: Long) {
    val context = context ?: return
    row(
      FuelText.stationName(context, row.station),
      FuelText.stationWhere(context, row, usedRoute),
      FuelText.stationNotes(context, row, now),
      FuelText.stationPrice(context, row),
    ) { stationDialog(row) }
  }

  private fun stationDialog(row: RankedStation) {
    val context = context ?: return
    val station = row.station
    val lines = ArrayList<String>()
    val address = listOf(station.address, station.town).filter { it.isNotEmpty() }.joinToString(", ")
    if (address.isNotEmpty()) lines.add(address)
    if (station.hours.isNotEmpty()) lines.add(getString(R.string.fuel_hours_label, station.hours))
    lines.add(FuelText.stationPrice(context, row))
    val navigating = FuelCenter.routePolyline() != null
    val dialog = AlertDialog.Builder(context)
      .setTitle(FuelText.stationName(context, station))
      .setMessage(lines.joinToString("\n"))
      .setNegativeButton(R.string.fuel_cancel, null)
      .setPositiveButton(if (navigating) R.string.fuel_add_stop else R.string.fuel_route_there) { _, _ -> addStop(station) }
    // An official price is never typed over; anything else the driver may correct.
    if (row.price == null || station.userPrice) dialog.setNeutralButton(R.string.fuel_enter_price) { _, _ -> askPrice(station) }
    dialog.show()
  }

  private fun addStop(station: FuelStation) {
    val context = context ?: return
    val outcome = FuelStops.go(FuelText.stationName(context, station), station.lat, station.lon)
    Toast.makeText(
      context,
      when (outcome) {
        FuelStops.Outcome.STOP_ADDED -> R.string.fuel_stop_added
        FuelStops.Outcome.STOP_ADDED_PLANNING -> R.string.fuel_stop_added_planning
        FuelStops.Outcome.ROUTE_STARTED -> R.string.fuel_route_started
        FuelStops.Outcome.FAILED -> R.string.fuel_stop_failed
      },
      Toast.LENGTH_LONG,
    ).show()
    if (outcome != FuelStops.Outcome.FAILED) activity?.finish()
  }

  private fun askPrice(station: FuelStation) {
    val context = context ?: return
    val list = shown ?: return
    val input = EditText(context)
    input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    input.hint = getString(R.string.fuel_enter_price_hint)
    AlertDialog.Builder(context)
      .setTitle(getString(R.string.fuel_enter_price_title, FuelText.grade(context, list.grade)))
      .setView(input)
      .setNegativeButton(R.string.fuel_cancel, null)
      .setPositiveButton(R.string.fuel_save) { _, _ ->
        val price = input.text.toString().trim().replace(',', '.').toDoubleOrNull()
        val currency = station.currency.ifEmpty { EmergencyNumbers.currencyFor(list.region) }
        savePrice(station, list.grade, price, currency)
      }
      .show()
  }

  private fun savePrice(station: FuelStation, grade: FuelGrade, price: Double?, currency: String) {
    val context = context ?: return
    if (price == null || !price.isFinite() || price <= 0.0) {
      Toast.makeText(context, R.string.fuel_price_invalid, Toast.LENGTH_LONG).show()
      return
    }
    FuelCenter.worker.execute {
      val saved = try {
        FuelCenter.userPrices()?.put(station.lat, station.lon, grade, price, currency, System.currentTimeMillis()) == true
      } catch (_: RuntimeException) {
        false
      }
      main.post {
        if (!hasView) return@post
        if (saved) load(Refresh.NONE, false, null)
        else Toast.makeText(requireContext(), R.string.fuel_price_invalid, Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun confirmLargeFile() {
    val context = context ?: return
    if (FuelNet.isUnmetered(context)) {
      load(Refresh.MANUAL, true, null)
      return
    }
    AlertDialog.Builder(context)
      .setMessage(getString(R.string.fuel_large_file_confirm, PriceRepository.FILE_SIZE_MB))
      .setNegativeButton(R.string.fuel_cancel, null)
      .setPositiveButton(R.string.fuel_download) { _, _ -> load(Refresh.MANUAL, true, null) }
      .show()
  }

  private companion object {
    const val TOP = 3
    const val MORE = 40
  }
}

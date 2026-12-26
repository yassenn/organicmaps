package app.scarpirates.fuel.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.scarpirates.fuel.CarDataHub
import app.scarpirates.fuel.CarItem
import app.scarpirates.fuel.CarPermissions
import app.scarpirates.fuel.FuelCenter
import app.scarpirates.fuel.FuelStops
import app.scarpirates.fuel.FuelText
import app.scarpirates.fuel.PriceRepository
import app.scarpirates.fuel.R
import app.scarpirates.fuel.RankedStation
import app.scarpirates.fuel.Refresh
import app.scarpirates.fuel.StationList
import app.scarpirates.fuel.StationSearch

/** Opens the car's own place screen for a station when there is no route to add a stop to. */
fun interface PlaceOpener {
  fun open(place: MapObject)
}

private fun header(carContext: CarContext, title: Int): Header =
  Header.Builder().setStartHeaderAction(Action.BACK).setTitle(carContext.getString(title)).build()

private fun listLimit(carContext: CarContext): Int = try {
  carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
} catch (_: RuntimeException) {
  6
}

/** Redraws a screen when car data changes, at most every [EVERY_MS]: hosts throttle faster updates. */
private class HubRefresher(private val screen: Screen) : DefaultLifecycleObserver {
  private val handler = Handler(Looper.getMainLooper())
  private var queued = false
  private val listener = CarDataHub.Listener {
    handler.post {
      if (!queued) {
        queued = true
        handler.postDelayed({
          queued = false
          screen.invalidate()
        }, EVERY_MS)
      }
    }
  }

  override fun onStart(owner: LifecycleOwner) {
    FuelCenter.hub.addListener(listener)
  }

  override fun onStop(owner: LifecycleOwner) {
    FuelCenter.hub.removeListener(listener)
    handler.removeCallbacksAndMessages(null)
    queued = false
  }

  private companion object {
    const val EVERY_MS = 3_000L
  }
}

/** "Car & fuel" on the car screen: the fuel level, the stations list and the car data. */
class CarFuelScreen(carContext: CarContext, private val placeOpener: PlaceOpener?) : Screen(carContext) {
  init {
    lifecycle.addObserver(HubRefresher(this))
  }

  override fun onGetTemplate(): Template {
    val items = ItemList.Builder()
    val level = FuelText.level(carContext, FuelCenter.currentReading())
    items.addItem(
      Row.Builder()
        .setTitle(carContext.getString(R.string.fuel_title_stations))
        .addText(level.ifEmpty { carContext.getString(R.string.fuel_range_unknown) })
        .setBrowsable(true)
        .setOnClickListener { screenManager.push(CarStationsScreen(carContext, placeOpener)) }
        .build(),
    )
    items.addItem(
      Row.Builder()
        .setTitle(carContext.getString(R.string.fuel_title_car))
        .setBrowsable(true)
        .setOnClickListener { screenManager.push(CarDataScreen(carContext)) }
        .build(),
    )
    if (CarPermissions.missing(carContext).isNotEmpty()) {
      items.addItem(
        Row.Builder()
          .setTitle(carContext.getString(R.string.fuel_car_allow))
          .addText(carContext.getString(R.string.fuel_car_allow_on_phone))
          .setOnClickListener(ParkedOnlyOnClickListener.create { FuelCarSession.current?.askPermissions() })
          .build(),
      )
    }
    return ListTemplate.Builder()
      .setHeader(header(carContext, R.string.fuel_car_and_fuel))
      .setSingleList(items.build())
      .build()
  }
}

/** Car data by group; each group opens its values. Groups keep every list inside the host's limit. */
class CarDataScreen(carContext: CarContext) : Screen(carContext) {
  override fun onGetTemplate(): Template {
    val items = ItemList.Builder()
    for (section in SECTIONS) {
      items.addItem(
        Row.Builder()
          .setTitle(carContext.getString(section.title))
          .setBrowsable(true)
          .setOnClickListener { screenManager.push(CarDataSectionScreen(carContext, section)) }
          .build(),
      )
    }
    val hub = FuelCenter.hub
    val template = ListTemplate.Builder().setHeader(header(carContext, R.string.fuel_title_car))
    if (hub.isConnected && !hub.isHostSupported) {
      template.addSectionedList(SectionedItemList.create(items.build(), carContext.getString(R.string.fuel_car_old_host)))
    } else {
      template.setSingleList(items.build())
    }
    return template.build()
  }

  class Section(val title: Int, val items: List<CarItem>)

  companion object {
    val SECTIONS = listOf(
      Section(R.string.fuel_car_section_energy, listOf(CarItem.FUEL_PERCENT, CarItem.BATTERY_PERCENT, CarItem.ENERGY_LOW, CarItem.RANGE)),
      Section(R.string.fuel_car_section_car, listOf(CarItem.MAKE, CarItem.MODEL, CarItem.YEAR, CarItem.FUEL_TYPES, CarItem.EV_CONNECTORS)),
      Section(
        R.string.fuel_car_section_driving,
        listOf(CarItem.SPEED_RAW, CarItem.SPEED_DISPLAY, CarItem.ODOMETER, CarItem.TOLL_CARD, CarItem.EV_PORT_OPEN, CarItem.EV_PORT_CONNECTED),
      ),
      Section(R.string.fuel_car_section_sensors, listOf(CarItem.COMPASS, CarItem.ACCELEROMETER, CarItem.GYROSCOPE, CarItem.CAR_LOCATION)),
    )
  }
}

/** The values of one group: the value, or why there is none; last-known values with their age. */
class CarDataSectionScreen(carContext: CarContext, private val section: CarDataScreen.Section) : Screen(carContext) {
  init {
    lifecycle.addObserver(HubRefresher(this))
  }

  override fun onGetTemplate(): Template {
    val items = ItemList.Builder()
    val hub = FuelCenter.hub
    for (item in section.items.take(listLimit(carContext))) {
      items.addItem(
        Row.Builder()
          .setTitle(FuelText.carLabel(carContext, item))
          .addText(FuelText.carValue(carContext, hub.view(item)))
          .build(),
      )
    }
    return ListTemplate.Builder().setHeader(header(carContext, section.title)).setSingleList(items.build()).build()
  }
}

/**
 * Cheapest stations ahead, the same ranking as on the phone. A tap adds the station as a stop
 * (guidance carries on) or, with no route, opens it as a destination.
 */
class CarStationsScreen(carContext: CarContext, private val placeOpener: PlaceOpener?) : Screen(carContext) {
  private val main = Handler(Looper.getMainLooper())
  private var list: StationList? = null
  private var loading = false
  private var noPosition = false
  private var alive = true

  init {
    lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onCreate(owner: LifecycleOwner) {
        // Saved prices at once, then a quiet update when one is due.
        load(Refresh.NONE) { load(Refresh.AUTO, null) }
      }

      override fun onDestroy(owner: LifecycleOwner) {
        alive = false
        main.removeCallbacksAndMessages(null)
      }
    })
  }

  private fun load(refresh: Refresh, then: (() -> Unit)?) {
    val input = StationSearch.input()
    if (input == null) {
      noPosition = true
      invalidate()
      return
    }
    noPosition = false
    loading = true
    val appContext = carContext.applicationContext
    FuelCenter.executorFor(refresh).execute {
      val result = try {
        // The large file is never fetched from the car screen unless the phone is on Wi-Fi.
        StationSearch.run(appContext, input, refresh, false)
      } catch (_: RuntimeException) {
        null
      }
      main.post {
        if (!alive) return@post
        loading = false
        if (result != null) list = result
        invalidate()
        then?.invoke()
      }
    }
    if (list == null) invalidate()
  }

  override fun onGetTemplate(): Template = try {
    stationsTemplate()
  } catch (_: RuntimeException) {
    // A host that rejects the list must not take the car screen down with it.
    message(R.string.fuel_none_found)
  }

  private fun message(text: Int): Template = ListTemplate.Builder()
    .setHeader(header(carContext, R.string.fuel_title_stations))
    .setSingleList(ItemList.Builder().setNoItemsMessage(carContext.getString(text)).build())
    .build()

  private fun stationsTemplate(): Template {
    val template = ListTemplate.Builder().setHeader(header(carContext, R.string.fuel_title_stations))
    val shown = list
    if (shown == null) {
      if (noPosition || !loading) {
        template.setSingleList(ItemList.Builder().setNoItemsMessage(carContext.getString(R.string.fuel_waiting_location)).build())
      } else {
        template.setLoading(true)
      }
      return template.build()
    }
    val rank = shown.rank
    val now = System.currentTimeMillis()
    val limit = listLimit(carContext)
    var rows = (rank.priced + rank.unpriced).take(limit)
    if (rows.isEmpty()) rows = rank.excluded.take(limit)
    // A sectioned list may not be empty.
    if (rows.isEmpty()) return message(R.string.fuel_none_found)
    val items = ItemList.Builder()
    for (row in rows) items.addItem(stationRow(row, rank.usedRoute, now))
    template.addSectionedList(SectionedItemList.create(items.build(), sectionTitle(shown, now)))
    template.setActionStrip(
      ActionStrip.Builder().addAction(
        Action.Builder()
          .setTitle(carContext.getString(R.string.fuel_action_refresh))
          .setOnClickListener { load(Refresh.MANUAL, null) }
          .build(),
      ).build(),
    )
    return template.build()
  }

  /** One line above the list: what it is, or the most important thing missing from it. */
  private fun sectionTitle(shown: StationList, now: Long): String {
    val grade = FuelText.grade(carContext, shown.grade)
    val asOf = shown.pricesAsOfMs
    var title = when {
      shown.pricesUnavailable -> carContext.getString(R.string.fuel_prices_unavailable)
      shown.noPriceSource -> carContext.getString(R.string.fuel_no_price)
      asOf != null && now - asOf > PriceRepository.OLD_PRICE_MS ->
        carContext.getString(R.string.fuel_prices_as_of_old, FuelText.dateTime(asOf), FuelText.age(carContext, now - asOf))
      else -> carContext.getString(if (shown.rank.usedRoute) R.string.fuel_best_on_route else R.string.fuel_best_nearby, grade)
    }
    if (shown.rank.rangeUnknown) title += " · " + carContext.getString(R.string.fuel_range_unknown_short)
    return title
  }

  private fun stationRow(row: RankedStation, usedRoute: Boolean, now: Long): Row {
    val name = FuelText.stationName(carContext, row.station)
    // The name alone is the title: a title that changes with every price update would count
    // as a new screen against the host's limit instead of a refresh.
    val builder = Row.Builder()
      .setTitle(name)
      .addText(FuelText.stationPrice(carContext, row) + " · " + FuelText.stationWhere(carContext, row, usedRoute))
    val notes = FuelText.stationNotes(carContext, row, now)
    if (notes.isNotEmpty()) builder.addText(notes)
    builder.setOnClickListener { pick(row, name) }
    return builder.build()
  }

  private fun pick(row: RankedStation, name: String) {
    val station = row.station
    if (FuelCenter.routePolyline() == null && placeOpener != null) {
      try {
        placeOpener.open(MapObject.createMapObject(MapObject.POI, name, "", station.lat, station.lon))
        return
      } catch (_: RuntimeException) {
      }
    }
    val outcome = FuelStops.go(name, station.lat, station.lon)
    CarToast.makeText(carContext, carContext.getString(FuelStops.message(outcome)), CarToast.LENGTH_LONG).show()
    when (outcome) {
      // Opened over the guidance screen: step back to it. Popping further would end guidance.
      FuelStops.Outcome.STOP_ADDED -> screenManager.pop()
      FuelStops.Outcome.STOP_ADDED_PLANNING, FuelStops.Outcome.ROUTE_STARTED -> screenManager.popToRoot()
      FuelStops.Outcome.FAILED -> Unit
    }
  }
}

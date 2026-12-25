package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlacesTest {
  private fun flat(vararg places: List<String>): Array<String> = places.flatMap { it }.toTypedArray()

  @Test
  fun readsPlacesFromTheMapAnswer() {
    val places = OfflinePlaces.parse(
      flat(
        listOf("fuel", "35.759500", "-5.834000", " Afriquia ", "", "24/7", "Afriquia", "open"),
        listOf("hospital", "35.770000", "-5.810000", "Hôpital Mohammed V", "+212 539 000000", "", "", "unknown"),
      ),
    )
    assertEquals(2, places.size)
    assertEquals(MapPlace.Kind.FUEL, places[0].kind)
    assertEquals("Afriquia", places[0].name)
    assertEquals(OpenState.OPEN, places[0].open)
    assertEquals("+212 539 000000", places[1].phone)
    assertEquals(OpenState.UNKNOWN, places[1].open)
  }

  @Test
  fun dropsBrokenRowsAndIgnoresATail() {
    val places = OfflinePlaces.parse(
      flat(
        listOf("fuel", "0.000000", "0.000000", "Null island", "", "", "", "open"),
        listOf("fuel", "abc", "-5.8", "Bad latitude", "", "", "", "open"),
        listOf("castle", "35.7", "-5.8", "Not a kind we show", "", "", "", "open"),
        listOf("police", "35.7", "-5.8", "Sûreté", "", "", "", "closed"),
      ) + arrayOf("fuel", "35.7"),
    )
    assertEquals(1, places.size)
    assertEquals(MapPlace.Kind.POLICE, places[0].kind)
    assertEquals(OpenState.CLOSED, places[0].open)
    assertTrue(OfflinePlaces.parse(null).isEmpty())
  }

  @Test
  fun aMapStationNeverCarriesAPrice() {
    val place = MapPlace(MapPlace.Kind.FUEL, 35.7595, -5.834, "", "", "Mo-Su 06:00-22:00", "Shell", OpenState.CLOSED)
    val station = OfflinePlaces.toStation(place, "MAD")
    assertTrue(station.prices.isEmpty())
    assertEquals("Shell", station.name)
    assertEquals("MAD", station.currency)
    assertEquals(StationSource.OFFLINE_MAP, station.source)
    assertEquals(OpenState.CLOSED, station.mapOpenState)
    assertEquals(HoursFormat.OSM, station.hoursFormat)
  }

  @Test
  fun aMapStationOnTopOfAPricedOneIsNotListedTwice() {
    val priced = listOf(station("es:1", 36.1300, -5.4500, diesel = 1.40))
    val same = OfflinePlaces.toStation(MapPlace(MapPlace.Kind.FUEL, 36.1303, -5.4502, "Same", "", "", "", OpenState.UNKNOWN), "EUR")
    val other = OfflinePlaces.toStation(MapPlace(MapPlace.Kind.FUEL, 36.1400, -5.4500, "Other", "", "", "", OpenState.UNKNOWN), "EUR")
    val merged = OfflinePlaces.merge(priced, listOf(same, other))
    assertEquals(listOf("es:1", other.id), merged.map { it.id })
    assertEquals(listOf(same, other), OfflinePlaces.merge(emptyList(), listOf(same, other)))
  }

  @Test
  fun routeAheadStartsAtTheNearestPointAndStopsAtTheLimit() {
    // A road due north, one point every 0.1 degree (about 11 km).
    val route = DoubleArray(40) { i -> if (i % 2 == 0) 36.0 + (i / 2) * 0.1 else -5.0 }
    val ahead = OfflinePlaces.routeAhead(36.52, -5.0, route, 30.0)
    assertEquals(36.5, ahead[0], 1e-9)
    val lastLat = ahead[ahead.size - 2]
    assertTrue("stops about 30 km on, got $lastLat", lastLat in 36.75..36.85)
  }

  @Test
  fun boxesCoverTheRouteAheadWithPadding() {
    val route = DoubleArray(40) { i -> if (i % 2 == 0) 36.0 + (i / 2) * 0.1 else -5.0 }
    val boxes = OfflinePlaces.boxes(36.0, -5.0, route, 100.0, 3.0, 25.0)
    assertTrue(boxes.size in 3..6)
    // A station 2 km east of the road, 60 km ahead, is inside one of them.
    val lat = 36.54
    val lon = -5.0 + 2.0 / (111.0 * Math.cos(Math.toRadians(lat)))
    assertTrue(boxes.any { lat >= it[0] && lat <= it[2] && lon >= it[1] && lon <= it[3] })
    // Nothing reaches far behind the driver or far beyond the limit.
    assertTrue(boxes.all { it[0] > 35.9 && it[2] < 37.2 })
  }

  @Test
  fun withoutARouteOneBoxAroundThePosition() {
    val boxes = OfflinePlaces.boxes(35.76, -5.83, null, 150.0, 3.0, 25.0)
    assertEquals(1, boxes.size)
    assertTrue(boxes[0][0] < 35.76 - 0.2 && boxes[0][2] > 35.76 + 0.2)
  }
}

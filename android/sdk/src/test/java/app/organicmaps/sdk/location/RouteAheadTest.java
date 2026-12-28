package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import org.junit.Test;

public class RouteAheadTest
{
  private static final double LAT = 41.4;
  private static final double LON = 2.1;

  /** @param parts {bearing, length, isTunnel} each */
  @NonNull
  private static RouteAhead route(double[]... parts)
  {
    final double[] values = new double[3 * (parts.length + 1)];
    values[0] = LAT;
    values[1] = LON;
    for (int i = 0; i < parts.length; ++i)
    {
      final double angle = Math.toRadians(parts[i][0]);
      values[3 * i + 2] = parts[i][2];
      values[3 * i + 3] = Geo.moveLat(values[3 * i], parts[i][1] * Math.cos(angle));
      values[3 * i + 4] = Geo.moveLon(values[3 * i + 3], values[3 * i + 1], parts[i][1] * Math.sin(angle));
    }
    final RouteAhead route = RouteAhead.parse(values);
    assertNotNull(route);
    return route;
  }

  @Test
  public void nothingIsNotALine()
  {
    assertNull(RouteAhead.parse(new double[0]));
    assertNull(RouteAhead.parse(new double[] {LAT, LON, 0}));
    assertNull(RouteAhead.parse(new double[] {LAT, LON, 0, LAT, LON, 0}));
  }

  @Test
  public void directionsGoOnInASpiral()
  {
    final RouteAhead route = route(new double[] {0, 100, 0}, new double[] {120, 100, 0}, new double[] {240, 100, 0},
                                   new double[] {0, 100, 0}, new double[] {120, 100, 0});
    assertEquals(500, route.length(), 1);
    assertEquals(0, route.bearingAt(50), 0.1);
    assertEquals(360, route.bearingAt(350), 0.1);
    assertEquals(480, route.bearingAt(450), 0.1);
    assertEquals(0, route.bearingError(100, 50, 150), 0.1);
    assertEquals(30, route.bearingError(150, 50, 150), 0.1);
    assertEquals(200, route.findBearing(240, 10, 50, 0, 500), 1);
    // Between two directions it is in the corner.
    assertEquals(200, route.findBearing(180, 10, 50, 0, 500), 1);
    assertTrue(Double.isNaN(route.findBearing(-60, 10, 50, 0, 500)));
  }

  @Test
  public void placesOnTheRoute()
  {
    final RouteAhead route = route(new double[] {0, 100, 0}, new double[] {90, 100, 0});
    final double lat = Geo.moveLat(LAT, 90);
    final RouteAhead.Projection place = route.project(lat, Geo.moveLon(lat, LON, 50), Double.NaN, 0, 0, 200);
    assertEquals(150, place.alongM, 0.5);
    assertEquals(10, place.distanceM, 0.5);
    assertEquals(lat, route.pointAt(90)[0], 1e-6);
  }

  @Test
  public void tunnelsCloseToEachOtherAreOne()
  {
    final RouteAhead route = route(new double[] {0, 400, 0}, new double[] {0, 500, 1}, new double[] {0, 100, 0},
                                   new double[] {0, 300, 1}, new double[] {0, 1000, 0}, new double[] {0, 200, 1});
    assertTrue(Double.isNaN(route.tunnelEnd(0, 300, 150)));
    assertEquals(1300, route.tunnelEnd(200, 300, 150), 1);
    assertEquals(900, route.tunnelEnd(200, 300, 50), 1);
    assertTrue(Double.isNaN(route.tunnelEnd(1500, 300, 150)));
    assertTrue(Double.isInfinite(route.tunnelEnd(2400, 300, 150)));
  }
}

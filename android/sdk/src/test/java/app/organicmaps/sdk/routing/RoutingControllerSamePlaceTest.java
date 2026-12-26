package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// The core decides which plans are refused, see RoutingManager_*SameNeighbouringPoints and *RoundTrip* in map_tests.
// Here is only which message a refused plan gets.
public class RoutingControllerSamePlaceTest
{
  private static boolean hasStops(RouteMarkType... types)
  {
    final RouteMarkData[] points = new RouteMarkData[types.length];
    for (int i = 0; i < types.length; i++)
      points[i] = new RouteMarkData("", "", types[i], 0, true, false, false, 41.39, 2.17);
    return RoutingController.hasStops(points);
  }

  @Test
  public void startAndDestinationAloneHaveNoStops()
  {
    assertFalse(hasStops(RouteMarkType.Start, RouteMarkType.Finish));
  }

  @Test
  public void anyStopCountsEvenWithoutAStart()
  {
    assertTrue(hasStops(RouteMarkType.Start, RouteMarkType.Intermediate, RouteMarkType.Finish));
    assertTrue(hasStops(RouteMarkType.Intermediate, RouteMarkType.Finish));
  }
}

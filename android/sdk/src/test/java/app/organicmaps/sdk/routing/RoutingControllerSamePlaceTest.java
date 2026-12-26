package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RoutingControllerSamePlaceTest
{
  private static final double[] A = {41.39, 2.17};
  private static final double[] B = {41.40, 2.18};
  private static final double[] C = {41.41, 2.16};

  // The first place is the start, the last one is the destination, the others are stops.
  private static RouteMarkData[] plan(double[]... places)
  {
    final RouteMarkData[] points = new RouteMarkData[places.length];
    for (int i = 0; i < places.length; i++)
    {
      final RouteMarkType type = i == 0                 ? RouteMarkType.Start
                               : i == places.length - 1 ? RouteMarkType.Finish
                                                        : RouteMarkType.Intermediate;
      points[i] = new RouteMarkData("Picked as " + i, "", type, Math.max(0, i - 1), true, i == 0, false, places[i][0],
                                    places[i][1]);
    }
    return points;
  }

  private static boolean isRefused(double[]... places)
  {
    return RoutingController.hasSamePlaceTwiceInARow(plan(places));
  }

  @Test
  public void sameStartAndDestinationWithoutStopsIsRefused()
  {
    assertTrue(isRefused(A, A));
    // Stored route points go through mercator and back.
    assertTrue(isRefused(A, new double[] {A[0] + 1e-12, A[1] - 1e-12}));
  }

  @Test
  public void roundTripWithAStopIsNotRefused()
  {
    assertFalse(isRefused(A, B, A));
  }

  @Test
  public void roundTripIsRefusedOnceItsOnlyStopIsDeleted()
  {
    assertFalse(isRefused(A, B, A));
    assertTrue(isRefused(A, A));
  }

  @Test
  public void randomDriveIsNotRefusedAfterAnyOfItsStops()
  {
    assertFalse(isRefused(A, B, A));
    assertFalse(isRefused(A, B, C, A));
  }

  @Test
  public void sameNeighboursAreRefusedAnywhereInThePlan()
  {
    assertTrue(isRefused(A, A, B));
    assertTrue(isRefused(A, B, B));
    assertTrue(isRefused(A, B, B, C));
    // Reordering a plan that visits B twice.
    assertFalse(isRefused(A, B, C, B));
    assertTrue(isRefused(A, C, B, B));
  }

  @Test
  public void differentOrMissingPlacesAreNotRefused()
  {
    assertFalse(isRefused());
    assertFalse(isRefused(A));
    assertFalse(isRefused(A, B));
    // About one metre away in each direction.
    assertFalse(isRefused(A, new double[] {A[0] + 1e-5, A[1]}));
    assertFalse(isRefused(A, new double[] {A[0], A[1] + 1e-5}));
  }
}

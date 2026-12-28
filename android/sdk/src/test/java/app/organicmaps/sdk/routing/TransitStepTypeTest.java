package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import app.organicmaps.sdk.R;
import org.junit.Test;

public class TransitStepTypeTest
{
  @Test
  public void coreTypesKeepTheirOrder()
  {
    // The numbers are those of the core TransitType enum (map/transit/transit_display.hpp).
    assertEquals(TransitStepType.INTERMEDIATE_POINT, TransitStepType.fromCore(0));
    assertEquals(TransitStepType.PEDESTRIAN, TransitStepType.fromCore(1));
    assertEquals(TransitStepType.SUBWAY, TransitStepType.fromCore(2));
    assertEquals(TransitStepType.TRAIN, TransitStepType.fromCore(3));
    assertEquals(TransitStepType.LIGHT_RAIL, TransitStepType.fromCore(4));
    assertEquals(TransitStepType.TRAM, TransitStepType.fromCore(6));
    assertEquals(TransitStepType.BUS, TransitStepType.fromCore(7));
    assertEquals(TransitStepType.FERRY, TransitStepType.fromCore(8));
    assertEquals(TransitStepType.TROLLEYBUS, TransitStepType.fromCore(12));
    assertEquals(TransitStepType.WATER_SERVICE, TransitStepType.fromCore(14));
    assertEquals(TransitStepType.UNKNOWN, TransitStepType.fromCore(15));
  }

  @Test
  public void typeOutsideTheEnumIsUnknown()
  {
    assertEquals(TransitStepType.UNKNOWN, TransitStepType.fromCore(-1));
    assertEquals(TransitStepType.UNKNOWN, TransitStepType.fromCore(1000));
  }

  @Test
  public void vehiclesHaveFittingIcons()
  {
    assertEquals(R.drawable.ic_20px_route_planning_metro, TransitStepType.SUBWAY.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_train, TransitStepType.TRAIN.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_lightrail, TransitStepType.LIGHT_RAIL.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_tram, TransitStepType.TRAM.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_bus, TransitStepType.BUS.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_bus, TransitStepType.TROLLEYBUS.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_ferry, TransitStepType.FERRY.getDrawable());
    assertEquals(R.drawable.ic_20px_route_planning_transit_other, TransitStepType.UNKNOWN.getDrawable());
    assertNotEquals(TransitStepType.BUS.getDrawable(), TransitStepType.FERRY.getDrawable());
  }
}

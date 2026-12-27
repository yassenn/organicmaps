package app.organicmaps.sdk.routing;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.R;

public enum TransitStepType
{
  // The order must match the core TransitType enum (map/transit/transit_display.hpp),
  // except RULER which is created on the Java side only.
  // A specific icon for different intermediate points is calculated dynamically in TransitStepView.
  INTERMEDIATE_POINT(R.drawable.ic_20px_route_planning_walk),
  PEDESTRIAN(R.drawable.ic_20px_route_planning_walk),
  SUBWAY(R.drawable.ic_20px_route_planning_metro),
  TRAIN(R.drawable.ic_20px_route_planning_train),
  LIGHT_RAIL(R.drawable.ic_20px_route_planning_lightrail),
  MONORAIL(R.drawable.ic_20px_route_planning_monorail),
  TRAM(R.drawable.ic_20px_route_planning_tram),
  BUS(R.drawable.ic_20px_route_planning_bus),
  FERRY(R.drawable.ic_20px_route_planning_ferry),
  CABLE_TRAM(R.drawable.ic_20px_route_planning_tram),
  AERIAL_LIFT(R.drawable.ic_20px_route_planning_transit_other),
  FUNICULAR(R.drawable.ic_20px_route_planning_lightrail),
  TROLLEYBUS(R.drawable.ic_20px_route_planning_bus),
  AIR_SERVICE(R.drawable.ic_20px_route_planning_transit_other),
  WATER_SERVICE(R.drawable.ic_20px_route_planning_ferry),
  UNKNOWN(R.drawable.ic_20px_route_planning_transit_other),
  RULER(R.drawable.ic_ruler_route);

  @DrawableRes
  private final int mDrawable;

  TransitStepType(@DrawableRes int drawable)
  {
    mDrawable = drawable;
  }

  /// Never fails: a type this enum doesn't have is UNKNOWN.
  @NonNull
  public static TransitStepType fromCore(int type)
  {
    final TransitStepType[] types = values();
    return type >= 0 && type < types.length ? types[type] : UNKNOWN;
  }

  @DrawableRes
  public int getDrawable()
  {
    return mDrawable;
  }
}

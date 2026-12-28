package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The part of the route around the car as a measured line, with its directions and tunnels. Distances are in meters.
 */
final class RouteAhead
{
  /** Shorter pieces have no direction worth comparing with. */
  private static final double MIN_SEGMENT_M = 2;
  private static final double END_SLACK_M = 50;
  private static final int VALUES_PER_POINT = 3;

  private final int mSegments;
  private final double[] mLats;
  private final double[] mLons;
  /** From the beginning to each point. */
  private final double[] mDistances;
  /**
   * Direction of each segment in degrees clockwise from the north. Not wrapped at 360, so the difference of two is how
   * far the road turns between them, also in a spiral.
   */
  private final double[] mBearings;
  private final boolean[] mTunnels;

  static final class Projection
  {
    final double alongM;
    final double distanceM;

    Projection(double alongM, double distanceM)
    {
      this.alongM = alongM;
      this.distanceM = distanceM;
    }
  }

  /** @param values [lat, lon, isTunnel, ...], see Framework.nativeGetRouteAhead(). Null if that is not a line. */
  @Nullable
  static RouteAhead parse(@NonNull double[] values)
  {
    final int count = values.length / VALUES_PER_POINT;
    if (count < 2)
      return null;
    final RouteAhead route = new RouteAhead(values, count);
    return route.mSegments > 0 ? route : null;
  }

  private RouteAhead(@NonNull double[] values, int count)
  {
    mLats = new double[count];
    mLons = new double[count];
    mDistances = new double[count];
    mBearings = new double[count];
    mTunnels = new boolean[count];

    int last = 0;
    mLats[0] = values[0];
    mLons[0] = values[1];
    boolean isTunnel = false;
    for (int i = 1; i < count; ++i)
    {
      isTunnel |= values[VALUES_PER_POINT * (i - 1) + 2] != 0;
      final double lat = values[VALUES_PER_POINT * i];
      final double lon = values[VALUES_PER_POINT * i + 1];
      final double length = Geo.distance(mLats[last], mLons[last], lat, lon);
      if (length < MIN_SEGMENT_M)
        continue;
      final double bearing = Geo.bearing(mLats[last], mLons[last], lat, lon);
      mBearings[last] = last == 0 ? bearing : mBearings[last - 1] + Geo.turn(mBearings[last - 1], bearing);
      mTunnels[last] = isTunnel;
      isTunnel = false;
      ++last;
      mLats[last] = lat;
      mLons[last] = lon;
      mDistances[last] = mDistances[last - 1] + length;
    }
    mSegments = last;
  }

  double length()
  {
    return mDistances[mSegments];
  }

  private int segmentAt(double alongM)
  {
    int from = 0;
    int to = mSegments - 1;
    while (from < to)
    {
      final int middle = (from + to + 1) >>> 1;
      if (mDistances[middle] <= alongM)
        from = middle;
      else
        to = middle - 1;
    }
    return from;
  }

  /** @return {lat, lon} */
  @NonNull
  double[] pointAt(double alongM)
  {
    final int i = segmentAt(alongM);
    final double part = Geo.clamp((alongM - mDistances[i]) / (mDistances[i + 1] - mDistances[i]), 0, 1);
    return new double[] {mLats[i] + (mLats[i + 1] - mLats[i]) * part, mLons[i] + (mLons[i + 1] - mLons[i]) * part};
  }

  /** Not wrapped at 360. */
  double bearingAt(double alongM)
  {
    return mBearings[segmentAt(alongM)];
  }

  /** @return how many degrees the direction is outside of all the directions the road has between the two places. */
  double bearingError(double bearing, double fromM, double toM)
  {
    double min = Double.MAX_VALUE;
    double max = -Double.MAX_VALUE;
    final int to = segmentAt(toM);
    for (int i = segmentAt(fromM); i <= to; ++i)
    {
      min = Math.min(min, mBearings[i]);
      max = Math.max(max, mBearings[i]);
    }
    return Math.max(0, Math.max(min - bearing, bearing - max));
  }

  /**
   * @return the place closest to alongM, between the two distances, where the road has this direction or turns through
   *     it, or NaN if there is none.
   */
  double findBearing(double bearing, double maxError, double alongM, double fromM, double toM)
  {
    double best = Double.NaN;
    final int to = segmentAt(toM);
    for (int i = segmentAt(fromM); i <= to; ++i)
    {
      final double place;
      if (Math.abs(mBearings[i] - bearing) <= maxError)
        place = Geo.clamp(Geo.clamp(alongM, mDistances[i], mDistances[i + 1]), fromM, toM);
      else if (i > 0 && mDistances[i] >= fromM && (mBearings[i - 1] < bearing) != (mBearings[i] < bearing))
        place = mDistances[i];
      else
        continue;
      if (Double.isNaN(best) || Math.abs(place - alongM) < Math.abs(best - alongM))
        best = place;
    }
    return best;
  }

  /**
   * @param bearing only the parts of the route in about this direction count: it may come back along the same road. Any
   *                part if NaN.
   * @return the closest place of the route between the two distances, infinitely far if there is none.
   */
  @NonNull
  Projection project(double lat, double lon, double bearing, double maxError, double fromM, double toM)
  {
    double bestAlong = fromM;
    double best = Double.POSITIVE_INFINITY;
    final int to = segmentAt(toM);
    for (int i = segmentAt(fromM); i <= to; ++i)
    {
      if (Math.abs(Geo.turn(mBearings[i], bearing)) > maxError)
        continue;
      final double length = mDistances[i + 1] - mDistances[i];
      final double toPoint = Geo.distance(mLats[i], mLons[i], lat, lon);
      final double angle = Math.toRadians(Geo.bearing(mLats[i], mLons[i], lat, lon) - mBearings[i]);
      final double along = Geo.clamp(toPoint * Math.cos(angle), 0, length);
      final double distance = Math.hypot(toPoint * Math.cos(angle) - along, toPoint * Math.sin(angle));
      if (distance < best)
      {
        best = distance;
        bestAlong = mDistances[i] + along;
      }
    }
    return new Projection(bestAlong, best);
  }

  /**
   * @param startSlackM a tunnel that begins this far ahead counts too
   * @param gapM        tunnels closer to each other than this are one
   * @return where the tunnel at this place ends, or NaN if there is no tunnel. A tunnel that goes on at the end of the
   *     line ends in infinity.
   */
  double tunnelEnd(double alongM, double startSlackM, double gapM)
  {
    double end = Double.NaN;
    // The end is a little early on the map or the position a little late: this tunnel still counts.
    for (int i = segmentAt(Math.max(0, alongM - END_SLACK_M)); i < mSegments; ++i)
    {
      final double reach = Double.isNaN(end) ? alongM + startSlackM : end + gapM;
      if (mDistances[i] > reach)
        break;
      if (mTunnels[i])
        end = mDistances[i + 1];
    }
    return !Double.isNaN(end) && end >= length() ? Double.POSITIVE_INFINITY : end;
  }
}

package app.organicmaps.sdk.location;

/** Short distances on the ground, in meters and degrees clockwise from the north. */
final class Geo
{
  private static final double METERS_PER_DEGREE = 111_194.9;

  private Geo() {}

  static double clamp(double value, double min, double max)
  {
    return Math.max(min, Math.min(max, value));
  }

  private static double metersPerLonDegree(double lat)
  {
    return METERS_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat)));
  }

  static double distance(double lat1, double lon1, double lat2, double lon2)
  {
    return Math.hypot((lat2 - lat1) * METERS_PER_DEGREE, (lon2 - lon1) * metersPerLonDegree((lat1 + lat2) / 2));
  }

  static double bearing(double lat1, double lon1, double lat2, double lon2)
  {
    return Math.toDegrees(
        Math.atan2((lon2 - lon1) * metersPerLonDegree((lat1 + lat2) / 2), (lat2 - lat1) * METERS_PER_DEGREE));
  }

  static double moveLat(double lat, double northM)
  {
    return lat + northM / METERS_PER_DEGREE;
  }

  static double moveLon(double lat, double lon, double eastM)
  {
    return lon + eastM / metersPerLonDegree(lat);
  }

  /** @return the shortest turn between two directions, from -180 to 180, to the right is positive. */
  static double turn(double from, double to)
  {
    return Math.IEEEremainder(to - from, 360);
  }

  static double normalize(double bearing)
  {
    final double res = bearing % 360;
    return res < 0 ? res + 360 : res;
  }
}

package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Where the car is while there is no GPS, as in a tunnel: it goes on along the route with its last speed, or with the
 * speed of its wheels if the car tells it. The gyroscope tells if it really follows the bends of the route. If not, or
 * without a route, it goes where the gyroscope says.
 *
 * Times are in seconds of a clock that does not stop, speeds in meters per second, directions in degrees clockwise from
 * the north.
 */
final class PositionEstimator
{
  /** The engine itself carries the position on for 2 seconds, see extrapolation::Extrapolator. */
  static final double LOST_AFTER_S = 1.8;

  // What is a fix of a moving car worth using.
  private static final double MIN_ROUTE_SPEED = 2.5;
  private static final double MIN_FREE_SPEED = 7;
  private static final double MIN_CHECKED_SPEED = 5;
  private static final double MAX_FIX_AGE_S = 3;
  /** Until then an estimate has begun, or there is none. */
  private static final double REFUSE_BEFORE_ESTIMATE_S = 6;
  private static final double POOR_ACCURACY_M = 60;
  private static final double GOOD_ACCURACY_M = 35;
  private static final double WAITING_ACCURACY_M = 100;
  private static final double MAX_BRAKING = 8;

  // When the speed of the wheels is believed.
  private static final double MIN_CAR_SPEED_CHECK = 5;
  private static final double CAR_SPEED_ERROR = 0.15;
  private static final double MIN_CAR_SPEED_ERROR = 2.5;
  private static final int MAX_CAR_SPEED_MISSES = 3;

  // The route.
  private static final double BEHIND_M = 300;
  private static final double AHEAD_M = 12_000;
  private static final double RELOAD_AHEAD_M = 2_000;
  private static final double ON_ROUTE_M = 40;
  private static final double ON_ROUTE_DEG = 45;
  private static final double BACK_ON_ROUTE_M = 15;
  private static final double BACK_ON_ROUTE_DEG = 20;
  private static final double BACK_ON_ROUTE_AFTER_S = 5;
  /** The car does not arrive because of a guess. */
  private static final double BEFORE_STOP_M = 80;
  private static final double MIN_BEFORE_STOP_M = 30;

  // Leaving the route.
  private static final double LEAVING_DEG = 12;
  private static final double LEFT_DEG = 35;
  private static final double GYROSCOPE_DRIFT_DEG_PER_S = 0.02;
  private static final double LEFT_S = 2;
  private static final double LEFT_M = 15;
  private static final double MIN_BEND_SLACK_M = 25;
  private static final double MAX_BEND_SLACK_M = 400;

  // The car is slower or faster than its last speed: the bends tell where it is.
  private static final double MAX_WAY_PART = 2.2;
  private static final double MAX_CAR_SPEED = 38;
  private static final double MAX_JUMP_M = 1000;
  private static final double BY_BENDS_M = 150;

  // How far a guess goes.
  private static final double TUNNEL_START_SLACK_M = 300;
  private static final double AFTER_TUNNEL_M = 150;
  private static final double AFTER_TUNNEL_CAR_SPEED_M = 400;
  private static final double MAX_TUNNEL_S = 20 * 60;
  private static final double MAX_ROUTE_S = 15;
  private static final double MAX_ROUTE_CAR_SPEED_S = 60;
  private static final double MAX_FREE_S = 60;
  private static final double MAX_FREE_CAR_SPEED_S = 180;
  private static final double MAX_STRAIGHT_S = 8;

  // The errors of the distance and what is told of them. A larger radius would let the engine match other roads.
  private static final double DISTANCE_ERROR = 0.15;
  private static final double DISTANCE_ERROR_CAR_SPEED = 0.03;
  private static final double MAX_REPORTED_ERROR_M = 60;

  /** The route the driver follows by car. */
  interface Route
  {
    boolean isFollowed();

    /** @return another number after the route changed, 0 while there is none. */
    int getVersion();

    /** See Framework.nativeGetRouteAhead(). */
    @NonNull
    double[] getAhead(double behindM, double aheadM);
  }

  static final class Fix
  {
    final double timeS;
    final double lat;
    final double lon;
    /** Not positive if not known. */
    final double accuracyM;
    /** Negative if not known. */
    final double speed;
    /** Negative if not known. */
    final double bearing;

    Fix(double timeS, double lat, double lon, double accuracyM, double speed, double bearing)
    {
      this.timeS = timeS;
      this.lat = lat;
      this.lon = lon;
      this.accuracyM = accuracyM;
      this.speed = speed;
      this.bearing = bearing;
    }
  }

  private enum State
  {
    /** There is GPS, or nothing to go on from. */
    IDLE,
    ON_ROUTE,
    FREE,
    /** The guess would be worth nothing. */
    GAVE_UP
  }

  @NonNull
  private final Route mRoute;

  @NonNull
  private State mState = State.IDLE;
  @Nullable
  private Fix mLastFix;
  private boolean mHasGyroscope;

  private double mCarSpeed = CarSpeed.UNKNOWN;
  private boolean mIsCarSpeedTrusted;
  private int mCarSpeedMisses;
  /** The wheels show a little more or less than the real speed. */
  private double mCarSpeedScale = 1;

  /** Until when the way of the car is counted. */
  private double mTimeS;
  /** Since the last fix. */
  private double mDistanceM;
  /** Where the car is if it goes where the gyroscope says. On the route it starts again wherever both agree. */
  private double mLat;
  private double mLon;
  private double mBearing;

  @Nullable
  private RouteAhead mAhead;
  private int mRouteVersion;
  private double mAlongM;
  /** By the gyroscope, comparable to the directions of the route. */
  private double mRouteBearing;
  /** Where the last fix was. */
  private double mStartAlongM;
  /** Up to here the car may be only where the direction of the road is the one of the gyroscope. */
  private double mByBendsUntilM;
  private boolean mIsWaitingForBend;
  private double mTunnelEndM = Double.NaN;
  private boolean mIsHeld;
  private double mLeavingSinceS = Double.NaN;
  private double mLeavingSinceM;
  private double mFreeSinceS;
  private double mFreeSinceM;

  PositionEstimator(@NonNull Route route)
  {
    mRoute = route;
  }

  /** Without a gyroscope the car is always believed to follow the route. */
  void setHasGyroscope(boolean hasGyroscope)
  {
    mHasGyroscope = hasGyroscope;
  }

  /** Forgets everything but the car. */
  void reset()
  {
    mState = State.IDLE;
    mLastFix = null;
    mAhead = null;
  }

  boolean isEstimating()
  {
    return mState == State.ON_ROUTE || mState == State.FREE;
  }

  /** @return true if {@link #estimate} may know a position later. */
  boolean isWaiting()
  {
    return isEstimating() || (mState == State.IDLE && mLastFix != null && mIsCarSpeedTrusted);
  }

  boolean hasGivenUp()
  {
    return mState == State.GAVE_UP;
  }

  /** @return true if the last estimate may be behind the one before: a bend or an end of the route placed it. */
  boolean isMovedBack()
  {
    return mState == State.ON_ROUTE && (mIsHeld || (!mIsCarSpeedTrusted && mAlongM < mByBendsUntilM));
  }

  /** @return true once the car drives. */
  boolean needsGyroscope()
  {
    return mLastFix != null && mLastFix.speed >= MIN_CHECKED_SPEED;
  }

  /** For the limits of physics: the car may be slower than its last fix. */
  double getSureSpeed()
  {
    return mIsCarSpeedTrusted ? getSpeed() : getSpeed() / 2;
  }

  double getSpeed()
  {
    if (mIsHeld)
      return 0;
    if (mIsCarSpeedTrusted)
      return mCarSpeed * mCarSpeedScale;
    return mLastFix == null ? 0 : Math.max(0, mLastFix.speed);
  }

  /**
   * In a tunnel positions may still come, from the phone network or as the last one again and again.
   *
   * @param isFromGps false if it may come from elsewhere
   * @return false if this one is worse than an estimate and must not be used.
   */
  boolean onFix(@NonNull Fix fix, boolean isFromGps, double nowS)
  {
    if (!isAcceptable(fix, isFromGps, nowS))
      return false;

    checkCarSpeed(fix);
    mState = State.IDLE;
    mIsHeld = false;
    mAhead = null;
    mLeavingSinceS = Double.NaN;
    if (nowS - fix.timeS > MAX_FIX_AGE_S)
    {
      mLastFix = null;
      return true;
    }
    mLastFix = fix;
    // As the engine does, count from when it came.
    mTimeS = nowS;
    mDistanceM = 0;
    mLat = fix.lat;
    mLon = fix.lon;
    mBearing = fix.bearing;
    return true;
  }

  private boolean isAcceptable(@NonNull Fix fix, boolean isFromGps, double nowS)
  {
    if (mLastFix == null || mState == State.GAVE_UP)
      return true;
    // Such ones come after the location was switched on again.
    if (fix.timeS < mLastFix.timeS || (isEstimating() && nowS - fix.timeS > MAX_FIX_AGE_S))
      return false;
    final boolean isDriving = mLastFix.speed >= MIN_CHECKED_SPEED;
    if (!isEstimating() && (!isDriving || !canEstimate() || nowS - mLastFix.timeS > REFUSE_BEFORE_ESTIMATE_S))
      return true;

    final boolean hasSpeed = fix.speed >= 0;
    if (!hasSpeed && !isFromGps)
      return false;
    if (isDriving && isStuck(fix, nowS))
      return false;

    if (!isEstimating())
      return fix.accuracyM <= Math.max(POOR_ACCURACY_M, 2.5 * mLastFix.accuracyM);
    if (mIsHeld)
      return fix.accuracyM <= WAITING_ACCURACY_M;
    final double limit = isInTunnel() ? GOOD_ACCURACY_M : POOR_ACCURACY_M;
    return fix.accuracyM <= Math.max(limit, getErrorM() / 2);
  }

  /** Not even a car that brakes as hard as it can is still there. */
  private boolean isStuck(@NonNull Fix fix, double nowS)
  {
    final double speed = mLastFix.speed;
    final double passed = nowS - mLastFix.timeS;
    if (passed < 1)
      return false;
    final double braking = Math.min(passed, speed / MAX_BRAKING);
    final double way = speed * braking - MAX_BRAKING * braking * braking / 2;
    return Geo.distance(mLastFix.lat, mLastFix.lon, fix.lat, fix.lon) < way / 2;
  }

  /** @param speed negative if the car does not tell it any more */
  void onCarSpeed(double speed, double nowS)
  {
    advance(nowS);
    mCarSpeed = speed;
    if (speed < 0)
      mIsCarSpeedTrusted = false;
  }

  /** Some cars send a value once and never again. Believe it only after it was the same as the speed of the GPS. */
  private void checkCarSpeed(@NonNull Fix fix)
  {
    if (mCarSpeed < 0 || fix.speed < 0)
      return;
    if (Math.abs(mCarSpeed - fix.speed) > Math.max(MIN_CAR_SPEED_ERROR, CAR_SPEED_ERROR * fix.speed))
    {
      if (++mCarSpeedMisses >= MAX_CAR_SPEED_MISSES)
        mIsCarSpeedTrusted = false;
      return;
    }
    mCarSpeedMisses = 0;
    if (fix.speed < MIN_CAR_SPEED_CHECK)
      return;
    final double scale = Geo.clamp(fix.speed / mCarSpeed, 0.9, 1.1);
    // The two do not come at the same moment, so one pair says little.
    mCarSpeedScale = mIsCarSpeedTrusted ? mCarSpeedScale + (scale - mCarSpeedScale) * 0.1 : 1;
    mIsCarSpeedTrusted = true;
  }

  /** @param degrees to the right since the last call, NaN if the phone was moved and it is not known. */
  void onTurn(double degrees, double nowS)
  {
    if (mLastFix == null)
      return;
    advance(nowS);
    if (!Double.isNaN(degrees))
    {
      mBearing += degrees;
      mRouteBearing += degrees;
    }
    else if (mState == State.ON_ROUTE)
      agreeWithRoute();
  }

  private void advance(double nowS)
  {
    if (mLastFix == null || nowS <= mTimeS)
      return;
    final double way = getSpeed() * (nowS - mTimeS);
    mTimeS = nowS;
    mDistanceM += way;
    mAlongM += way;
    final double angle = Math.toRadians(mBearing);
    mLat = Geo.moveLat(mLat, way * Math.cos(angle));
    mLon = Geo.moveLon(mLat, mLon, way * Math.sin(angle));
  }

  private boolean canEstimate()
  {
    if (mLastFix == null)
      return false;
    final double speed = getSpeed();
    return mRoute.isFollowed() ? speed >= MIN_ROUTE_SPEED : speed >= MIN_FREE_SPEED && mLastFix.bearing >= 0;
  }

  /** To be called about every second. @return where the car is now, or null if that is not known or the GPS tells. */
  @Nullable
  Fix estimate(double nowS)
  {
    if (mLastFix == null || mState == State.GAVE_UP)
      return null;
    advance(nowS);

    if (mState == State.IDLE)
    {
      if (!canEstimate())
        return null;
      if (!mRoute.isFollowed() || !attachToRoute(ON_ROUTE_M, ON_ROUTE_DEG))
      {
        if (mLastFix.bearing < 0)
          return null;
        startFree(nowS);
      }
    }
    else if (mState == State.FREE)
      tryToReturnToRoute(nowS);

    if (mState == State.ON_ROUTE)
      followRoute(nowS);

    if (isTooLong(nowS))
    {
      mState = State.GAVE_UP;
      return null;
    }

    if (mState == State.ON_ROUTE)
    {
      final double[] point = mAhead.pointAt(mAlongM);
      return makeFix(nowS, point[0], point[1], mAhead.bearingAt(mAlongM));
    }
    return makeFix(nowS, mLat, mLon, mBearing);
  }

  @NonNull
  private Fix makeFix(double nowS, double lat, double lon, double bearing)
  {
    final double speed = mState == State.ON_ROUTE && mIsWaitingForBend ? 0 : getSpeed();
    return new Fix(nowS, lat, lon, Math.min(getErrorM(), MAX_REPORTED_ERROR_M), speed, Geo.normalize(bearing));
  }

  private double getErrorM()
  {
    final double error = Math.max(0, mLastFix.accuracyM) + mDistanceM * getDistanceError();
    return mState == State.FREE ? error + (mDistanceM - mFreeSinceM) * 0.1 : error;
  }

  private double getDistanceError()
  {
    return mIsCarSpeedTrusted ? DISTANCE_ERROR_CAR_SPEED : DISTANCE_ERROR;
  }

  private boolean isInTunnel()
  {
    return mState == State.ON_ROUTE && !Double.isNaN(mTunnelEndM);
  }

  private boolean isTooLong(double nowS)
  {
    if (mState == State.FREE)
    {
      final double max = !mHasGyroscope ? MAX_STRAIGHT_S : (mIsCarSpeedTrusted ? MAX_FREE_CAR_SPEED_S : MAX_FREE_S);
      return nowS - mFreeSinceS > max;
    }
    final double max = isInTunnel() ? MAX_TUNNEL_S : (mIsCarSpeedTrusted ? MAX_ROUTE_CAR_SPEED_S : MAX_ROUTE_S);
    return nowS - mLastFix.timeS > max;
  }

  /** Puts the car on the route if it is there: at its last fix, or at the estimate if it was estimated already. */
  private boolean attachToRoute(double maxDistanceM, double maxDegrees)
  {
    mRouteVersion = mRoute.getVersion();
    // From the fix, not from the estimate: the road may have turned since.
    final boolean isFromFix = mState == State.IDLE;
    final double lat = isFromFix ? mLastFix.lat : mLat;
    final double lon = isFromFix ? mLastFix.lon : mLon;
    final double bearing = isFromFix ? mLastFix.bearing : mBearing;
    final boolean hasBearing = bearing >= 0 || !isFromFix;
    // A car that left the route is asked about it every second: read more of it only when it is back.
    RouteAhead ahead = RouteAhead.parse(mRoute.getAhead(BEHIND_M, isFromFix ? AHEAD_M : BEHIND_M));
    if (ahead == null)
      return false;
    final RouteAhead.Projection place = ahead.project(lat, lon, hasBearing ? bearing : Double.NaN, maxDegrees, 0,
                                                      Math.min(ahead.length(), 2 * BEHIND_M));
    if (place.distanceM > maxDistanceM)
      return false;
    final double routeBearing = ahead.bearingAt(place.alongM);
    final double difference = hasBearing ? Geo.turn(routeBearing, bearing) : 0;
    if (!isFromFix)
    {
      ahead = RouteAhead.parse(mRoute.getAhead(BEHIND_M, AHEAD_M));
      if (ahead == null)
        return false;
    }

    mAhead = ahead;
    // The gyroscope counted from the fix on.
    mRouteBearing = routeBearing + difference + (isFromFix ? mBearing - mLastFix.bearing : 0);
    mAlongM = place.alongM + (isFromFix ? mDistanceM : 0);
    mStartAlongM = place.alongM;
    mByBendsUntilM = 0;
    mIsWaitingForBend = false;
    mLeavingSinceS = Double.NaN;
    mState = State.ON_ROUTE;
    findTunnel(mStartAlongM);
    return true;
  }

  private void findTunnel(double alongM)
  {
    mTunnelEndM = mAhead.tunnelEnd(alongM, TUNNEL_START_SLACK_M, getAfterTunnelM());
  }

  private double getAfterTunnelM()
  {
    return mIsCarSpeedTrusted ? AFTER_TUNNEL_CAR_SPEED_M : AFTER_TUNNEL_M;
  }

  private void startFree(double nowS)
  {
    mState = State.FREE;
    mAhead = null;
    mIsHeld = false;
    mFreeSinceS = nowS;
    mFreeSinceM = mDistanceM;
  }

  private void followRoute(double nowS)
  {
    if (!mRoute.isFollowed())
    {
      agreeWithRoute();
      startFree(nowS);
      return;
    }
    if (!updateRoute(nowS))
      return;

    holdAtTunnelEnd();
    if (!mHasGyroscope)
      return;

    mIsWaitingForBend = false;
    final boolean isByBends = !mIsCarSpeedTrusted && mAlongM < mByBendsUntilM;
    final double slack =
        isByBends ? 0
                  : Geo.clamp(MIN_BEND_SLACK_M + mDistanceM * getDistanceError(), MIN_BEND_SLACK_M, MAX_BEND_SLACK_M);
    final double error = mAhead.bearingError(mRouteBearing, mAlongM - slack, mAlongM + slack);
    if (error <= LEAVING_DEG)
    {
      // Only the place: the direction stays the one of the gyroscope, or many small errors would hide a turn.
      placeOnRoute();
      mLeavingSinceS = Double.NaN;
      return;
    }
    if (isByBends && moveToSameBearing())
      return;
    if (error <= LEFT_DEG + GYROSCOPE_DRIFT_DEG_PER_S * (nowS - mLastFix.timeS))
    {
      mLeavingSinceS = Double.NaN;
      return;
    }
    if (Double.isNaN(mLeavingSinceS))
    {
      mLeavingSinceS = nowS;
      mLeavingSinceM = mDistanceM;
    }
    else if (nowS - mLeavingSinceS >= LEFT_S && mDistanceM - mLeavingSinceM >= LEFT_M
             && (mIsCarSpeedTrusted || !moveToSameBearing()))
      startFree(nowS);
  }

  /** The bend is not where the car should have come to it, so its speed was not the last one known. */
  private boolean moveToSameBearing()
  {
    final double farthest =
        Math.min((mAlongM - mStartAlongM) * MAX_WAY_PART, (mTimeS - mLastFix.timeS) * MAX_CAR_SPEED);
    // It may also have stood since the last fix.
    final double found = mAhead.findBearing(
        mRouteBearing, LEAVING_DEG, mAlongM, mStartAlongM,
        Geo.clamp(mStartAlongM + farthest, mAlongM, Math.min(mAhead.length(), mAlongM + MAX_JUMP_M)));
    if (Double.isNaN(found))
      return false;
    final double place = Math.min(found, getFarthestM());
    mIsWaitingForBend = place < mAlongM;
    mAlongM = place;
    mByBendsUntilM = mAlongM + BY_BENDS_M;
    mLeavingSinceS = Double.NaN;
    placeOnRoute();
    return true;
  }

  /** @return false if the car is not on the route any more, because the route is another one. */
  private boolean updateRoute(double nowS)
  {
    final int version = mRoute.getVersion();
    // A new route is not ready yet.
    if (version == 0)
      return true;
    final boolean isSameRoute = mRouteVersion == version;
    if (isSameRoute)
    {
      final double length = mAhead.length();
      if (length < AHEAD_M || mAlongM < length - RELOAD_AHEAD_M)
        return true;
    }

    final double[] point = mAhead.pointAt(mAlongM);
    final double bearing = mAhead.bearingAt(mAlongM);
    mRouteVersion = version;
    final RouteAhead ahead = RouteAhead.parse(mRoute.getAhead(BEHIND_M, AHEAD_M));
    if (ahead != null)
    {
      final RouteAhead.Projection place =
          ahead.project(point[0], point[1], bearing, ON_ROUTE_DEG, 0, Math.min(ahead.length(), 3 * BEHIND_M));
      final double difference = Geo.turn(bearing, ahead.bearingAt(place.alongM));
      if (place.distanceM <= ON_ROUTE_M)
      {
        mRouteBearing += ahead.bearingAt(place.alongM) - bearing - difference;
        mAhead = ahead;
        mStartAlongM += place.alongM - mAlongM;
        mByBendsUntilM += place.alongM - mAlongM;
        mAlongM = place.alongM;
        findTunnel(mAlongM);
        return true;
      }
    }
    if (isSameRoute)
      return true;
    agreeWithRoute();
    startFree(nowS);
    return false;
  }

  /**
   * After a tunnel the GPS comes back in seconds. If it does not, the car is still inside, slower than believed: wait
   * at the end. The same before a stop or the finish.
   */
  private void holdAtTunnelEnd()
  {
    if (Double.isNaN(mTunnelEndM))
      findTunnel(mAlongM);
    final double max = getFarthestM();
    mIsHeld = mAlongM >= max;
    mAlongM = Math.min(mAlongM, max);
  }

  private double getFarthestM()
  {
    double max = mAhead.length();
    if (max < AHEAD_M)
    {
      // The engine carries every position on for about a second.
      final double min = MIN_BEFORE_STOP_M + 1.2 * Math.min(mCarSpeed, MAX_CAR_SPEED);
      max -= mIsCarSpeedTrusted ? Geo.clamp(getErrorM(), min, BEFORE_STOP_M) : BEFORE_STOP_M;
    }
    if (!Double.isNaN(mTunnelEndM))
      max = Math.min(max, mTunnelEndM + getAfterTunnelM());
    // Never behind the last fix.
    return Math.max(max, mStartAlongM);
  }

  private void placeOnRoute()
  {
    final double[] point = mAhead.pointAt(mAlongM);
    mLat = point[0];
    mLon = point[1];
    mBearing = mRouteBearing;
  }

  /** What the gyroscope counted is not known any more: believe the route. */
  private void agreeWithRoute()
  {
    mRouteBearing = mAhead.bearingAt(mAlongM);
    mLeavingSinceS = Double.NaN;
    placeOnRoute();
  }

  private void tryToReturnToRoute(double nowS)
  {
    if (!mRoute.isFollowed())
      return;
    if (mRouteVersion != mRoute.getVersion())
      attachToRoute(ON_ROUTE_M, ON_ROUTE_DEG);
    else if (nowS - mFreeSinceS >= BACK_ON_ROUTE_AFTER_S)
      attachToRoute(BACK_ON_ROUTE_M, BACK_ON_ROUTE_DEG);
  }
}

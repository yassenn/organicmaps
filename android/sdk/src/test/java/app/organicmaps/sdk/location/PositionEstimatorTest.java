package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

public class PositionEstimatorTest
{
  private static final double LAT = 41.4;
  private static final double LON = 2.1;
  private static final double SPEED = 20;

  /** A road drawn by its straight parts, each with a direction and a length. */
  private static final class Road implements PositionEstimator.Route
  {
    private static final double STEP_M = 10;

    final List<double[]> mPoints = new ArrayList<>();
    boolean mIsFollowed = true;
    int mVersion = 1;

    Road()
    {
      mPoints.add(new double[] {LAT, LON, 0});
    }

    @NonNull
    Road add(double bearing, double lengthM, boolean isTunnel)
    {
      for (double passed = 0; passed < lengthM - 0.1; passed += STEP_M)
      {
        final double[] last = mPoints.get(mPoints.size() - 1);
        last[2] = isTunnel ? 1 : 0;
        final double lat = Geo.moveLat(last[0], STEP_M * Math.cos(Math.toRadians(bearing)));
        mPoints.add(new double[] {lat, Geo.moveLon(lat, last[1], STEP_M * Math.sin(Math.toRadians(bearing))), 0});
      }
      return this;
    }

    @Override
    public boolean isFollowed()
    {
      return mIsFollowed;
    }

    @Override
    public int getVersion()
    {
      return mVersion;
    }

    @NonNull
    @Override
    public double[] getAhead(double behindM, double aheadM)
    {
      final double[] res = new double[3 * mPoints.size()];
      for (int i = 0; i < mPoints.size(); ++i)
        System.arraycopy(mPoints.get(i), 0, res, 3 * i, 3);
      return res;
    }

    @NonNull
    double[] at(double alongM)
    {
      return mPoints.get(Math.min(mPoints.size() - 1, (int) Math.round(alongM / STEP_M)));
    }
  }

  private Road mRoad;
  private PositionEstimator mEstimator;
  private double mNow;

  @Before
  public void setUp()
  {
    mNow = 1000;
  }

  private void start(@NonNull Road road)
  {
    mRoad = road;
    mEstimator = new PositionEstimator(road);
    mEstimator.setHasGyroscope(true);
  }

  private boolean fix(double lat, double lon, double accuracyM, double speed, double bearing)
  {
    return mEstimator.onFix(new PositionEstimator.Fix(mNow, lat, lon, accuracyM, speed, bearing), false, mNow);
  }

  private void goodFix(double alongM, double speed)
  {
    final double[] p = mRoad.at(alongM);
    assertTrue(fix(p[0], p[1], 5, speed, 0));
  }

  /** Drives with the gyroscope, turning evenly by this many degrees in this time. */
  private PositionEstimator.Fix drive(double seconds, double degrees)
  {
    PositionEstimator.Fix res = null;
    final int steps = (int) Math.round(seconds * 10);
    for (int i = 1; i <= steps; ++i)
    {
      mNow += 0.1;
      mEstimator.onTurn(degrees / steps, mNow);
      if (i % 10 == 0)
        res = mEstimator.estimate(mNow);
    }
    return res;
  }

  private void assertAt(double alongM, double maxErrorM, PositionEstimator.Fix fix)
  {
    assertNotNull(fix);
    final double[] p = mRoad.at(alongM);
    assertEquals(0, Geo.distance(p[0], p[1], fix.lat, fix.lon), maxErrorM);
  }

  @Test
  public void followsAStraightTunnel()
  {
    start(new Road().add(0, 100, false).add(0, 2000, true).add(0, 3000, false));
    goodFix(50, SPEED);
    final PositionEstimator.Fix fix = drive(60, 0);
    assertAt(50 + 60 * SPEED, 6, fix);
    assertEquals(SPEED, fix.speed, 0.01);
    assertEquals(0, fix.bearing, 0.01);
    assertTrue(mEstimator.isEstimating());
  }

  @Test
  public void followsACurvedTunnel()
  {
    final Road road = new Road().add(0, 500, true);
    for (int i = 1; i <= 90; ++i)
      road.add(i, 10, true);
    start(road.add(90, 3000, true));
    goodFix(50, SPEED);
    drive(22.5, 0);
    drive(45, 90);
    final PositionEstimator.Fix fix = drive(30, 0);
    assertAt(50 + 97.5 * SPEED, 6, fix);
    assertEquals(90, fix.bearing, 0.01);
  }

  @Test
  public void waitsAtTheEndOfTheTunnel()
  {
    start(new Road().add(0, 100, false).add(0, 500, true).add(0, 3000, false));
    goodFix(50, SPEED);
    final PositionEstimator.Fix fix = drive(300, 0);
    assertAt(100 + 500 + 150, 6, fix);
    assertEquals(0, fix.speed, 0);
    // The first position outside is not a good one yet, but better than waiting.
    final double[] p = mRoad.at(620);
    assertTrue(fix(p[0], p[1], 80, 15, 0));
    assertFalse(mEstimator.isEstimating());
  }

  @Test
  public void usesTheSpeedOfTheCar()
  {
    start(new Road().add(0, 5000, true));
    mEstimator.onCarSpeed(20, mNow);
    goodFix(50, SPEED);
    drive(10, 0);
    mEstimator.onCarSpeed(10, mNow);
    drive(20, 0);
    mEstimator.onCarSpeed(0, mNow);
    final PositionEstimator.Fix fix = drive(30, 0);
    assertAt(50 + 200 + 200, 6, fix);
    assertEquals(0, fix.speed, 0);
    // Without the car it is not known, the last speed is the best there is.
    mEstimator.onCarSpeed(CarSpeed.UNKNOWN, mNow);
    assertEquals(SPEED, mEstimator.getSpeed(), 0);
  }

  @Test
  public void doesNotBelieveACarThatAlwaysSaysTheSame()
  {
    start(new Road().add(0, 5000, true));
    mEstimator.onCarSpeed(0, mNow);
    goodFix(50, SPEED);
    assertAt(50 + 20 * SPEED, 6, drive(20, 0));
  }

  @Test
  public void leavesTheRouteWhereTheCarTurned()
  {
    start(new Road().add(0, 5000, true));
    mEstimator.onCarSpeed(20, mNow);
    goodFix(0, SPEED);
    drive(20, 0);
    drive(4, 90);
    final PositionEstimator.Fix fix = drive(20, 0);
    assertNotNull(fix);
    assertEquals(90, fix.bearing, 1);
    // About 51 m of the curve go to each side.
    final double[] turn = mRoad.at(400 + 51);
    assertEquals(451, Geo.distance(turn[0], turn[1], fix.lat, fix.lon), 30);
    assertEquals(90, Geo.normalize(Geo.bearing(turn[0], turn[1], fix.lat, fix.lon)), 5);
  }

  @Test
  public void aSlowerCarIsWaitedForAtTheBend()
  {
    // The car really drives at 14 m/s, and comes to the bend after 71 s.
    start(new Road().add(0, 1000, true).add(90, 4000, true));
    goodFix(0, SPEED);
    drive(65, 0);
    assertAt(1000, 30, drive(5, 0));
    drive(3, 90);
    final PositionEstimator.Fix fix = drive(5, 0);
    assertEquals(90, fix.bearing, 0.01);
    assertAt(1000 + 6 * SPEED, 60, fix);
    assertTrue(mEstimator.isEstimating());
  }

  @Test
  public void aPhoneMovedInTheCarIsNotATurn()
  {
    start(new Road().add(0, 5000, true));
    goodFix(50, SPEED);
    drive(10, 0);
    drive(1, 60);
    for (int i = 0; i < 10; ++i)
      mEstimator.onTurn(Double.NaN, mNow += 0.1);
    final PositionEstimator.Fix fix = drive(20, 0);
    assertEquals(0, fix.bearing, 0.01);
    assertAt(50 + 32 * SPEED, 6, fix);
  }

  @Test
  public void withoutARouteItGoesWhereTheGyroscopeSays()
  {
    start(new Road().add(0, 5000, false));
    mRoad.mIsFollowed = false;
    goodFix(0, SPEED);
    drive(10, 0);
    drive(1, 90);
    final PositionEstimator.Fix fix = drive(10, 0);
    assertEquals(90, fix.bearing, 0.01);
    assertEquals(200, (fix.lat - LAT) * 111_195, 25);
    assertNull(drive(60, 0));
    assertFalse(mEstimator.isEstimating());
  }

  @Test
  public void aNewRouteIsFollowedFromTheEstimate()
  {
    start(new Road().add(0, 5000, true));
    goodFix(50, SPEED);
    drive(10, 0);
    mRoad.mVersion = 0;
    assertAt(50 + 15 * SPEED, 6, drive(5, 0));
    mRoad.mVersion = 2;
    assertAt(50 + 20 * SPEED, 6, drive(5, 0));
  }

  @Test
  public void inTheOpenItGivesUpSoon()
  {
    start(new Road().add(0, 5000, false));
    goodFix(50, SPEED);
    assertNotNull(drive(14, 0));
    assertNull(drive(5, 0));
    assertFalse(mEstimator.isWaiting());
    // Now every position is welcome.
    assertTrue(fix(LAT, LON, 500, -1, -1));
  }

  @Test
  public void worsePositionsAreRefusedInATunnel()
  {
    start(new Road().add(0, 5000, true));
    goodFix(50, SPEED);
    drive(5, 0);
    final double[] entrance = mRoad.at(50);
    // The last position again and again, or one from the phone network.
    assertFalse(fix(entrance[0], entrance[1], 5, 0, -1));
    assertFalse(fix(entrance[0], entrance[1], 5, SPEED, 0));
    assertFalse(fix(LAT + 0.002, LON, 20, -1, -1));
    assertFalse(fix(LAT + 0.002, LON, 300, 10, 0));
    assertAt(50 + 10 * SPEED, 6, drive(5, 0));
    goodFix(260, SPEED);
    assertFalse(mEstimator.isEstimating());
  }

  @Test
  public void aStandingCarStays()
  {
    start(new Road().add(0, 5000, true));
    goodFix(50, 0.5);
    assertNull(drive(20, 0));
    // Nothing is refused then.
    assertTrue(fix(LAT, LON, 300, -1, -1));
  }

  @Test
  public void withoutAGyroscopeTheRouteIsBelieved()
  {
    start(new Road().add(0, 500, true).add(90, 3000, true));
    mEstimator.setHasGyroscope(false);
    goodFix(0, SPEED);
    double passed = 0;
    PositionEstimator.Fix fix = null;
    for (; passed < 40; ++passed)
      fix = mEstimator.estimate(++mNow);
    assertAt(800, 6, fix);
    assertEquals(90, fix.bearing, 0.01);
  }

  @Test
  public void aFasterCarIsFoundAtTheBend()
  {
    // In dense traffic at the entrance, then twice as fast.
    start(new Road().add(0, 600, true).add(60, 3000, true));
    goodFix(0, 10);
    drive(30, 0);
    drive(4, 60);
    final PositionEstimator.Fix fix = drive(5, 0);
    assertTrue(mEstimator.isEstimating());
    assertEquals(60, fix.bearing, 0.01);
    assertAt(650, 60, fix);
  }

  @Test
  public void aCarStandingInACurvedTunnelStaysOnTheRoute()
  {
    final Road road = new Road();
    for (int i = 0; i < 150; ++i)
      road.add(i * 0.4, 10, true);
    start(road.add(60, 3000, true));
    goodFix(0, SPEED);
    for (int i = 0; i < 300; ++i)
    {
      final PositionEstimator.Fix fix = drive(1, 0);
      assertNotNull(fix);
      final RouteAhead ahead = RouteAhead.parse(road.getAhead(0, 0));
      assertEquals(0, ahead.project(fix.lat, fix.lon, Double.NaN, 0, 0, ahead.length()).distanceM, 1);
    }
  }

  @Test
  public void aSlowTurnInACornerIsNotLeavingTheRoute()
  {
    start(new Road().add(0, 1000, true).add(90, 4000, true));
    goodFix(0, SPEED);
    drive(70, 0);
    drive(9, 90);
    final PositionEstimator.Fix fix = drive(2, 0);
    assertEquals(90, fix.bearing, 0.01);
    assertAt(1030, 60, fix);
  }

  @Test
  public void withoutTheSpeedOfTheCarATurnOffIsNoticedToo()
  {
    start(new Road().add(0, 5000, true));
    goodFix(0, SPEED);
    drive(20, 0);
    drive(4, 90);
    final PositionEstimator.Fix fix = drive(10, 0);
    assertEquals(90, fix.bearing, 1);
    assertTrue(fix.lon > LON + 0.001);
  }

  @Test
  public void neverPassesTheEndOfTheRoute()
  {
    start(new Road().add(0, 500, true));
    goodFix(100, SPEED);
    assertAt(420, 6, drive(60, 0));

    start(new Road().add(0, 500, true));
    mEstimator.onCarSpeed(20, mNow);
    goodFix(100, SPEED);
    assertAt(420, 6, drive(20, 0));
    // It waits there, also when the speed changes.
    for (int speed = 20; speed >= 0; --speed)
    {
      mEstimator.onCarSpeed(speed, mNow);
      final PositionEstimator.Fix fix = drive(1, 0);
      assertAt(420, 6, fix);
      assertEquals(0, fix.speed, 0);
    }
  }

  @Test
  public void onTheWayBackOnTheSameRoadItGoesBack()
  {
    start(new Road().add(0, 200, false).add(180, 2000, false));
    final double[] p = mRoad.at(300);
    assertTrue(fix(p[0], p[1], 5, SPEED, 180));
    final PositionEstimator.Fix fix = drive(5, 0);
    assertEquals(180, fix.bearing, 0.01);
    assertAt(400, 6, fix);
  }

  @Test
  public void anOldPositionIsRefused()
  {
    start(new Road().add(0, 5000, true));
    goodFix(500, SPEED);
    drive(10, 0);
    final double[] p = mRoad.at(0);
    assertFalse(mEstimator.onFix(new PositionEstimator.Fix(mNow - 60, p[0], p[1], 5, SPEED, 0), true, mNow));
    assertAt(500 + 15 * SPEED, 6, drive(5, 0));
  }

  @Test
  public void aPositionReportedTooLateIsRefused()
  {
    start(new Road().add(0, 5000, true));
    goodFix(500, SPEED);
    drive(10, 0);
    final double[] p = mRoad.at(600);
    assertFalse(mEstimator.onFix(new PositionEstimator.Fix(mNow - 4, p[0], p[1], 5, SPEED, 0), true, mNow));
    assertTrue(mEstimator.isEstimating());
  }

  @Test
  public void theBendsDoNotTakeItPastAStop()
  {
    // The stop is right behind the corner.
    start(new Road().add(0, 600, true).add(90, 20, true));
    goodFix(0, 10);
    drive(30, 0);
    drive(3, 90);
    assertAt(540, 6, drive(20, 0));
    assertTrue(mEstimator.isEstimating());
  }

  @Test
  public void tellsWhenItGoesBack()
  {
    start(new Road().add(0, 1000, true).add(90, 4000, true));
    goodFix(0, SPEED);
    drive(55, 0);
    assertFalse(mEstimator.isMovedBack());
    drive(20, 0);
    assertTrue(mEstimator.isMovedBack());
  }
}

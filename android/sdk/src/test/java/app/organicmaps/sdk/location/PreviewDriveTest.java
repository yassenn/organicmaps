package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PreviewDriveTest
{
  private static final double KM = 1000 / 111_320.0;

  /** 2 km to the east along the equator, then 1 km to the north. */
  private static final double[] ROUTE = {0, 0, 0, KM, 0, 2 * KM, KM, 2 * KM};

  @Test
  public void drivesToTheEndAndStopsBeforeIt()
  {
    // 3 km in 150 s.
    final PreviewDrive drive = PreviewDrive.create(ROUTE, 150);
    assertNotNull(drive);
    final int[] changes = {0};
    drive.setListener(() -> ++changes[0]);
    double fastest = 0;
    double slowestAfterStart = 100;
    double last = 0;
    int seconds = 0;
    while (!drive.isAtEnd() && seconds < 1000)
    {
      drive.advance(1);
      ++seconds;
      assertTrue(drive.getAlong() > last);
      last = drive.getAlong();
      if (drive.isAtEnd())
        break;
      fastest = Math.max(fastest, drive.getSpeed());
      if (last > 1000)
        slowestAfterStart = Math.min(slowestAfterStart, drive.getSpeed());
    }
    assertTrue(drive.isAtEnd());
    assertEquals(1, changes[0]);
    assertEquals(3000 - PreviewDrive.END_M, last, 10);
    assertEquals(20, fastest, 0.5);
    assertTrue("slower in the bend: " + slowestAfterStart, slowestAfterStart < 8);
    assertEquals(0, drive.getSpeed(), 0);
    assertEquals(0, drive.getBearing(), 1);
    drive.advance(5);
    assertEquals(last, drive.getAlong(), 0);
  }

  @Test
  public void pauseAndSpeed()
  {
    final PreviewDrive drive = PreviewDrive.create(ROUTE, 150);
    assertNotNull(drive);
    drive.advance(3);
    final double along = drive.getAlong();
    assertEquals(90, drive.getBearing(), 0.1);
    drive.togglePause();
    drive.advance(3);
    assertTrue(drive.isPaused());
    assertEquals(along, drive.getAlong(), 0);
    assertEquals(0, drive.getSpeed(), 0);
    drive.togglePause();
    drive.advance(1);
    assertTrue(drive.getAlong() > along);

    assertEquals(1, drive.getFactor());
    drive.nextFactor();
    assertEquals(2, drive.getFactor());
    drive.nextFactor();
    assertEquals(4, drive.getFactor());
    drive.nextFactor();
    assertEquals(1, drive.getFactor());
  }

  @Test
  public void waitsWhileNobodyLooks()
  {
    final PreviewDrive drive = PreviewDrive.create(ROUTE, 150);
    assertNotNull(drive);
    drive.setHidden(true);
    drive.advance(1000);
    assertEquals(0, drive.getAlong(), 0);
    assertFalse(drive.isPaused());
    drive.setHidden(false);
    drive.advance(1);
    assertTrue(drive.getAlong() > 0);
  }

  @Test
  public void noPreviewWithoutALongEnoughRoute()
  {
    assertNull(PreviewDrive.create(null, 100));
    assertNull(PreviewDrive.create(new double[] {1, 1}, 100));
    assertNull(PreviewDrive.create(new double[] {0, 0, 0, 0.1 * KM}, 100));
    assertFalse(PreviewDrive.create(ROUTE, 0).isAtEnd());
  }
}

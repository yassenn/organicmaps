package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TurnMeterTest
{
  private static final double STEP_S = 0.05;
  private double mNow = 10;

  /** @return the sum of the turns, NaN if the phone was moved. */
  private double rotate(TurnMeter meter, double x, double y, double z, double seconds, double speed)
  {
    double sum = 0;
    for (int i = 0; i < Math.round(seconds / STEP_S); ++i)
      sum += meter.onRotation(x, y, z, mNow += STEP_S, speed);
    return sum;
  }

  @Test
  public void aTurnToTheRightInAnyPositionOfThePhone()
  {
    final double turn = Math.toRadians(-9);
    final TurnMeter flat = new TurnMeter();
    flat.onGravity(0, 0, 9.8);
    rotate(flat, 0, 0, 0, 1, 15);
    assertEquals(90, rotate(flat, 0, 0, turn, 10, 15), 0.1);

    final TurnMeter upright = new TurnMeter();
    upright.onGravity(0, 9.8, 0);
    rotate(upright, 0, 0, 0, 1, 15);
    assertEquals(90, rotate(upright, 0, turn, 0, 10, 15), 0.1);
    // To the left.
    assertEquals(-90, rotate(upright, 0, -turn, 0, 10, 15), 0.1);
  }

  @Test
  public void bumpsAreNotATurn()
  {
    final TurnMeter meter = new TurnMeter();
    meter.onGravity(0, 0, 9.8);
    double sum = 0;
    for (int i = 0; i < 200; ++i)
      sum += meter.onRotation(i % 2 == 0 ? 2 : -2, 0, 0, mNow += STEP_S, 30);
    assertEquals(0, sum, 0.1);
  }

  @Test
  public void aHandIsNoticed()
  {
    final TurnMeter meter = new TurnMeter();
    meter.onGravity(0, 0, 9.8);
    rotate(meter, 0, 0, 0, 1, 25);
    assertTrue(Double.isNaN(rotate(meter, 2, 0, 0, 0.5, 25)));
    rotate(meter, 0, 0, 0, 3, 25);
    // Flat on the seat, faster than the tires would hold.
    assertTrue(Double.isNaN(rotate(meter, 0, 0, 1.2, 0.5, 25)));
    rotate(meter, 0, 0, 0, 3, 25);
    assertEquals(0, rotate(meter, 0, 0, 0, 1, 25), 0);
  }
}

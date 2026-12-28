package app.organicmaps.sdk.location;

/**
 * How far the car turns, from the gyroscope of a phone that lies or hangs in it in any position. Only the rotation
 * around the vertical is a turn of the car. Notices when it is the phone that is being turned.
 */
final class TurnMeter
{
  /** Bumps shake the phone to and fro, a hand turns it one way: only the mean over this time counts. */
  private static final double SMOOTHING_S = 0.3;
  /** A car does not lean faster, in radians per second. */
  private static final double MAX_LEANING = 0.5;
  /** The tires do not hold in a curve that is harder than this, in m/s2. */
  private static final double MAX_SIDE_ACCELERATION = 9;
  private static final double MIN_HAND_TURN = 0.6;
  /** No car turns faster, however slow it is. */
  private static final double MAX_TURN = 1.5;
  private static final double HANDLED_S = 1;
  private static final double MAX_GAP_S = 0.5;

  private double mUpX, mUpY, mUpZ;
  private boolean mHasUp;
  private double mLastS = Double.NaN;
  private double mMeanX, mMeanY, mMeanZ;
  private double mHandledUntilS = Double.NEGATIVE_INFINITY;

  /** The gravity sensor shows upwards when the phone stands still. */
  void onGravity(double x, double y, double z)
  {
    final double length = Math.sqrt(x * x + y * y + z * z);
    if (length < 1)
      return;
    mUpX = x / length;
    mUpY = y / length;
    mUpZ = z / length;
    mHasUp = true;
  }

  /**
   * @param x, y, z    in radians per second around the axes of the phone
   * @param speedMps   of the car
   * @return degrees the car turned since the last call, to the right is positive. NaN while the phone is being moved.
   */
  double onRotation(double x, double y, double z, double timeS, double speedMps)
  {
    final double passed = timeS - mLastS;
    mLastS = timeS;
    // Also after a pause: what happened in it is not known.
    if (!mHasUp || !(passed > 0) || passed > MAX_GAP_S)
    {
      mMeanX = mMeanY = mMeanZ = 0;
      return passed > MAX_GAP_S ? Double.NaN : 0;
    }

    final double weight = 1 - Math.exp(-passed / SMOOTHING_S);
    mMeanX += (x - mMeanX) * weight;
    mMeanY += (y - mMeanY) * weight;
    mMeanZ += (z - mMeanZ) * weight;
    final double meanTurn = mMeanX * mUpX + mMeanY * mUpY + mMeanZ * mUpZ;
    final double leaning =
        Math.sqrt(Math.max(0, mMeanX * mMeanX + mMeanY * mMeanY + mMeanZ * mMeanZ - meanTurn * meanTurn));
    final double turning = Math.abs(meanTurn);
    if (leaning > MAX_LEANING || turning > MAX_TURN
        || (turning > MIN_HAND_TURN && turning * speedMps > MAX_SIDE_ACCELERATION))
      mHandledUntilS = timeS + HANDLED_S;
    if (timeS < mHandledUntilS)
      return Double.NaN;

    // Counterclockwise seen from above is positive for the sensor.
    return -Math.toDegrees((x * mUpX + y * mUpY + z * mUpZ) * passed);
  }
}

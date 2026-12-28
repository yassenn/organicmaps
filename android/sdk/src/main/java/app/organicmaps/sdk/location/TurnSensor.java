package app.organicmaps.sdk.location;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.util.log.Logger;

/** Feeds the gyroscope of the phone to a {@link TurnMeter}. */
final class TurnSensor implements SensorEventListener
{
  private static final String TAG = TurnSensor.class.getSimpleName();

  interface Listener
  {
    /** @param degrees to the right since the last call, NaN if the phone was moved in the car. */
    void onTurn(double degrees);

    /** @return in meters per second */
    double getSpeed();
  }

  @Nullable
  private final SensorManager mSensorManager;
  @NonNull
  private final Listener mListener;
  @NonNull
  private TurnMeter mMeter = new TurnMeter();
  private boolean mStarted;
  private boolean mAvailable;

  TurnSensor(@NonNull Context context, @NonNull Listener listener)
  {
    mSensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
    mListener = listener;
  }

  /** @return false on a phone without a gyroscope. */
  boolean start()
  {
    if (mStarted)
      return mAvailable;
    mStarted = true;
    mMeter = new TurnMeter();
    if (mSensorManager == null)
      return false;
    final Sensor gyroscope = mSensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
    final Sensor gravity = mSensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
    final Handler handler = new Handler(Looper.getMainLooper());
    mAvailable = gyroscope != null && gravity != null
              && mSensorManager.registerListener(this, gravity, SensorManager.SENSOR_DELAY_UI, handler)
              && mSensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_UI, handler);
    if (!mAvailable)
      mSensorManager.unregisterListener(this);
    Logger.i(TAG, "available = " + mAvailable);
    return mAvailable;
  }

  void stop()
  {
    if (!mStarted)
      return;
    mStarted = false;
    mAvailable = false;
    if (mSensorManager != null)
      mSensorManager.unregisterListener(this);
  }

  @Override
  public void onSensorChanged(SensorEvent event)
  {
    if (event.sensor.getType() == Sensor.TYPE_GRAVITY)
    {
      mMeter.onGravity(event.values[0], event.values[1], event.values[2]);
      return;
    }
    mListener.onTurn(mMeter.onRotation(event.values[0], event.values[1], event.values[2], event.timestamp * 1.0E-9,
                                       mListener.getSpeed()));
  }

  @Override
  public void onAccuracyChanged(Sensor sensor, int accuracy)
  {}
}

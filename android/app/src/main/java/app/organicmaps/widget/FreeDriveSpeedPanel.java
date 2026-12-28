package app.organicmaps.widget;

import android.content.res.ColorStateList;
import android.location.Location;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.util.Pair;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.sdk.widgets.speedlimit.SpeedLimitView;
import app.organicmaps.util.UiUtils;
import app.scarpirates.drive.DrivingHabitsService;
import app.scarpirates.hazards.FreeDriveSpeed;

/**
 * F2 — drives the free-drive speedometer ({@code R.layout.map_free_drive_speed}): current speed,
 * the road's limit (read from the offline maps, as navigation does) and a short tone the first
 * time the driver goes more than the tolerance over the limit.
 */
public final class FreeDriveSpeedPanel
{
  // Below this the panel stays hidden, so there is no point in looking the road up.
  private static final double LOOKUP_MIN_SPEED_MPS = 5.0 / 3.6;
  private static final int TONE_MS = 300;

  private final FreeDriveSpeed mSpeed = new FreeDriveSpeed();
  @Nullable
  private ToneGenerator mTone;
  @Nullable
  private ColorStateList mDefaultColors;

  @UiThread
  public void update(@Nullable View panel, @NonNull Location location, boolean navigating, boolean soundOn)
  {
    final double speedMps = location.hasSpeed() ? location.getSpeed() : 0.0;
    double limitMps = -1.0;
    if (panel != null && !navigating && speedMps >= LOOKUP_MIN_SPEED_MPS)
    {
      limitMps = Framework.nativeGetRoadSpeedLimitMps(location.getLatitude(), location.getLongitude(),
                                                      location.hasBearing() ? location.getBearing() : -1.0);
      if (location.hasBearing())
        DrivingHabitsService.shareRoadLimit(location, limitMps);
    }
    final FreeDriveSpeed.State state = mSpeed.update(speedMps, limitMps, navigating);
    if (panel == null)
      return;

    UiUtils.showIf(state.getShowPanel(), panel);
    if (!state.getShowPanel())
      return;

    final Pair<String, String> speedAndUnits = StringUtils.nativeFormatSpeedAndUnits(speedMps);
    final TextView value = panel.findViewById(R.id.free_drive_speed_value);
    final TextView units = panel.findViewById(R.id.free_drive_speed_units);
    value.setText(speedAndUnits.first);
    units.setText(speedAndUnits.second);
    if (mDefaultColors == null)
      mDefaultColors = value.getTextColors();
    final ColorStateList colors =
        state.getOverspeed()
            ? ColorStateList.valueOf(ContextCompat.getColor(panel.getContext(), R.color.scar_severity_critical))
            : mDefaultColors;
    value.setTextColor(colors);
    units.setTextColor(colors);

    final SpeedLimitView limitView = panel.findViewById(R.id.free_drive_speed_limit);
    final Double limit = state.getLimitMps();
    UiUtils.showIf(limit != null, limitView);
    if (limit != null)
      limitView.setSpeedLimit(StringUtils.nativeFormatSpeed(limit), state.getOverspeed());

    if (state.getWarnNow() && soundOn)
      playWarning();
  }

  private void playWarning()
  {
    try
    {
      if (mTone == null)
        mTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
      mTone.startTone(ToneGenerator.TONE_PROP_BEEP2, TONE_MS);
    }
    catch (RuntimeException e)
    {
      // No audio device for tones (rare): the red speed still shows the warning.
      mTone = null;
    }
  }

  public void release()
  {
    if (mTone != null)
      mTone.release();
    mTone = null;
  }
}

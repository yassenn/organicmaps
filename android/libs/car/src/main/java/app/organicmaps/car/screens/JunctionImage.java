package app.organicmaps.car.screens;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.scarpirates.journey.Junction;
import app.scarpirates.journey.JunctionPicture;
import app.scarpirates.journey.JunctionSign;
import java.util.Objects;
import java.util.function.Supplier;

/** The picture of the junction ahead for the car, drawn once for each junction. */
final class JunctionImage
{
  @Nullable
  private Junction mJunction;
  @Nullable
  private JunctionSign mSign;
  private boolean mIsNight;
  @Nullable
  private Bitmap mBitmap;

  /**
   * @param region of the map the car is in; only asked for a new picture.
   * @return null when there is no junction to show now.
   */
  @Nullable
  Bitmap of(@NonNull Context context, @Nullable RoutingInfo info, boolean isNight, @NonNull Supplier<String> region)
  {
    final Junction junction = info == null ? null : Junction.of(info);
    final JunctionSign sign = junction == null ? null : JunctionSign.of(info);
    if (Objects.equals(junction, mJunction) && Objects.equals(sign, mSign) && isNight == mIsNight)
      return mBitmap;
    mJunction = junction;
    mSign = sign;
    mIsNight = isNight;
    mBitmap = junction == null ? null : JunctionPicture.bitmap(context, junction, sign, isNight, region.get());
    return mBitmap;
  }
}

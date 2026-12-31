package app.organicmaps.sdk.car.renderer;

import android.graphics.Bitmap;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.routing.LaneInfo;

/**
 * What the app itself draws over the car's map instead of the host's cards, which can't be see-through.
 *
 * @param directions null while there is no route to follow yet.
 */
public record DrivePanel(boolean isNight, @Nullable Directions directions, @NonNull Button button)
{
  /**
   * @param thenIcon the turn right after this one, 0 when there is none.
   * @param junction a picture of the junction ahead, in place of the lanes where there is room for it.
   */
  public record Directions(@DrawableRes int turnIcon, @NonNull String distance, @NonNull String street,
                           @DrawableRes int thenIcon, @Nullable LaneInfo[] lanes, @Nullable Bitmap junction,
                           @NonNull String timeLeft, @NonNull String arrival)
  {
  }

  public record Button(@DrawableRes int icon, @NonNull String title, @NonNull Runnable onTap)
  {
  }
}

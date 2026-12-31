package app.organicmaps.sdk.widgets.roadsigns;

import android.content.Context;
import android.graphics.Typeface;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

/** The letters on every sign: Overpass, a typeface made for road signs (SIL Open Font License). */
public final class RoadSignFont
{
  @Nullable
  private static volatile Typeface sTypeface;

  private RoadSignFont() {}

  @NonNull
  public static Typeface get(@NonNull Context context)
  {
    Typeface typeface = sTypeface;
    if (typeface == null)
    {
      typeface = ResourcesCompat.getFont(context, R.font.road_sign);
      if (typeface == null)
        typeface = Typeface.DEFAULT_BOLD;
      sTypeface = typeface;
    }
    return typeface;
  }
}

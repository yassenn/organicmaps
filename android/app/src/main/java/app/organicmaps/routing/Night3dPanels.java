package app.organicmaps.routing;

import android.content.res.ColorStateList;
import android.view.View;
import androidx.annotation.ColorRes;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.Night3dLook;
import app.organicmaps.util.ThemeUtils;
import java.util.ArrayList;
import java.util.List;

/** Paints the phone's navigation panels navy while the "3D night driving look" shows, and puts them back after it. */
final class Night3dPanels
{
  private static final class Panel
  {
    @NonNull
    private final View view;
    private final ColorStateList navy;
    private ColorStateList original;

    private Panel(@NonNull View view, @ColorRes int color)
    {
      this.view = view;
      this.navy = ContextCompat.getColorStateList(view.getContext(), color);
    }
  }

  private final List<Panel> mPanels = new ArrayList<>();
  // The light theme's dark text would be unreadable on navy: with a dark car display only the map changes.
  private final boolean mIsDarkTheme;
  private boolean mIsNavy = false;

  Night3dPanels(@NonNull View navigationFrame)
  {
    mIsDarkTheme = ThemeUtils.isDarkTheme(navigationFrame.getContext());
    add(navigationFrame, R.id.street_frame, R.color.night3d_panel);
    add(navigationFrame, R.id.nav_next_turn_frame, R.color.night3d_panel);
    add(navigationFrame, R.id.nav_next_next_turn_frame, R.color.night3d_panel_next);
    add(navigationFrame, R.id.nav_bottom_sheet, R.color.night3d_panel);
    add(navigationFrame, R.id.nav_bottom_sheet_nav_bar, R.color.night3d_panel);
  }

  private void add(@NonNull View frame, @IdRes int id, @ColorRes int color)
  {
    final View view = frame.findViewById(id);
    if (view != null)
      mPanels.add(new Panel(view, color));
  }

  /** Cheap when nothing changed, so it can be called on every navigation update. */
  void update()
  {
    final boolean navy = mIsDarkTheme && Night3dLook.isNightShowing();
    if (navy == mIsNavy)
      return;
    mIsNavy = navy;
    for (Panel panel : mPanels)
    {
      if (navy)
        panel.original = panel.view.getBackgroundTintList();
      panel.view.setBackgroundTintList(navy ? panel.navy : panel.original);
    }
  }
}

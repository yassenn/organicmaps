package app.organicmaps.routing;

import android.content.res.ColorStateList;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorRes;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.Night3dLook;
import app.organicmaps.util.ThemeUtils;
import java.util.ArrayList;
import java.util.List;

/** Paints the phone's navigation panels navy while the "3D driving look" shows, and puts them back after it. */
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
  // The next turn: its sign and distance are black in the dark theme, for a light blue panel.
  private final ImageView mTurn;
  private final TextView mDistance;
  private final ColorStateList mOnNavy;
  private ColorStateList mTurnOriginal;
  private ColorStateList mDistanceOriginal;
  // The light theme's dark text would be unreadable on navy: with a dark car display only the map changes.
  private final boolean mIsDarkTheme;
  private boolean mIsNavy = false;

  Night3dPanels(@NonNull View navigationFrame)
  {
    mIsDarkTheme = ThemeUtils.isDarkTheme(navigationFrame.getContext());
    final View nextTurn = navigationFrame.findViewById(R.id.nav_next_turn_frame);
    mTurn = nextTurn.findViewById(R.id.turn);
    mDistance = nextTurn.findViewById(R.id.distance);
    mOnNavy = ContextCompat.getColorStateList(navigationFrame.getContext(), R.color.white_primary);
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
    paint(mIsDarkTheme && Night3dLook.isNightShowing());
  }

  @VisibleForTesting
  void paint(boolean navy)
  {
    if (navy == mIsNavy)
      return;
    mIsNavy = navy;
    for (Panel panel : mPanels)
    {
      if (navy)
        panel.original = panel.view.getBackgroundTintList();
      panel.view.setBackgroundTintList(navy ? panel.navy : panel.original);
    }
    if (navy)
    {
      mTurnOriginal = mTurn.getImageTintList();
      mDistanceOriginal = mDistance.getTextColors();
    }
    mTurn.setImageTintList(navy ? mOnNavy : mTurnOriginal);
    mDistance.setTextColor(navy ? mOnNavy : mDistanceOriginal);
  }
}

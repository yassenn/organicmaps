package app.organicmaps.util.bottomsheet;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.R;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.util.Config;
import java.util.ArrayList;

public class MenuAdapter extends RecyclerView.Adapter<MenuAdapter.ViewHolder>
{
  private final ArrayList<MenuBottomSheetItem> dataSet;
  @Nullable
  private final MenuBottomSheetItem.OnClickListener onClickListener;

  public MenuAdapter(ArrayList<MenuBottomSheetItem> dataSet,
                     @Nullable MenuBottomSheetItem.OnClickListener onClickListener)
  {
    this.dataSet = dataSet;
    this.onClickListener = onClickListener;
  }

  private void onMenuItemClick(MenuBottomSheetItem item)
  {
    if (onClickListener != null)
      onClickListener.onClick();
    item.onClickListener.onClick();
  }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(ViewGroup viewGroup, int viewType)
  {
    View view = LayoutInflater.from(viewGroup.getContext()).inflate(R.layout.bottom_sheet_menu_item, viewGroup, false);
    return new ViewHolder(view);
  }

  @Override
  public void onBindViewHolder(ViewHolder viewHolder, final int position)
  {
    final MenuBottomSheetItem item = dataSet.get(position);
    final ImageView iv = viewHolder.getIconImageView();
    if (item.iconRes == R.drawable.ic_donate && Config.isNY())
    {
      iv.setImageResource(R.drawable.ic_christmas_tree);
      iv.setImageTintMode(null);
    }
    else
      iv.setImageResource(item.iconRes);
    viewHolder.getContainer().setOnClickListener((v) -> onMenuItemClick(item));
    viewHolder.getTitleTextView().setText(item.titleRes);
    TextView subtitle = viewHolder.getSubtitleTextView();
    if (item.subtitleRes != 0)
    {
      subtitle.setText(item.subtitleRes);
      subtitle.setVisibility(View.VISIBLE);
    }
    else
    {
      subtitle.setVisibility(View.GONE);
    }
    TextView badge = viewHolder.getBadgeTextView();
    if (item.badgeCount > 0)
    {
      badge.setText(String.valueOf(item.badgeCount));
      badge.setVisibility(View.VISIBLE);
    }
    else
    {
      badge.setVisibility(View.GONE);
    }

    if (item.iconRes == R.drawable.ic_track_recording_off && TrackRecorder.nativeIsTrackRecordingEnabled())
    {
      iv.setImageResource(R.drawable.ic_track_recording_on);
      iv.setImageTintMode(null);
      viewHolder.getTitleTextView().setText(R.string.stop_track_recording);
      badge.setBackgroundResource(R.drawable.track_recorder_badge);
      badge.setVisibility(View.VISIBLE);
    }

    // SCA-180 Rev 3 §R2 — report-sheet row chrome. A primary row is a filled accent pill
    // (Send report); everything else keeps the sheet's default chrome. A picture keeps its colours.
    final Context context = viewHolder.getContainer().getContext();
    if (item.primaryAction)
    {
      viewHolder.getTitleTextView().setTextColor(Color.WHITE);
      final Drawable pill = ContextCompat.getDrawable(context, R.drawable.bg_scar_primary_action);
      pill.setTint(ContextCompat.getColor(context, R.color.scar_accent));
      viewHolder.getContainer().setBackground(pill);
    }
    else
    {
      viewHolder.getContainer().setBackground(viewHolder.getDefaultContainerBackground());
      viewHolder.getTitleTextView().setTextColor(viewHolder.getDefaultTitleColor());
    }
    // A sign has to be read, so it gets the whole icon container.
    final ViewGroup.LayoutParams iconSize = iv.getLayoutParams();
    iconSize.width = iconSize.height =
        item.isPicture ? viewHolder.getIconContainer().getLayoutParams().width : viewHolder.getDefaultIconSize();
    iv.setLayoutParams(iconSize);
    ImageViewCompat.setImageTintList(iv, item.isPicture ? null : viewHolder.getDefaultIconTint());
  }

  @Override
  public int getItemCount()
  {
    return dataSet.size();
  }

  public static class ViewHolder extends RecyclerView.ViewHolder
  {
    private final LinearLayout container;
    private final FrameLayout iconContainer;
    private final ImageView iconImageView;
    private final TextView titleTextView;
    private final TextView subtitleTextView;
    private final TextView badgeTextView;
    @Nullable
    private final ColorStateList defaultIconTint;
    @Nullable
    private final Drawable defaultContainerBackground;
    private final int defaultTitleColor;
    private final int defaultIconSize;

    public ViewHolder(View view)
    {
      super(view);
      container = view.findViewById(R.id.bottom_sheet_menu_item);
      iconContainer = view.findViewById(R.id.bottom_sheet_menu_item_icon_container);
      iconImageView = view.findViewById(R.id.bottom_sheet_menu_item_icon);
      titleTextView = view.findViewById(R.id.bottom_sheet_menu_item_text);
      subtitleTextView = view.findViewById(R.id.bottom_sheet_menu_item_subtitle);
      badgeTextView = view.findViewById(R.id.bottom_sheet_menu_item_badge);
      // Defaults restored on rows that carry no picture / are not the primary action (row recycling).
      defaultIconTint = iconImageView.getImageTintList();
      defaultContainerBackground = container.getBackground();
      defaultTitleColor = titleTextView.getCurrentTextColor();
      defaultIconSize = iconImageView.getLayoutParams().width;
    }

    public int getDefaultIconSize()
    {
      return defaultIconSize;
    }

    @Nullable
    public Drawable getDefaultContainerBackground()
    {
      return defaultContainerBackground;
    }

    public int getDefaultTitleColor()
    {
      return defaultTitleColor;
    }

    public ImageView getIconImageView()
    {
      return iconImageView;
    }

    public FrameLayout getIconContainer()
    {
      return iconContainer;
    }

    @Nullable
    public ColorStateList getDefaultIconTint()
    {
      return defaultIconTint;
    }

    public TextView getTitleTextView()
    {
      return titleTextView;
    }

    public TextView getSubtitleTextView()
    {
      return subtitleTextView;
    }

    public TextView getBadgeTextView()
    {
      return badgeTextView;
    }

    public LinearLayout getContainer()
    {
      return container;
    }
  }
}

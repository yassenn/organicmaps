package app.organicmaps.util.bottomsheet;

public class MenuBottomSheetItem
{
  public final int titleRes;
  public final int iconRes;
  /** Optional second line (0 = none). Used by the hazard legend sheet rows. */
  public final int subtitleRes;
  public final int badgeCount;
  public final OnClickListener onClickListener;

  public MenuBottomSheetItem(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.subtitleRes = 0;
    this.badgeCount = 0;
    this.onClickListener = onClickListener;
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int badgeCount, OnClickListener onClickListener)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.subtitleRes = 0;
    this.badgeCount = badgeCount;
    this.onClickListener = onClickListener;
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int subtitleRes, int badgeCount,
                             OnClickListener onClickListener)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.subtitleRes = subtitleRes;
    this.badgeCount = badgeCount;
    this.onClickListener = onClickListener;
  }

  public interface OnClickListener
  {
    void onClick();
  }
}

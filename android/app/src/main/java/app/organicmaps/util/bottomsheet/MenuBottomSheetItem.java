package app.organicmaps.util.bottomsheet;

public class MenuBottomSheetItem
{
  public final int titleRes;
  public final int iconRes;
  /** Optional second line (0 = none). Used by the hazard legend sheet rows. */
  public final int subtitleRes;
  public final int badgeCount;
  /** The icon is a picture with its own colours, not a glyph to be tinted. */
  public final boolean isPicture;
  /**
   * SCA-180 Rev 3 §R2 — a primary action row: a filled pill (tinted with the app accent, white
   * text/glyph). The report sheet's "Send report" is the only primary row; everything else is a
   * secondary row. Keeps Fitts's Law satisfied — one unmistakable commit action.
   */
  public final boolean primaryAction;
  public final OnClickListener onClickListener;

  private MenuBottomSheetItem(int titleRes, int iconRes, int subtitleRes, int badgeCount,
                              boolean isPicture, boolean primaryAction,
                              OnClickListener onClickListener)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.subtitleRes = subtitleRes;
    this.badgeCount = badgeCount;
    this.isPicture = isPicture;
    this.primaryAction = primaryAction;
    this.onClickListener = onClickListener;
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, 0, 0, false, false, onClickListener);
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int badgeCount, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, 0, badgeCount, false, false, onClickListener);
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int subtitleRes, int badgeCount,
                             OnClickListener onClickListener)
  {
    this(titleRes, iconRes, subtitleRes, badgeCount, false, false, onClickListener);
  }

  /** A row with a picture, like a road sign, in place of the tinted icon. */
  public static MenuBottomSheetItem withPicture(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    return new MenuBottomSheetItem(titleRes, iconRes, 0, 0, true, false, onClickListener);
  }

  /** SCA-180 Rev 3 §R2 — a primary action row rendered as a filled accent pill, with a picture. */
  public static MenuBottomSheetItem primary(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    return new MenuBottomSheetItem(titleRes, iconRes, 0, 0, true, true, onClickListener);
  }

  public interface OnClickListener
  {
    void onClick();
  }
}

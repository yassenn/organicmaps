package app.organicmaps.util.bottomsheet;

public class MenuBottomSheetItem
{
  public final int titleRes;
  public final int iconRes;
  /** Optional second line (0 = none). Used by the hazard legend sheet rows. */
  public final int subtitleRes;
  public final int badgeCount;
  /**
   * SCA-180 Rev 3 §R2 — optional per-row icon chip. When {@link #chipColorRes} is non-zero the
   * icon sits inside a rounded chip whose fill is tinted with {@link #chipFillColorRes} and the
   * glyph itself is tinted with {@link #chipColorRes}. Used by the report sheet to carry the
   * Waze report palette (scar_report_*) per type. 0 = the sheet's default chrome (no chip).
   */
  public final int chipColorRes;
  public final int chipFillColorRes;
  /**
   * SCA-180 Rev 3 §R2 — a primary action row: a filled pill (tinted with the app accent, white
   * text/glyph). The report sheet's "Send report" is the only primary row; everything else is a
   * secondary row. Keeps Fitts's Law satisfied — one unmistakable commit action.
   */
  public final boolean primaryAction;
  public final OnClickListener onClickListener;

  private MenuBottomSheetItem(int titleRes, int iconRes, int subtitleRes, int badgeCount,
                              int chipColorRes, int chipFillColorRes, boolean primaryAction,
                              OnClickListener onClickListener)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.subtitleRes = subtitleRes;
    this.badgeCount = badgeCount;
    this.chipColorRes = chipColorRes;
    this.chipFillColorRes = chipFillColorRes;
    this.primaryAction = primaryAction;
    this.onClickListener = onClickListener;
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, 0, 0, 0, 0, false, onClickListener);
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int badgeCount, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, 0, badgeCount, 0, 0, false, onClickListener);
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int subtitleRes, int badgeCount,
                             OnClickListener onClickListener)
  {
    this(titleRes, iconRes, subtitleRes, badgeCount, 0, 0, false, onClickListener);
  }

  /**
   * SCA-180 Rev 3 §R2 — a row carrying a coloured icon chip: the glyph is tinted with
   * {@code chipColorRes} and the chip fill with {@code chipFillColorRes}. A static factory keeps
   * the signature unambiguous against the (title, icon, subtitle, badge, listener) constructor.
   */
  public static MenuBottomSheetItem withChip(int titleRes, int iconRes, int chipColorRes,
                                             int chipFillColorRes, OnClickListener onClickListener)
  {
    return new MenuBottomSheetItem(titleRes, iconRes, 0, 0, chipColorRes, chipFillColorRes, false,
                                   onClickListener);
  }

  /** SCA-180 Rev 3 §R2 — a primary action row rendered as a filled accent pill. */
  public static MenuBottomSheetItem primary(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    return new MenuBottomSheetItem(titleRes, iconRes, 0, 0, 0, 0, true, onClickListener);
  }

  public interface OnClickListener
  {
    void onClick();
  }
}

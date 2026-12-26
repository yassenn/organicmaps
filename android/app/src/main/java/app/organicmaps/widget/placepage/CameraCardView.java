package app.organicmaps.widget.placepage;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.util.UiUtils;
import app.scarpirates.hazards.CameraCard;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.UserDirection;
import com.google.android.material.button.MaterialButtonToggleGroup;

/**
 * The part of the place page for a camera tapped on the map: what it is, and the driver's answer
 * about the side it watches, to give, change or clear. A watched zone has no side and no choices.
 */
final class CameraCardView
{
  /** Puts the camera's name where the place page has its title. */
  interface TitleSetter
  {
    void setTitle(@NonNull String title);
  }

  private final Context mContext;
  private final View mRoot;
  private final TextView mSubtitle;
  private final TitleSetter mTitleSetter;
  private final TextView mHeading;
  private final TextView mAnswer;
  private final MaterialButtonToggleGroup mChoices;
  private final View mClear;

  /** The camera on the card; null while the place page shows anything else. */
  @Nullable
  private String mId;
  /** Only the answer to the latest request is shown: a tap must not be painted over by an older one. */
  private int mRequest;

  CameraCardView(@NonNull View placePage, @NonNull TextView subtitle, @NonNull TitleSetter titleSetter)
  {
    mContext = placePage.getContext();
    mRoot = placePage.findViewById(R.id.scar_camera_card);
    mSubtitle = subtitle;
    mTitleSetter = titleSetter;
    mHeading = mRoot.findViewById(R.id.scar_camera_heading);
    mAnswer = mRoot.findViewById(R.id.scar_camera_answer);
    mChoices = mRoot.findViewById(R.id.scar_camera_choices);
    mClear = mRoot.findViewById(R.id.scar_camera_clear);
    bind(R.id.scar_camera_ours, UserDirection.OURS);
    bind(R.id.scar_camera_opposite, UserDirection.OPPOSITE);
    bind(R.id.scar_camera_unsure, UserDirection.UNSURE);
    mClear.setOnClickListener(v -> onAnswer(null));
  }

  private void bind(int button, @NonNull UserDirection direction)
  {
    mRoot.findViewById(button).setOnClickListener(v -> onAnswer(direction));
  }

  /** Shows the card when [object] is a camera, and takes it away when it is not. */
  void refresh(@NonNull MapObject object)
  {
    // A favourite, a track or a route point made at a camera stays what it is.
    final boolean isMark = object.getClass() == MapObject.class && object.getRoutePointInfo() == null;
    final String id = object.getSubtitle();
    if (!isMark || !CameraCard.isCameraId(id, object.hasRawTypes()))
    {
      mId = null;
      mRequest++;
      UiUtils.hide(mRoot);
      return;
    }
    if (!id.equals(mId))
      UiUtils.hide(mRoot);
    mId = id;
    // The core's subtitle is the id, which means nothing to the driver.
    UiUtils.hide(mSubtitle);
    final int request = ++mRequest;
    CameraCard.load(mContext, id, info -> show(request, info));
  }

  private void onAnswer(@Nullable UserDirection answer)
  {
    if (mId == null)
      return;
    showAnswer(answer);
    final int request = ++mRequest;
    CameraCard.answer(mContext, mId, answer, info -> show(request, info));
  }

  private void show(int request, @Nullable CameraCard.Info info)
  {
    if (request != mRequest)
      return;
    UiUtils.show(mRoot);
    if (info == null)
    {
      UiUtils.hide(mSubtitle, mHeading, mChoices, mClear);
      mAnswer.setText(R.string.scar_camera_gone);
      return;
    }
    mTitleSetter.setTitle(mContext.getString(title(info)));
    UiUtils.setTextAndHideIfEmpty(mSubtitle, subtitle(info));
    final Integer heading = info.camera.getHeading();
    UiUtils.showIf(heading != null && !info.isZone, mHeading);
    if (heading != null)
    {
      final String[] compass = mContext.getResources().getStringArray(R.array.scar_camera_compass);
      mHeading.setText(mContext.getString(R.string.scar_camera_heading, compass[CameraCard.compassEighth(heading)]));
    }
    if (info.isZone)
    {
      UiUtils.hide(mChoices, mClear);
      mAnswer.setText(R.string.scar_camera_both_ways);
      return;
    }
    UiUtils.show(mChoices);
    showAnswer(info.answer);
  }

  private void showAnswer(@Nullable UserDirection answer)
  {
    mAnswer.setText(answerText(answer));
    UiUtils.showIf(answer != null, mClear);
    if (answer == null)
      mChoices.clearChecked();
    else
      mChoices.check(switch (answer) {
        case OURS -> R.id.scar_camera_ours;
        case OPPOSITE -> R.id.scar_camera_opposite;
        case UNSURE -> R.id.scar_camera_unsure;
      });
  }

  @StringRes
  static int answerText(@Nullable UserDirection answer)
  {
    if (answer == null)
      return R.string.scar_camera_answer_none;
    return switch (answer)
    {
      case OURS -> R.string.scar_camera_answer_ours;
      case OPPOSITE -> R.string.scar_camera_answer_opposite;
      case UNSURE -> R.string.scar_camera_answer_unsure;
    };
  }

  @StringRes
  static int title(@NonNull CameraCard.Info info)
  {
    if (info.isZone)
      return R.string.scar_camera_zone;
    final HazardType type = info.camera.getType();
    if (type == HazardType.MOBILE_CAMERA)
      return R.string.scar_camera_mobile;
    return type == HazardType.RED_LIGHT_CAMERA ? R.string.scar_camera_red_light : R.string.scar_camera_fixed;
  }

  /** "N-340 · Source: OpenStreetMap"; whichever of the two is known. */
  @NonNull
  private String subtitle(@NonNull CameraCard.Info info)
  {
    final String road = info.camera.getRoad();
    final String source = info.source == null ? "" : sourceText(info.source);
    if (TextUtils.isEmpty(road))
      return source;
    return source.isEmpty() ? road : road + " · " + source;
  }

  @NonNull
  private String sourceText(@NonNull CameraCard.Source source)
  {
    return switch (source)
    {
      case OSM -> publisher("OpenStreetMap");
      case DGT -> publisher("DGT");
      case SCT -> publisher("Servei Català de Trànsit");
      case MADRID -> publisher(mContext.getString(R.string.scar_camera_source_madrid));
      case LUFOP -> publisher("Lufop.net");
      case DRIVER -> mContext.getString(R.string.scar_camera_source_driver);
      case REPORT -> mContext.getString(R.string.scar_camera_source_report);
    };
  }

  @NonNull
  private String publisher(@NonNull String name)
  {
    return mContext.getString(R.string.scar_camera_source, name);
  }
}

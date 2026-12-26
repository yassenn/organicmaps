package app.organicmaps.car.screens;

import androidx.car.app.CarContext;
import androidx.annotation.NonNull;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MessageInfo;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.R;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.scarpirates.hazards.HazardAlert;
import app.scarpirates.hazards.HazardAlertService;
import app.scarpirates.hazards.RadarHere;
import app.scarpirates.hazards.WatchedZone;
import app.scarpirates.hazards.HazardTypeKt;

/**
 * Free-driving car screen (SCA-2 §7): the upstream NavigationTemplate with a
 * hazards alert listener layered on top. An approaching hazard shows as the
 * template's message row (visual) and is spoken by HazardAlertService through
 * the shared TtsPlayer (voice), both driven by the same engine state so the
 * phone and the car never double-alert. No custom drawing — templates only.
 */
public class FreeDriveScreen extends BaseMapScreen implements DefaultLifecycleObserver
{
  // One instance: a fresh this::onHazardAlert in onStop would not match the one added in
  // onStart, so the listener was never removed and piled up on every start.
  private final HazardAlertService.Listener mHazardAlertListener = this::onHazardAlert;
  private final RadarHere.Listener mRadarHereListener = this::onRadarHere;
  /** Whether the template on screen offers "Radar here". */
  private boolean mRadarHereShown;

  public FreeDriveScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                         @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    HazardAlertService.addListener(mHazardAlertListener);
    RadarHere.addListener(mRadarHereListener);
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    HazardAlertService.removeListener(mHazardAlertListener);
    RadarHere.removeListener(mRadarHereListener);
  }

  private void onRadarHere(boolean offered)
  {
    if (offered != mRadarHereShown)
      invalidate();
  }

  private void onHazardAlert(@NonNull HazardAlert alert)
  {
    // Hold the alert for the next template build, then refresh; speak()
    // already happened in the service (voice toggle + TTS readiness checked
    // there), so the car only renders the visual part.
    CurrentHazardAlert.set(alert);
    invalidate();
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder();
    builder.setMapActionStrip(
        UiHelpers.createMapActionStrip(getCarContext(), getSurfaceRenderer(), getLocationHelper()));
    builder.setActionStrip(createActionStrip());

    final HazardAlert alert = CurrentHazardAlert.get();
    if (alert != null)
    {
      final MessageInfo.Builder message = new MessageInfo.Builder(
          getCarContext().getString(R.string.hazards_row_title_prefix) + " "
              + HazardTypeKt.wireName(WatchedZone.shownType(alert.getHazard())).replace('_', ' ')
              + ", " + (alert.getZoneKm() != null ? "next " + alert.getZoneKm() + " km"
                                                  : (int) alert.getDistanceM() + " m"));
      builder.setNavigationInfo(message.build());
    }

    return builder.build();
  }

  @NonNull
  private ActionStrip createActionStrip()
  {
    final Action.Builder finishActionBuilder = new Action.Builder();
    finishActionBuilder.setIcon(
        new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_close)).build());
    finishActionBuilder.setOnClickListener(this::finish);

    final ActionStrip.Builder builder = new ActionStrip.Builder();
    mRadarHereShown = RadarHere.isOffered(System.currentTimeMillis());
    if (mRadarHereShown)
      builder.addAction(UiHelpers.createRadarHereAction(getCarContext()));
    builder.addAction(finishActionBuilder.build());
    builder.addAction(UiHelpers.createSettingsAction(this, getSurfaceRenderer()));
    return builder.build();
  }
}

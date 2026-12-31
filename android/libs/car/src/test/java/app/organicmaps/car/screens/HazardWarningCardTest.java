package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.location.Location;
import android.os.Looper;
import androidx.car.app.model.Action;
import androidx.car.app.navigation.model.MessageInfo;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.lifecycle.LifecycleRegistry;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.SensorHelper;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardAlertService;
import app.scarpirates.hazards.HazardSettings;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.HazardWarning;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class HazardWarningCardTest
{
  private final Context mContext = RuntimeEnvironment.getApplication();
  private int mRefreshes = 0;

  private NavigationTemplate template(HazardWarningCard card)
  {
    final Runnable nothing = () -> {};
    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder().setActionStrip(
        MapScreen.createActionStrip(mContext, null, nothing, nothing, nothing, nothing));
    card.addTo(builder);
    return builder.build();
  }

  private static void waitFor(BooleanSupplier condition) throws InterruptedException
  {
    final long deadline = System.nanoTime() + 10_000_000_000L;
    while (!condition.getAsBoolean() && System.nanoTime() < deadline)
    {
      Thread.sleep(10);
      shadowOf(Looper.getMainLooper()).idle();
    }
    assertTrue(condition.getAsBoolean());
  }

  private static void driveTo(double lat)
  {
    final Location location = new Location("test");
    location.setLatitude(lat);
    location.setLongitude(-3.0);
    location.setBearing(0);
    location.setSpeed(25);
    HazardAlertService.onLocationChanged(location);
  }

  private static int signOf(MessageInfo message)
  {
    return Objects.requireNonNull(Objects.requireNonNull(message.getImage()).getIcon()).getResId();
  }

  @Test
  public void contentIsTypeDistanceAndLimit()
  {
    final MessageInfo camera = HazardWarningCard.createMessage(
        mContext, new HazardWarning(HazardType.FIXED_CAMERA, 450, null, 25.0), "90 km/h");
    assertEquals("450 m: fixed camera", Objects.requireNonNull(camera.getTitle()).toString());
    assertEquals("Speed limit: 90 km/h", Objects.requireNonNull(camera.getText()).toString());
    assertEquals(app.scarpirates.hazards.R.drawable.scar_sign_radar_es, signOf(camera));

    final MessageInfo moroccan = HazardWarningCard.createMessage(
        mContext, new HazardWarning(HazardType.FIXED_CAMERA, 450, null, 25.0, false, true), "90 km/h");
    assertEquals(app.scarpirates.hazards.R.drawable.scar_sign_radar_ma, signOf(moroccan));

    final MessageInfo zone = HazardWarningCard.createMessage(
        mContext, new HazardWarning(HazardType.POSSIBLE_RADAR, 0, 7, null), null);
    final MessageInfo approximate = HazardWarningCard.createMessage(
        mContext, new HazardWarning(HazardType.POSSIBLE_RADAR, 0, 7, null, true), null);
    assertEquals("Next 7 km: possible radar, approximate",
                 Objects.requireNonNull(approximate.getTitle()).toString());
    assertEquals("Next 7 km: possible radar", Objects.requireNonNull(zone.getTitle()).toString());
    assertNull(zone.getText());
  }

  /** From a location fix to the template, through the real service. */
  @Test
  public void aStartedScreenShowsTheWarningAndAStoppedOneIsLeftAlone() throws InterruptedException
  {
    new HazardSettings(mContext).setVoiceEnabled(false);
    final HazardStore store = new HazardStore(mContext);
    store.upsert(List.of(new Hazard("camera", HazardType.FIXED_CAMERA, 40.004, -3.0, null, "2026-12-22T00:00:00Z", null,
                                    0, 0, null, null, null, null)));
    store.close();
    HazardAlertService.start(mContext, new LocationHelper(mContext, new SensorHelper(mContext)));
    shadowOf(Looper.getMainLooper()).idle();

    final HazardWarningCard card = new HazardWarningCard(mContext, () -> mRefreshes++);
    final LifecycleRegistry lifecycle = LifecycleRegistry.createUnsafe(() -> null);
    assertNull(template(card).getNavigationInfo());

    card.onStart(() -> lifecycle);
    driveTo(40.0);
    waitFor(() -> HazardAlertService.getCurrentWarning() != null);
    assertEquals(1, mRefreshes);
    final NavigationTemplate shown = template(card);
    assertNotNull(shown.getNavigationInfo());
    final List<Action> buttons = Objects.requireNonNull(shown.getActionStrip()).getActions();
    assertEquals(4, buttons.size());

    // Another screen covers this one: it is not refreshed, and has the right content when it is back.
    card.onStop(() -> lifecycle);
    driveTo(40.0042); // 20 m past it
    waitFor(() -> HazardAlertService.getCurrentWarning() == null);
    assertEquals(1, mRefreshes);
    card.onStart(() -> lifecycle);
    assertEquals(2, mRefreshes);
    assertNull(template(card).getNavigationInfo());
    card.onStop(() -> lifecycle);
    card.onStart(() -> lifecycle);
    assertEquals(2, mRefreshes);
    card.onStop(() -> lifecycle);
  }
}

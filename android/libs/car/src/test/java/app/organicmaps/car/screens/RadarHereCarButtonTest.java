package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.location.Location;
import android.os.Looper;
import androidx.car.app.OnDoneCallback;
import androidx.car.app.model.Action;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import app.organicmaps.car.R;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.SensorHelper;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardAlertService;
import app.scarpirates.hazards.HazardFix;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.RadarHere;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RadarHereCarButtonTest
{
  private final Context mContext = RuntimeEnvironment.getApplication();
  private final List<String> mToasts = new ArrayList<>();
  private int mRefreshes;

  private RadarHereCarButton button(LifecycleRegistry registry, boolean isAnywhere)
  {
    return new RadarHereCarButton(mContext, registry, isAnywhere,
                                  () -> mRefreshes++, text -> mToasts.add(mContext.getString(text)));
  }

  private static String title(RadarHereCarButton button)
  {
    return button.createAction().getTitle().toString();
  }

  private static void press(Action action)
  {
    action.getOnClickDelegate().sendClick(new OnDoneCallback() {});
    shadowOf(Looper.getMainLooper()).idle();
  }

  /** On an ordinary road, driving north, the fix just taken. */
  private static void onARoad() throws ReflectiveOperationException
  {
    set("zone", null);
    final Constructor<?> place = Class.forName(RadarHere.class.getName() + "$Place").getDeclaredConstructors()[0];
    place.setAccessible(true);
    set("place", place.newInstance(new HazardFix(35.0, -5.0, 0.0, 20.0, null, Collections.emptySet(), Collections.emptySet()), 5f,
                                   System.currentTimeMillis()));
  }

  private int marks() throws Exception
  {
    final Field writes = RadarHere.class.getDeclaredField("writes");
    writes.setAccessible(true);
    ((ExecutorService) writes.get(RadarHere.INSTANCE)).submit(() -> {}).get();
    shadowOf(Looper.getMainLooper()).idle();
    final HazardStore store = new HazardStore(mContext);
    try
    {
      return store.marks("2026-01-01T00:00:00Z").size();
    }
    finally
    {
      store.close();
    }
  }

  private static void set(String name, Object value) throws ReflectiveOperationException
  {
    final Field field = RadarHere.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(RadarHere.INSTANCE, value);
  }

  /** In a zone, the last fix [ageMs] ago. */
  private static void inZone(long ageMs) throws ReflectiveOperationException
  {
    set("zone", zone());
    set("checkedAtMs", System.currentTimeMillis() - ageMs);
  }

  /** Before too: other tests of this run drive through the real service, whose last fix stays. */
  @Before
  @After
  public void leave() throws ReflectiveOperationException
  {
    set("zone", null);
    set("place", null);
    set("saved", null);
  }

  @Test
  public void onAnyRoadOneTapSavesAndTheSameButtonUndoes() throws Exception
  {
    final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(() -> null);
    final RadarHereCarButton button = button(registry, true);
    registry.setCurrentState(Lifecycle.State.STARTED);
    onARoad();
    final Action radar = button.createAction();
    assertEquals("Radar here", radar.getTitle().toString());
    mRefreshes = 0;
    press(radar);
    assertEquals("the screen changes at once", 1, mRefreshes);
    assertEquals("Undo", title(button));
    assertEquals(1, marks());
    assertEquals(List.of("Radar saved"), mToasts);

    // The second tap of a double tap, on the old button or on the new one.
    press(radar);
    press(button.createAction());
    assertEquals(1, marks());
    assertEquals(1, mToasts.size());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHereCarButton.DEAF_MS));
    press(button.createAction());
    assertEquals(0, marks());
    assertEquals(List.of("Radar saved", "Radar removed"), mToasts);
    final Action again = button.createAction();
    assertEquals("Radar here", again.getTitle().toString());
    press(again);
    assertEquals("a double tap on Undo saves nothing", 0, marks());
  }

  @Test
  public void thePanelsButtonSavesAndUndoesToo() throws Exception
  {
    final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(() -> null);
    final RadarHereCarButton button = button(registry, true);
    registry.setCurrentState(Lifecycle.State.STARTED);
    onARoad();
    mRefreshes = 0;
    assertEquals("Radar here", button.createPanelButton().title());
    button.createPanelButton().onTap().run();
    assertEquals("the panel changes at once", 1, mRefreshes);
    assertEquals(1, marks());
    assertEquals("Undo", button.createPanelButton().title());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHereCarButton.DEAF_MS));
    button.createPanelButton().onTap().run();
    assertEquals(0, marks());
    assertEquals("Radar here", button.createPanelButton().title());
  }

  @Test
  public void aFixOfTheRealServiceIsWhereItSaves() throws Exception
  {
    HazardAlertService.start(mContext, new LocationHelper(mContext, new SensorHelper(mContext)));
    shadowOf(Looper.getMainLooper()).idle();
    final Location location = new Location("test");
    location.setLatitude(41.0);
    location.setLongitude(-3.0);
    location.setBearing(0);
    location.setSpeed(25);
    HazardAlertService.onLocationChanged(location);
    press(button(LifecycleRegistry.createUnsafe(() -> null), true).createAction());
    assertEquals(1, marks());
  }

  @Test
  public void withoutAFixItSavesNothingAndSaysSo() throws Exception
  {
    final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(() -> null);
    final RadarHereCarButton button = button(registry, true);
    registry.setCurrentState(Lifecycle.State.STARTED);
    press(button.createAction());
    assertEquals(List.of(mContext.getString(R.string.hazards_radar_here_no_position)), mToasts);
    assertEquals(0, marks());
    assertEquals("Radar here", title(button));
  }

  @Test
  public void awayFromAZoneTheOpeningMapHasNoButton() throws ReflectiveOperationException
  {
    onARoad();
    assertNull(button(LifecycleRegistry.createUnsafe(() -> null), false).createAction());
  }

  @Test
  public void withoutFixesItGoesAwayAfterTheTimeItGoesOnThePhone() throws ReflectiveOperationException
  {
    final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(() -> null);
    final RadarHereCarButton button = button(registry, false);
    inZone(0);
    registry.setCurrentState(Lifecycle.State.STARTED);
    assertEquals(1, mRefreshes);
    assertEquals("Radar here", title(button));

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHere.LOST_MS - 1_000));
    assertEquals("still in the zone", 1, mRefreshes);

    // The last fix is too old now: no listener call comes to say so.
    inZone(RadarHere.LOST_MS + 1_000);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
    assertEquals(2, mRefreshes);
    assertNull(button.createAction());

    registry.setCurrentState(Lifecycle.State.CREATED);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
    assertEquals("nothing is left waiting", 2, mRefreshes);
  }

  private static Hazard zone()
  {
    return new Hazard("ma-bo7052-row-1", HazardType.POSSIBLE_RADAR, 35.0, -5.0, null, "2021-12-30T00:00:00Z", null, 0, 0,
                      null, null, null, null);
  }
}

package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.RadarHere;
import java.lang.reflect.Field;
import java.time.Duration;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RadarHereCarButtonTest
{
  private int mRefreshes;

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

  @After
  public void leave() throws ReflectiveOperationException
  {
    set("zone", null);
  }

  @Test
  public void withoutFixesItGoesAwayAfterTheTimeItGoesOnThePhone() throws ReflectiveOperationException
  {
    final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(() -> null);
    final RadarHereCarButton button = new RadarHereCarButton(registry, () -> mRefreshes++);
    inZone(0);
    registry.setCurrentState(Lifecycle.State.STARTED);
    assertEquals(1, mRefreshes);
    assertTrue(button.isOffered());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHere.LOST_MS - 1_000));
    assertEquals("still in the zone", 1, mRefreshes);

    // The last fix is too old now: no listener call comes to say so.
    inZone(RadarHere.LOST_MS + 1_000);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
    assertEquals(2, mRefreshes);
    assertFalse(button.isOffered());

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

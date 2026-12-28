package app.organicmaps.car.screens;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Template;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import app.scarpirates.trucks.LimitKind;
import app.scarpirates.trucks.TruckLimit;
import app.scarpirates.trucks.TruckSpot;
import app.scarpirates.trucks.TruckWarning;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TruckWarningAlertTest
{
  private final TruckWarningAlert mAlert = new TruckWarningAlert(screen());

  private static Screen screen()
  {
    final LifecycleOwner owner = new LifecycleOwner() {
      private final LifecycleRegistry mLifecycle = new LifecycleRegistry(this);

      @NonNull
      @Override
      public Lifecycle getLifecycle()
      {
        return mLifecycle;
      }
    };
    return new Screen(CarContext.create(owner.getLifecycle())) {
      @NonNull
      @Override
      public Template onGetTemplate()
      {
        throw new UnsupportedOperationException();
      }
    };
  }

  private boolean isDue(int distanceM, int heightCm, double startM)
  {
    final TruckLimit limit = new TruckLimit(LimitKind.HEIGHT, heightCm, 0, false, false);
    return mAlert.isDue(new TruckWarning(List.of(new TruckSpot(limit, startM, startM, 40.0, -3.0)), distanceM));
  }

  @Test
  public void shownWhenItComesUpAndOnceShortlyBefore()
  {
    assertTrue(isDue(900, 380, 3000));
    for (int m = 880; m > 400; m -= 20)
      assertFalse(isDue(m, 380, 3000));
    assertTrue(isDue(400, 380, 3000));
    // The distance trembles, and a new route counts its metres from another place.
    for (int m : new int[] {380, 420, 390, 500, 200, 0})
      assertFalse(isDue(m, 380, 700));
  }

  @Test
  public void shownAgainOnTheWayBack()
  {
    assertTrue(isDue(300, 380, 3000));
    assertFalse(isDue(0, 380, 3000));
    assertTrue(isDue(900, 380, 9000));
    assertFalse(isDue(700, 380, 9000));
    assertTrue(isDue(390, 380, 9000));
  }

  @Test
  public void anotherLimitIsShownAtOnce()
  {
    assertTrue(isDue(300, 380, 3000));
    assertTrue(isDue(300, 350, 3000));
  }
}

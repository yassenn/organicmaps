package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.navigation.model.NavigationTemplate;
import app.organicmaps.car.util.UiHelpers;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MapScreenTest
{
  private static ActionStrip strip()
  {
    return strip(null);
  }

  private static ActionStrip strip(Action radarHere)
  {
    final Runnable nothing = () -> {};
    return MapScreen.createActionStrip(RuntimeEnvironment.getApplication(), radarHere, nothing, nothing, nothing, nothing);
  }

  @Test
  public void templateAcceptsTheButtonsWithoutAPanel()
  {
    // The builder throws when the strip breaks the template's limits.
    final NavigationTemplate template = new NavigationTemplate.Builder().setActionStrip(strip()).build();
    assertNull(template.getNavigationInfo());
    assertNull(template.getDestinationTravelEstimate());
  }

  @Test
  public void buttonsAreIconsAndOnlyTheMenuStaysVisible()
  {
    final List<Action> actions = strip().getActions();
    assertEquals(4, actions.size());
    for (final Action action : actions)
    {
      assertNotNull(action.getIcon());
      assertNull(action.getTitle());
      assertNotNull(action.getOnClickDelegate());
    }
    for (int i = 0; i < 3; i++)
      assertFalse(isPersistent(actions.get(i)));
    assertTrue(isPersistent(actions.get(3)));
  }

  @Test
  public void onARadarZoneTheFirstButtonIsRadarHere()
  {
    final Action radarHere = UiHelpers.createRadarHereAction(RuntimeEnvironment.getApplication(), false, () -> {});
    final ActionStrip strip = strip(radarHere);
    new NavigationTemplate.Builder().setActionStrip(strip).build();
    assertEquals(4, strip.getActions().size());
    assertEquals(radarHere, strip.getActions().get(0));
    assertTrue(isPersistent(strip.getActions().get(3)));
  }

  @Test
  public void navigationTakesRadarHereWithVoiceSettingsAndStop()
  {
    for (final boolean isUndo : new boolean[] {false, true})
    {
      final Action radarHere = UiHelpers.createRadarHereAction(RuntimeEnvironment.getApplication(), isUndo, () -> {});
      final List<Action> others = strip().getActions().subList(0, 3);
      final ActionStrip strip =
          NavigationScreen.createActionStrip(radarHere, others.get(0), others.get(1), others.get(2));
      new NavigationTemplate.Builder().setActionStrip(strip).build();
      assertEquals(List.of(radarHere, others.get(0), others.get(1), others.get(2)), strip.getActions());
      assertTrue("there when the host hides the others", isPersistent(radarHere));
    }
  }

  private static boolean isPersistent(Action action)
  {
    return (action.getFlags() & Action.FLAG_IS_PERSISTENT) != 0;
  }
}

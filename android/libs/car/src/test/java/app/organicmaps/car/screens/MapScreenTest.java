package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.navigation.model.NavigationTemplate;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 34)
public class MapScreenTest
{
  private static ActionStrip strip()
  {
    final Runnable nothing = () -> {};
    return MapScreen.createActionStrip(RuntimeEnvironment.getApplication(), nothing, nothing, nothing, nothing);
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

  private static boolean isPersistent(Action action)
  {
    return (action.getFlags() & Action.FLAG_IS_PERSISTENT) != 0;
  }
}

package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class HazardsScreenTest
{
  @Test
  public void withoutALocationTheScreenSaysItIsWaiting()
  {
    final Context context = RuntimeEnvironment.getApplication();
    // Throws when the template is loading and has a list at the same time, which used to crash the car app.
    final ListTemplate template = HazardsScreen.createTemplate(context, HazardsScreen.createWaitingList(context));

    assertFalse(template.isLoading());
    final ItemList list = template.getSingleList();
    assertNotNull(list);
    assertTrue(list.getItems().isEmpty());
    assertNotNull(list.getNoItemsMessage());
    assertEquals(context.getString(app.scarpirates.fuel.R.string.fuel_waiting_location),
                 list.getNoItemsMessage().toString());
  }

  @Test
  public void aRedLightCameraIsNamed()
  {
    assertEquals("Red-light camera", HazardsScreen.typeName(app.scarpirates.hazards.HazardType.RED_LIGHT_CAMERA));
  }
}

package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.car.app.model.Row;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TruckLimitsScreensTest
{
  @Test
  public void withoutATruckTheRouteScreenIsAsBefore()
  {
    assertNull(PlaceScreen.createTruckRow(List.of()));
  }

  @Test
  public void theSummaryFitsOneRow()
  {
    final Row row = PlaceScreen.createTruckRow(List.of("limits", "bridges", "no data", "not set"));
    assertEquals("limits", row.getTitle().toString());
    assertEquals(2, row.getTexts().size());
    assertEquals("bridges", row.getTexts().get(0).toString());
    assertEquals("no data · not set", row.getTexts().get(1).toString());
  }
}

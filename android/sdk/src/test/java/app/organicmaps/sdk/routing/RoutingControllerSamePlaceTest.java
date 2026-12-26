package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.organicmaps.sdk.bookmarks.data.MapObject;
import org.junit.Test;

public class RoutingControllerSamePlaceTest
{
  private static MapObject at(@MapObject.MapObjectType int type, String title, double lat, double lon)
  {
    return MapObject.createMapObject(type, title, "", lat, lon);
  }

  @Test
  public void samePlaceIsRecognisedHoweverItWasPicked()
  {
    final MapObject saved = at(MapObject.API_POINT, "Home", 41.39, 2.17);
    assertTrue(RoutingController.isSamePlace(saved, at(MapObject.POI, "Home", 41.39, 2.17)));
    assertTrue(RoutingController.isSamePlace(saved, at(MapObject.SEARCH, "Some street 1", 41.39, 2.17)));
    assertTrue(RoutingController.isSamePlace(saved, at(MapObject.MY_POSITION, "", 41.39, 2.17)));
    // Stored route points go through mercator and back.
    assertTrue(RoutingController.isSamePlace(saved, at(MapObject.POI, "Home", 41.39 + 1e-12, 2.17 - 1e-12)));
  }

  @Test
  public void neighboursAndMissingEndsAreNotTheSamePlace()
  {
    final MapObject home = at(MapObject.POI, "Home", 41.39, 2.17);
    // About one metre away in each direction, with the same name.
    assertFalse(RoutingController.isSamePlace(home, at(MapObject.POI, "Home", 41.39001, 2.17)));
    assertFalse(RoutingController.isSamePlace(home, at(MapObject.POI, "Home", 41.39, 2.17001)));
    assertFalse(RoutingController.isSamePlace(home, null));
    assertFalse(RoutingController.isSamePlace(null, home));
    assertFalse(RoutingController.isSamePlace(null, null));
  }
}

package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.car.app.OnDoneCallback;
import androidx.car.app.model.Action;
import androidx.car.app.model.Alert;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.OnClickDelegate;
import androidx.car.app.model.Row;
import app.organicmaps.sdk.routing.CarDirection;
import app.organicmaps.sdk.routing.LaneInfo;
import app.organicmaps.sdk.routing.LaneWay;
import app.organicmaps.sdk.routing.PedestrianDirection;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.Distance;
import app.scarpirates.journey.DriveCards;
import app.scarpirates.journey.FoundStop;
import app.scarpirates.journey.RouteStop;
import app.scarpirates.journey.Service;
import app.scarpirates.journey.StopFilter;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** What the car shows of the drive tools. The templates check their own rules when they are built. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DriveScreensTest
{
  private final Context mContext = RuntimeEnvironment.getApplication();
  private final List<String> mCalls = new ArrayList<>();

  private static void click(OnClickDelegate delegate)
  {
    delegate.sendClick(new OnDoneCallback() {});
  }

  private static List<Row> rows(ListTemplate template)
  {
    final ItemList list = template.getSingleList();
    assertNotNull(list);
    return list.getItems().stream().map(item -> (Row) item).toList();
  }

  private static List<String> titles(ListTemplate template)
  {
    return rows(template).stream().map(row -> row.getTitle().toString()).toList();
  }

  static RoutingInfo info(double metersToTurn, String street, LaneInfo[] lanes) throws ReflectiveOperationException
  {
    final Constructor<?> constructor = RoutingInfo.class.getDeclaredConstructors()[0];
    constructor.setAccessible(true);
    final Distance toTurn = new Distance(metersToTurn, String.valueOf((int) metersToTurn), (byte) 0);
    final Distance toTarget = new Distance(12, "12", (byte) 1);
    return (RoutingInfo) constructor.newInstance(toTarget, toTurn, "AP-7", street, null, "", null, 10.0,
                                                 CarDirection.ExitHighwayToRight, CarDirection.NoTurn,
                                                 PedestrianDirection.values()[0], 0, 600, lanes, 33.0, false, false);
  }

  static LaneInfo[] exitLanes()
  {
    final LaneInfo through = new LaneInfo(new LaneWay[] {LaneWay.Through}, LaneWay.None);
    return new LaneInfo[] {through, through, new LaneInfo(new LaneWay[] {LaneWay.SlightRight}, LaneWay.SlightRight)};
  }

  @Test
  public void theJunctionIsDrawnOncePerJunction() throws Exception
  {
    final JunctionImage image = new JunctionImage();
    final int[] asked = {0};
    assertNull("too far", image.of(mContext, info(2000, "Mollet", exitLanes()), false, () -> "Spain"));
    final Bitmap first = image.of(mContext, info(700, "Mollet", exitLanes()), false, () -> {
      ++asked[0];
      return "Spain_Catalonia";
    });
    assertNotNull(first);
    assertSame("nearer", first, image.of(mContext, info(300, "Mollet", exitLanes()), false, () -> {
      ++asked[0];
      return "Spain_Catalonia";
    }));
    assertEquals(1, asked[0]);
    assertNotSame("night", first, image.of(mContext, info(300, "Mollet", exitLanes()), true, () -> ""));
    assertNull("no lanes", image.of(mContext, info(300, "Mollet", null), true, () -> ""));
    assertNull("no route", image.of(mContext, null, true, () -> ""));
  }

  @Test
  public void aBorderTellsTheLimits()
  {
    assertEquals("Road 90 · Motorway 120 km/h", DriveCardAlert.formatLimits(mContext, "Spain_Andalusia_Cadiz"));
    assertEquals("Town 60 · Road 100 · Motorway 120 km/h", DriveCardAlert.formatLimits(mContext, "Morocco_Rabat"));
    assertEquals("Town 50 · Road 100 km/h", DriveCardAlert.formatLimits(mContext, "Germany_Berlin"));
    assertNull(DriveCardAlert.formatLimits(mContext, "Gibraltar"));

    final Alert alert =
        DriveCardAlert.createAlert(mContext, new DriveCards.Card.Country("Morocco", "Morocco_Rabat"), (lat, lon) -> {});
    assertEquals("You are now in Morocco", alert.getTitle().toString());
    assertEquals(10_000, alert.getDurationMillis());
    assertNull(
        "no limits known",
        DriveCardAlert.createAlert(mContext, new DriveCards.Card.Country("Gibraltar", "Gibraltar"), (lat, lon) -> {
                      }).getSubtitle());
  }

  @Test
  public void aCardIsShownOnceAndAfterTheTruckWarning()
  {
    final DriveCards.Card card = new DriveCards.Card.Parking(3, 34.0, -6.8);
    DriveCards.INSTANCE.show(card, 10_000);
    assertNull("a truck limit is more important", DriveCardAlert.take(true));
    assertSame("it has waited", card, DriveCardAlert.take(false));
    assertNull("not again on another screen", DriveCardAlert.take(false));
  }

  @Test
  public void parkingIsOfferedWithOneButton()
  {
    final Alert alert = DriveCardAlert.createParkingAlert(mContext, new DriveCards.Card.Parking(3, 34.0, -6.8), "400 m",
                                                          (lat, lon) -> mCalls.add(lat + " " + lon));
    assertEquals("3 car parks within 400 m of your destination", alert.getTitle().toString());
    final List<Action> actions = alert.getActions();
    assertEquals(1, actions.size());
    click(actions.get(0).getOnClickDelegate());
    assertEquals(List.of("34.0 -6.8"), mCalls);
  }

  @Test
  public void theMenuHasTheToolsAndTheSettings()
  {
    final ListTemplate template = DriveMenuScreen.createTemplate(mContext, new DriveMenuScreen.Actions() {
      @Override
      public void openStops(StopFilter filter)
      {
        mCalls.add(filter.name());
      }

      @Override
      public void openAvoid()
      {
        mCalls.add("avoid");
      }

      @Override
      public void showWholeRoute()
      {
        mCalls.add("route");
      }

      @Override
      public void openSettings()
      {
        mCalls.add("settings");
      }
    });
    assertEquals(List.of("Fuel ahead", "Food ahead", "Parking ahead", "Avoid road", "Whole route", "Settings"),
                 titles(template));
    rows(template).forEach(row -> click(row.getOnClickDelegate()));
    assertEquals(List.of("FUEL", "FOOD", "PARKING", "avoid", "route", "settings"), mCalls);
  }

  @Test
  public void avoidingStopsOnlyWhereItBegan()
  {
    final ListTemplate fresh = AvoidRoadScreen.createTemplate(
        mContext, false, km -> "Next " + km, km -> mCalls.add("" + km), () -> mCalls.add("stop"));
    assertEquals(List.of("Next 1", "Next 2", "Next 5", "Next 10", "Next 20"), titles(fresh));
    rows(fresh).forEach(row -> click(row.getOnClickDelegate()));
    assertEquals(List.of("1", "2", "5", "10", "20"), mCalls);

    final ListTemplate avoiding =
        AvoidRoadScreen.createTemplate(mContext, true, km -> "Next " + km, km -> {}, () -> mCalls.add("stop"));
    assertEquals(6, rows(avoiding).size());
    assertEquals("Stop avoiding roads", titles(avoiding).get(0));
    click(rows(avoiding).get(0).getOnClickDelegate());
    assertEquals("stop", mCalls.get(5));
  }

  private static FoundStop stop(String name, double meters, boolean isOtherSide, Service... services)
  {
    return new FoundStop(meters,
                         new RouteStop(name, 41.0, 2.0, meters, Set.of(services), false, false, isOtherSide, false));
  }

  private ListTemplate stops(List<FoundStop> stops, int maxRows)
  {
    return StopsScreen.createTemplate(mContext, "Fuel ahead", "Nothing", stops, maxRows,
                                      meters -> (int) (meters / 1000) + " km", stop -> mCalls.add(stop.getName()));
  }

  @Test
  public void stopsAreSearchedThenListed()
  {
    assertTrue(stops(null, 6).isLoading());

    final ListTemplate nothing = stops(List.of(), 6);
    assertFalse(nothing.isLoading());
    assertEquals("Nothing", nothing.getSingleList().getNoItemsMessage().toString());

    final ListTemplate found =
        stops(List.of(stop("Repsol", 9000, true, Service.FUEL), stop("", 12000, false, Service.FUEL)), 6);
    assertEquals(List.of("Repsol", "Fuel"), titles(found));
    assertEquals("9 km · Fuel, on the other side of the road", rows(found).get(0).getTexts().get(0).toString());
    assertEquals("12 km", rows(found).get(1).getTexts().get(0).toString());
    click(rows(found).get(0).getOnClickDelegate());
    assertEquals(List.of("Repsol"), mCalls);

    assertEquals("no more than the car shows", 6,
                 rows(stops(Collections.nCopies(20, stop("Repsol", 1, false, Service.FUEL)), 6)).size());
  }
}

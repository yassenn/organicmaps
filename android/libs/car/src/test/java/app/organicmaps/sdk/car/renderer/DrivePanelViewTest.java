package app.organicmaps.sdk.car.renderer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.text.Layout;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import app.organicmaps.sdk.routing.CarDirection;
import app.organicmaps.sdk.routing.LaneInfo;
import app.organicmaps.sdk.routing.LaneWay;
import app.organicmaps.sdk.routing.roadshield.RoadShield;
import app.organicmaps.sdk.routing.roadshield.RoadShieldType;
import app.scarpirates.journey.Junction;
import app.scarpirates.journey.JunctionPicture;
import app.scarpirates.journey.JunctionSign;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** The size of a common car screen: 1280x720 at 160 dpi. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w1280dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DrivePanelViewTest
{
  private static final int WIDTH = 1280;
  private static final int HEIGHT = 720;
  /** Beside the host's cards, then the whole map, then with the host's buttons back. */
  private static final Rect BESIDE_CARDS = new Rect(500, 90, WIDTH, HEIGHT);
  private static final Rect WHOLE = new Rect(0, 0, WIDTH, HEIGHT);
  private static final Rect UNDER_BUTTONS = new Rect(0, 90, WIDTH, HEIGHT);

  private final Context mContext = RuntimeEnvironment.getApplication();
  private final FrameLayout mSurface = new FrameLayout(mContext);
  private final DrivePanelView mView = new DrivePanelView(mContext, null);
  private int mTaps;

  @Before
  public void setUp()
  {
    mSurface.addView(mView);
  }

  private DrivePanel panel(boolean isNight, LaneInfo[] lanes)
  {
    final int icon = CarDirection.UTurnLeft.getTurnRes();
    return new DrivePanel(
        isNight,
        new DrivePanel.Directions(icon, "210 m", "Rue Arfoud", CarDirection.TurnRight.getTurnRes(), lanes, null,
                                  "1 min", "8:22 PM • 330 m"),
        new DrivePanel.Button(app.organicmaps.car.R.drawable.ic_radar_here, "Radar here", () -> mTaps++));
  }

  private void layout()
  {
    mSurface.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
    mSurface.layout(0, 0, WIDTH, HEIGHT);
  }

  private Rect rect(int id)
  {
    layout();
    final View view = mView.findViewById(id);
    final Rect rect = new Rect(0, 0, view.getWidth(), view.getHeight());
    mSurface.offsetDescendantRectToMyCoords(view, rect);
    return rect;
  }

  @Test
  public void staysPutWhileTheHostsButtonsComeAndGo()
  {
    mView.onVisibleAreaChanged(BESIDE_CARDS);
    mView.setPanel(panel(true, null));
    mView.onVisibleAreaChanged(WHOLE);
    final Rect directions = rect(app.organicmaps.sdk.car.R.id.directions);
    final Rect button = rect(app.organicmaps.sdk.car.R.id.button);
    assertTrue(directions.left < 20 && directions.top < 20);

    mView.onVisibleAreaChanged(UNDER_BUTTONS);
    mView.setPanel(panel(true, null));
    assertEquals(directions, rect(app.organicmaps.sdk.car.R.id.directions));
    assertEquals(button, rect(app.organicmaps.sdk.car.R.id.button));
  }

  @Test
  public void onlyATapOnTheButtonIsTaken()
  {
    assertFalse("no panel", mView.onTap(1, 1));
    mView.onVisibleAreaChanged(WHOLE);
    mView.setPanel(panel(true, null));
    final Rect button = rect(app.organicmaps.sdk.car.R.id.button);
    assertTrue(mView.onTap(button.centerX(), button.centerY()));
    assertTrue("a near miss", mView.onTap(button.right + 5, button.top - 5));
    assertEquals(2, mTaps);
    assertFalse("the map's", mView.onTap(WIDTH / 2f, HEIGHT / 2f));
    mView.setPanel(null);
    assertFalse("hidden", mView.onTap(button.centerX(), button.centerY()));
    assertEquals(2, mTaps);
  }

  @Test
  public void everythingFitsOnAShortScreen()
  {
    mView.onVisibleAreaChanged(new Rect(0, 0, 800, 400));
    mView.setPanel(panel(true, lanes()));
    final Rect directions = rect(app.organicmaps.sdk.car.R.id.directions);
    final Rect button = rect(app.organicmaps.sdk.car.R.id.button);
    assertTrue(directions + " " + button, directions.bottom <= button.top);
  }

  @Test
  public void inANarrowWindowTheNumbersAreWhole()
  {
    mView.onVisibleAreaChanged(new Rect(0, 0, 500, 480));
    final DrivePanel.Button button = panel(true, null).button();
    mView.setPanel(new DrivePanel(
        true,
        new DrivePanel.Directions(CarDirection.TurnLeft.getTurnRes(), "12.5 km",
                                  "Avenue Mohammed VI, Route de Zaers, Rabat", CarDirection.TurnRight.getTurnRes(),
                                  lanes(), null, "12 h 55 min", "12:52 PM • 1330 km"),
        button));
    layout();
    for (final int id : new int[] {app.organicmaps.sdk.car.R.id.distance, app.organicmaps.sdk.car.R.id.time_left,
                                   app.organicmaps.sdk.car.R.id.arrival})
    {
      final Layout text = ((TextView) mView.findViewById(id)).getLayout();
      assertEquals(text.getText().toString(), 0, text.getEllipsisCount(0));
      assertEquals(1, text.getLineCount());
    }
    assertTrue(rect(app.organicmaps.sdk.car.R.id.directions).bottom <= rect(app.organicmaps.sdk.car.R.id.button).top);
  }

  @Test
  @Config(qualifiers = "ar-ldrtl-w1280dp-h720dp-mdpi")
  public void inArabicItIsAtTheSameEdge()
  {
    mSurface.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
    mView.onVisibleAreaChanged(new Rect(60, 0, WIDTH, HEIGHT));
    mView.setPanel(panel(true, null));
    assertEquals(68, rect(app.organicmaps.sdk.car.R.id.button).left);
  }

  @Test
  public void aSmallerSurfaceTakesItsOwnArea()
  {
    mView.onVisibleAreaChanged(WHOLE);
    mView.setPanel(panel(true, null));
    mView.onSurfaceReplaced();
    mView.onVisibleAreaChanged(new Rect(0, 0, 800, 400));
    assertTrue(rect(app.organicmaps.sdk.car.R.id.trip).bottom <= 400);
  }

  @Test
  public void withoutARouteOnlyTheButtonIsThere()
  {
    mView.onVisibleAreaChanged(WHOLE);
    mView.setPanel(new DrivePanel(true, null, panel(true, null).button()));
    assertEquals(View.GONE, mView.findViewById(app.organicmaps.sdk.car.R.id.directions).getVisibility());
    assertEquals(View.GONE, mView.findViewById(app.organicmaps.sdk.car.R.id.trip).getVisibility());
    final Rect button = rect(app.organicmaps.sdk.car.R.id.button);
    assertTrue(mView.onTap(button.centerX(), button.centerY()));
  }

  @Test
  public void cardsLetSeventyPercentOfTheMapThrough() throws Exception
  {
    for (final boolean isNight : new boolean[] {true, false})
    {
      mView.onVisibleAreaChanged(WHOLE);
      mView.setPanel(panel(isNight, lanes()));
      final Rect button = rect(app.organicmaps.sdk.car.R.id.button);
      final Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
      final int map = isNight ? Color.WHITE : Color.BLACK;
      final Canvas canvas = new Canvas(bitmap);
      canvas.drawColor(map);
      final String preview = System.getenv("PANEL_PREVIEW_DIR");
      if (preview != null)
        canvas.drawBitmap(BitmapFactory.decodeFile(preview + (isNight ? "/night.png" : "/day.png")), null, WHOLE, null);
      mSurface.draw(canvas);
      if (preview != null)
        try (FileOutputStream out = new FileOutputStream(new File(preview, "out-" + isNight + ".png")))
        {
          bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
      else
        assertEquals(isNight ? 255 * 0.7 : 255 * 0.3, Color.red(bitmap.getPixel(button.left + 30, button.centerY())),
                     2);
    }
  }

  private DrivePanel junctionPanel(boolean isNight) throws ReflectiveOperationException
  {
    final Junction junction = new Junction(3, 2, 2, /* isRight */ true, 1, /* takesExit */ true);
    final Constructor<?> constructor = RoadShield.class.getDeclaredConstructors()[0];
    constructor.setAccessible(true);
    final RoadShield road = (RoadShield) constructor.newInstance(RoadShieldType.GenericBlue, "C-17", null);
    final JunctionSign sign =
        JunctionSign.Companion.of(CarDirection.ExitHighwayToRight, "14", new RoadShield[] {road}, " > Mollet;Vic");
    return new DrivePanel(
        isNight,
        new DrivePanel.Directions(CarDirection.ExitHighwayToRight.getTurnRes(), "400 m", "C-17: Mollet, Vic", 0,
                                  lanes(), JunctionPicture.bitmap(mContext, junction, sign, isNight, "Spain_Catalonia"),
                                  "12 min", "8:22 PM • 14 km"),
        panel(isNight, null).button());
  }

  @Test
  public void theJunctionTakesThePlaceOfTheLanesWhereItFits() throws Exception
  {
    for (final Rect area : new Rect[] {WHOLE, new Rect(0, 0, 800, 480), new Rect(0, 0, 800, 400)})
    {
      final boolean fits = area.height() > 400;
      mView.setPanel(null);
      mView.onVisibleAreaChanged(area);
      mView.setPanel(junctionPanel(area == WHOLE));
      final Rect directions = rect(app.organicmaps.sdk.car.R.id.directions);
      assertTrue(directions + " in " + area, directions.bottom <= rect(app.organicmaps.sdk.car.R.id.button).top);
      final View picture = mView.findViewById(app.organicmaps.sdk.car.R.id.junction);
      final View lanes = mView.findViewById(app.organicmaps.sdk.car.R.id.lanes);
      final String preview = System.getenv("PANEL_PREVIEW_DIR");
      if (preview != null)
      {
        final Bitmap bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(area == WHOLE ? 0xFF1B2A41 : 0xFFE8E4D8);
        mSurface.draw(canvas);
        try (FileOutputStream out = new FileOutputStream(new File(preview, "junction-" + area.height() + ".png")))
        {
          bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
      }
      assertEquals(area.toString(), fits ? View.VISIBLE : View.GONE, picture.getVisibility());
      assertEquals(area.toString(), fits ? View.GONE : View.VISIBLE, lanes.getVisibility());
      if (fits)
        assertTrue(picture.getHeight() >= 110);
    }
    // Past the junction the lanes are back.
    mView.setPanel(panel(true, lanes()));
    assertEquals(View.GONE, mView.findViewById(app.organicmaps.sdk.car.R.id.junction).getVisibility());
    assertEquals(View.VISIBLE, mView.findViewById(app.organicmaps.sdk.car.R.id.lanes).getVisibility());
  }

  private static LaneInfo[] lanes()
  {
    return new LaneInfo[] {new LaneInfo(new LaneWay[] {LaneWay.Left}, LaneWay.Left),
                           new LaneInfo(new LaneWay[] {LaneWay.Through}, LaneWay.None)};
  }
}

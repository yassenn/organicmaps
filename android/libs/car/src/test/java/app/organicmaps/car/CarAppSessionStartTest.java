package app.organicmaps.car;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.HandshakeInfo;
import androidx.car.app.Screen;
import androidx.car.app.Session;
import androidx.car.app.SessionInfo;
import androidx.car.app.model.MessageTemplate;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.screens.ErrorScreen;
import app.organicmaps.car.util.ThemeUtils;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.PlacePageActivationListener;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.car.CarSensorsManager;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.renderer.RendererFactory;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.display.DisplayType;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.SensorHelper;
import app.organicmaps.sdk.routing.RoutingController;
import app.scarpirates.fuel.car.FuelCarSession;
import app.scarpirates.hazards.HazardMapLayer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * A car session whose app could not start (no storage) shows its error screen and leaves the map engine alone. There
 * is no native library here, as good as an engine that was never created: any call to it that a test does not shadow
 * throws.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = {CarAppSessionStartTest.ShadowOrganicMaps.class, CarAppSessionStartTest.ShadowRendererFactory.class,
                             CarAppSessionStartTest.ShadowSensors.class, CarAppSessionStartTest.ShadowHazardMapLayer.class})
public class CarAppSessionStartTest
{
  private static final List<String> sCalls = new ArrayList<>();
  private static boolean sStarted;

  private final Application mApp = RuntimeEnvironment.getApplication();
  private final DisplayManager mDisplayManager = new DisplayManager();

  @Before
  public void setUp()
  {
    sCalls.clear();
    mDisplayManager.init(DisplayType.Car);
    shadowOf(mApp).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION);
  }

  @Test
  public void aFailedStartShowsTheErrorAndNeverTouchesTheEngine() throws Exception
  {
    sStarted = false;
    final TestSession session = new TestSession(mApp, mDisplayManager);
    send(session, Lifecycle.Event.ON_CREATE);
    final Screen screen = session.onCreateScreen(new Intent());
    assertSame(ErrorScreen.class, screen.getClass());
    final MessageTemplate template = (MessageTemplate) screen.onGetTemplate();
    assertEquals(mApp.getString(android.R.string.httpErrorBadUrl), template.getMessage().toString());

    send(session, Lifecycle.Event.ON_START);
    send(session, Lifecycle.Event.ON_RESUME);
    session.onCarConfigurationChanged(new Configuration());
    session.onNewIntent(new Intent(CarContext.ACTION_NAVIGATE, Uri.parse("geo:40.0,-3.0")));
    session.onNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=fuel")));
    assertNull(FuelCarSession.getCurrent());

    // The phone gets the app started meanwhile: this session was built without it all the same.
    sStarted = true;
    session.onCarConfigurationChanged(new Configuration());
    session.onNewIntent(new Intent(CarContext.ACTION_NAVIGATE, Uri.parse("geo:40.0,-3.0")));
    send(session, Lifecycle.Event.ON_PAUSE);
    send(session, Lifecycle.Event.ON_STOP);
    send(session, Lifecycle.Event.ON_START);
    send(session, Lifecycle.Event.ON_STOP);
    send(session, Lifecycle.Event.ON_DESTROY);
    assertEquals(new ArrayList<String>(), sCalls);
  }

  @Test
  @Config(shadows = {ShadowLocationState.class, ShadowFramework.class, ShadowMapManager.class, ShadowThemeUtils.class})
  public void aNormalStartRunsAsBefore() throws Exception
  {
    sStarted = true;
    final TestSession session = new TestSession(mApp, mDisplayManager);
    send(session, Lifecycle.Event.ON_CREATE);
    assertEquals(Arrays.asList("renderer", "sensors"), take());
    session.onCreateScreen(new Intent());
    assertEquals(Arrays.asList("screens"), take());
    assertSame(FuelCarSession.class, FuelCarSession.getCurrent().getClass());

    final List<String> start = Arrays.asList("position listener", "place page listener", "country listener",
                                             "sensors start", "theme", "saved route?", "pins on",
                                             "pins drawn");
    final List<String> stop =
        Arrays.asList("sensors stop", "pins off", "no position listener", "no place page listener", "no country listener");
    send(session, Lifecycle.Event.ON_START);
    assertEquals(start, take());
    session.onCarConfigurationChanged(new Configuration());
    assertEquals(Arrays.asList("theme"), take());
    send(session, Lifecycle.Event.ON_STOP);
    assertEquals(stop, take());

    // The map is on the phone: the car only keeps the position running.
    mDisplayManager.addListener(DisplayType.Device, new NoDisplay());
    mDisplayManager.changeDisplay(DisplayType.Device);
    send(session, Lifecycle.Event.ON_START);
    assertEquals(Arrays.asList("sensors start"), take());
    session.onCarConfigurationChanged(new Configuration());
    send(session, Lifecycle.Event.ON_STOP);
    assertEquals(Arrays.asList("sensors stop", "pins off", "no country listener"), take());
    send(session, Lifecycle.Event.ON_DESTROY);
    assertEquals(Arrays.asList("pins off"), take());
    assertNull(FuelCarSession.getCurrent());
  }

  @Test
  @Config(shadows = {ShadowLocationState.class, ShadowFramework.class, ShadowMapManager.class, ShadowThemeUtils.class})
  public void aPreviewedPlanWaitsForTheRealPosition() throws Exception
  {
    sStarted = true;
    final TestSession session = new TestSession(mApp, mDisplayManager);
    send(session, Lifecycle.Event.ON_CREATE);
    session.onCreateScreen(new Intent());
    final Field pending = RoutingController.class.getDeclaredField("mPreviewedRouter");
    pending.setAccessible(true);
    pending.set(RoutingController.get(), Router.Vehicle);
    try
    {
      take();
      send(session, Lifecycle.Event.ON_START);
      assertFalse(take().contains("saved route?"));
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
      assertEquals(Arrays.asList("saved route?"), take());
    }
    finally
    {
      pending.set(RoutingController.get(), null);
    }
  }

  private static List<String> take()
  {
    final List<String> calls = new ArrayList<>(sCalls);
    sCalls.clear();
    return calls;
  }

  /** As the host does it: the screens follow too. */
  private static void send(TestSession session, Lifecycle.Event event) throws Exception
  {
    final Method handle = Session.class.getDeclaredMethod("handleLifecycleEvent", Lifecycle.Event.class);
    handle.setAccessible(true);
    handle.invoke(session, event);
  }

  private static final class NoDisplay implements app.organicmaps.sdk.display.DisplayChangedListener
  {
    @Override
    public void onDisplayChangedToDevice(@NonNull Runnable onTaskFinishedCallback)
    {}

    @Override
    public void onDisplayChangedToCar(@NonNull Runnable onTaskFinishedCallback)
    {}
  }

  private static final class TestSession extends CarAppSessionBase
  {
    TestSession(Context context, DisplayManager displayManager) throws Exception
    {
      super(new OrganicMaps(context, "", "", 1, ""), displayManager, SessionInfo.DEFAULT_SESSION_INFO, true);
      // What the host does when it binds the session.
      final Method attach =
          CarContext.class.getDeclaredMethod("attachBaseContext", Context.class, Configuration.class);
      attach.setAccessible(true);
      attach.invoke(getCarContext(), context, context.getResources().getConfiguration());
      getCarContext().updateHandshakeInfo(new HandshakeInfo("test", 7));
    }

    @NonNull
    protected Screen prepareScreens()
    {
      sCalls.add("screens");
      return prepareErrorScreen();
    }

    @NonNull
    protected Screen prepareErrorScreen()
    {
      return new ErrorScreen.Builder(getCarContext(), mOrganicMapsContext)
          .setErrorMessage(android.R.string.httpErrorBadUrl)
          .build();
    }
  }

  /** The app's core without its native library. */
  @Implements(value = OrganicMaps.class, isInAndroidSdk = false)
  public static class ShadowOrganicMaps
  {
    @Implementation
    protected static void __staticInitializer__()
    {}

    @Implementation
    protected void __constructor__(Context context, String flavor, String id, int code, String name)
    {}

    @Implementation
    protected boolean arePlatformAndCoreInitialized()
    {
      return sStarted;
    }
  }

  @Implements(value = RendererFactory.class, isInAndroidSdk = false)
  public static class ShadowRendererFactory
  {
    @Implementation
    protected static Renderer create(CarContext context, DisplayManager displays, LocationHelper location,
                                     LifecycleOwner owner)
    {
      sCalls.add("renderer");
      return (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(), new Class<?>[] {Renderer.class},
                                               (proxy, method, args) -> method.getReturnType() == boolean.class ? false : null);
    }
  }

  @Implements(value = CarSensorsManager.class, isInAndroidSdk = false)
  public static class ShadowSensors
  {
    @Implementation
    protected void __constructor__(CarContext context, SensorHelper sensors, LocationHelper location)
    {
      sCalls.add("sensors");
    }

    @Implementation
    protected void onStart()
    {
      sCalls.add("sensors start");
    }

    @Implementation
    protected void onStop()
    {
      sCalls.add("sensors stop");
    }
  }

  @Implements(value = LocationState.class, isInAndroidSdk = false)
  public static class ShadowLocationState
  {
    @Implementation
    protected static void nativeSetListener(LocationState.ModeChangeListener listener)
    {
      sCalls.add("position listener");
    }

    @Implementation
    protected static void nativeRemoveListener()
    {
      sCalls.add("no position listener");
    }
  }

  @Implements(value = Framework.class, isInAndroidSdk = false)
  public static class ShadowFramework
  {
    @Implementation
    protected static void nativePlacePageActivationListener(PlacePageActivationListener listener)
    {
      sCalls.add("place page listener");
    }

    @Implementation
    protected static void nativeRemovePlacePageActivationListener(PlacePageActivationListener listener)
    {
      sCalls.add("no place page listener");
    }

    @Implementation
    protected static boolean nativeHasSavedRoutePoints()
    {
      sCalls.add("saved route?");
      return false;
    }
  }

  @Implements(value = MapManager.class, isInAndroidSdk = false)
  public static class ShadowMapManager
  {
    @Implementation
    protected static void nativeSubscribeOnCountryChanged(MapManager.CurrentCountryChangedListener listener)
    {
      sCalls.add("country listener");
    }

    @Implementation
    protected static void nativeUnsubscribeOnCountryChanged()
    {
      sCalls.add("no country listener");
    }
  }

  @Implements(value = ThemeUtils.class, isInAndroidSdk = false)
  public static class ShadowThemeUtils
  {
    @Implementation
    protected static void update(CarContext context, boolean isRenderingActive)
    {
      sCalls.add("theme");
    }
  }

  /** The radar pins on the map. */
  @Implements(value = HazardMapLayer.class, isInAndroidSdk = false)
  public static class ShadowHazardMapLayer
  {
    @Implementation
    protected void __constructor__(Context context)
    {}

    @Implementation
    protected void start()
    {
      sCalls.add("pins on");
    }

    @Implementation
    protected void refresh()
    {
      sCalls.add("pins drawn");
    }

    @Implementation
    protected void stop()
    {
      sCalls.add("pins off");
    }
  }
}

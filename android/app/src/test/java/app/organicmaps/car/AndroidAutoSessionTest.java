package app.organicmaps.car;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.HandshakeInfo;
import androidx.car.app.Screen;
import androidx.car.app.ScreenManager;
import androidx.car.app.Session;
import androidx.car.app.SessionInfo;
import androidx.car.app.model.MessageTemplate;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.R;
import app.organicmaps.car.screens.ErrorScreen;
import app.organicmaps.car.screens.MapPlaceholderScreen;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.CarSensorsManager;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.renderer.RendererFactory;
import app.organicmaps.sdk.display.DisplayChangedListener;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.display.DisplayType;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.SensorHelper;
import app.scarpirates.drive.DrivingHabitsService;
import app.scarpirates.hazards.HazardMapLayer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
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

/** Which display the car session takes part in, with the app's core started and without it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class,
        shadows = {AndroidAutoSessionTest.ShadowOrganicMaps.class, AndroidAutoSessionTest.ShadowRendererFactory.class,
                   AndroidAutoSessionTest.ShadowSensors.class, AndroidAutoSessionTest.ShadowHazardMapLayer.class})
public class AndroidAutoSessionTest
{
  private static final List<String> sCalls = new ArrayList<>();
  private static boolean sStarted;

  private final Application mApp = RuntimeEnvironment.getApplication();
  private final DisplayManager mDisplayManager = new DisplayManager();
  private final DisplayChangedListener mPhone = new DisplayChangedListener() {
    @Override
    public void onDisplayChangedToDevice(@NonNull Runnable onTaskFinishedCallback)
    {
      sCalls.add("phone on");
      onTaskFinishedCallback.run();
    }

    @Override
    public void onDisplayChangedToCar(@NonNull Runnable onTaskFinishedCallback)
    {
      sCalls.add("phone off");
      onTaskFinishedCallback.run();
    }
  };

  @Before
  public void setUp()
  {
    sCalls.clear();
    shadowOf(mApp).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION);
  }

  private AndroidAutoSession session() throws Exception
  {
    return session(SessionInfo.DEFAULT_SESSION_INFO);
  }

  private AndroidAutoSession session(SessionInfo info) throws Exception
  {
    final AndroidAutoSession session =
        new AndroidAutoSession(new OrganicMaps(mApp, "", "", 1, ""), mDisplayManager, info, true);
    final Method attach = CarContext.class.getDeclaredMethod("attachBaseContext", Context.class, Configuration.class);
    attach.setAccessible(true);
    attach.invoke(session.getCarContext(), mApp, mApp.getResources().getConfiguration());
    session.getCarContext().updateHandshakeInfo(new HandshakeInfo("test", 7));
    return session;
  }

  /** As the host does it: the screens follow too. */
  private static void send(AndroidAutoSession session, Lifecycle.Event event) throws Exception
  {
    final Method handle = Session.class.getDeclaredMethod("handleLifecycleEvent", Lifecycle.Event.class);
    handle.setAccessible(true);
    handle.invoke(session, event);
  }

  /** No native library here: a call to the map engine throws. */
  @Test
  public void afterAFailedStartTheCarShowsTheErrorAndThePhoneKeepsTheDisplay() throws Exception
  {
    sStarted = false;
    final AndroidAutoSession session = session();
    send(session, Lifecycle.Event.ON_CREATE);
    final Screen screen = session.onCreateScreen(new Intent());
    assertSame(ErrorScreen.class, screen.getClass());
    assertEquals(mApp.getString(R.string.dialog_error_storage_message),
                 ((MessageTemplate) screen.onGetTemplate()).getMessage().toString());
    send(session, Lifecycle.Event.ON_START);
    assertFalse(mDisplayManager.isCarConnected());

    mDisplayManager.init(DisplayType.Device);
    mDisplayManager.addListener(DisplayType.Device, mPhone);
    assertTrue(mDisplayManager.isDeviceDisplayUsed());
    send(session, Lifecycle.Event.ON_STOP);
    send(session, Lifecycle.Event.ON_DESTROY);
    shadowOf(Looper.getMainLooper()).idle();
    assertTrue(mDisplayManager.isDeviceDisplayUsed());
    assertEquals(new ArrayList<String>(), sCalls);
  }

  @Test
  @Config(instrumentedPackages = "app.organicmaps.sdk") // its native calls do nothing
  public void afterANormalStartTheMapMovesToThePhoneAndBack() throws Exception
  {
    sStarted = true;
    mDisplayManager.init(DisplayType.Car);
    final AndroidAutoSession session = session();
    send(session, Lifecycle.Event.ON_CREATE);
    assertTrue(mDisplayManager.isCarConnected());
    final ScreenManager screens = session.getCarContext().getCarService(ScreenManager.class);
    final Screen first = session.prepareErrorScreen(); // stands for the map's screen, which draws
    screens.push(first);
    send(session, Lifecycle.Event.ON_START);
    mDisplayManager.addListener(DisplayType.Device, mPhone);
    assertTrue(mDisplayManager.isCarDisplayUsed());
    sCalls.clear();

    mDisplayManager.changeDisplay(DisplayType.Device);
    shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("sensors stop", "pins off", "disable", "phone on"), sCalls);
    assertSame(MapPlaceholderScreen.class, screens.getTop().getClass());
    sCalls.clear();

    mDisplayManager.changeDisplay(DisplayType.Car);
    shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("phone off", "sensors start", "pins on", "pins drawn", "enable"), sCalls);
    assertSame(first, screens.getTop());

    send(session, Lifecycle.Event.ON_STOP);
    send(session, Lifecycle.Event.ON_DESTROY);
    assertFalse(mDisplayManager.isCarConnected());
    assertTrue(mDisplayManager.isDeviceDisplayUsed());
  }

  private static boolean isNicknameConnected() throws Exception
  {
    final Field connected = DrivingHabitsService.class.getDeclaredField("isCarConnected");
    connected.setAccessible(true);
    return connected.getBoolean(null);
  }

  /** The instrument cluster may have a session of its own. */
  @Test
  @Config(instrumentedPackages = "app.organicmaps.sdk")
  public void onlyTheMainDisplayGetsTheNickname() throws Exception
  {
    sStarted = true;
    mDisplayManager.init(DisplayType.Car);
    final AndroidAutoSession cluster = session(new SessionInfo(SessionInfo.DISPLAY_TYPE_CLUSTER, "cluster"));
    send(cluster, Lifecycle.Event.ON_CREATE);
    assertFalse(isNicknameConnected());
    send(cluster, Lifecycle.Event.ON_DESTROY);

    mDisplayManager.init(DisplayType.Car);
    final AndroidAutoSession main = session();
    send(main, Lifecycle.Event.ON_CREATE);
    assertTrue(isNicknameConnected());
    send(main, Lifecycle.Event.ON_DESTROY);
    assertFalse(isNicknameConnected());
  }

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
      return (Renderer) Proxy.newProxyInstance(
          Renderer.class.getClassLoader(), new Class<?>[] {Renderer.class}, (proxy, method, args) -> {
            if (method.getReturnType() == boolean.class)
              return false;
            sCalls.add(method.getName());
            return null;
          });
    }
  }

  @Implements(value = CarSensorsManager.class, isInAndroidSdk = false)
  public static class ShadowSensors
  {
    @Implementation
    protected void __constructor__(CarContext context, SensorHelper sensors, LocationHelper location)
    {}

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

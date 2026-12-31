package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.util.log.Logger;
import java.lang.reflect.Field;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

/** The plan comes back after its preview, and only when there is a screen to build its route. */
public class RoutingControllerPreviewTest
{
  private final RoutingController mController = new RoutingController();
  private MockedStatic<Framework> mFramework;
  private MockedStatic<Logger> mLogger;

  @Before
  public void setUp() throws ReflectiveOperationException
  {
    mFramework = mockStatic(Framework.class);
    mLogger = mockStatic(Logger.class);
    final Field router = RoutingController.class.getDeclaredField("mLastRouterType");
    router.setAccessible(true);
    router.set(mController, Router.Vehicle);
  }

  @After
  public void tearDown()
  {
    mFramework.close();
    mLogger.close();
  }

  private void verifyLoads(int count)
  {
    mFramework.verify(Framework::nativeLoadRoutePoints, times(count));
  }

  @Test
  public void planComesBackAndWaitsForTheScreen()
  {
    mController.startPreview();
    assertTrue(mController.isPreview());
    // What start() saves comes before the preview begins; later nothing is saved.
    mFramework.clearInvocations();
    mController.saveRoute();
    mFramework.verify(Framework::nativeSaveRoutePoints, never());

    mController.endPreview();
    assertFalse(mController.isPreview());
    assertFalse(mController.isNavigating());
    mFramework.verify(Framework::nativeDeleteSavedRoutePoints, never());
    mFramework.verify(Framework::nativeCloseRouting);

    mController.restorePreviewed();
    verifyLoads(0);
    mController.attach(mock(RoutingController.Container.class));
    mController.restorePreviewed();
    verifyLoads(1);
  }

  @Test
  public void nothingComesBackAfterARealDrive()
  {
    mController.attach(mock(RoutingController.Container.class));
    mController.start();
    mController.endPreview();
    assertTrue(mController.isNavigating());
    mController.cancel();
    mController.restorePreviewed();
    verifyLoads(0);
  }
}

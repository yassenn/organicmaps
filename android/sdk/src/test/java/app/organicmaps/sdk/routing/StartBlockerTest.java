package app.organicmaps.sdk.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.routing.RoutingController.BuildState;
import java.lang.reflect.Field;
import org.junit.Test;

public class StartBlockerTest
{
  private static final String[] NO_MAPS = {};

  private int mBuilds;

  private static StartBlocker find(Router router, BuildState state)
  {
    return StartBlocker.find(router, true, state, false, true);
  }

  @Test
  public void builtRouteWithStopsCanBeStarted()
  {
    for (Router router : new Router[] {Router.Vehicle, Router.Pedestrian, Router.Bicycle})
      assertNull(find(router, BuildState.BUILT));
  }

  @Test
  public void rulerAndTransitAreNeverStarted()
  {
    for (BuildState state : BuildState.values())
    {
      assertEquals(StartBlocker.RULER, find(Router.Ruler, state));
      assertEquals(StartBlocker.TRANSIT, find(Router.Transit, state));
    }
    assertEquals(StartBlocker.RULER, StartBlocker.find(Router.Ruler, false, BuildState.NONE, false, false));
  }

  @Test
  public void buildStateIsTold()
  {
    assertEquals(StartBlocker.BUILDING, find(Router.Vehicle, BuildState.BUILDING));
    assertEquals(StartBlocker.BUILD_ERROR, find(Router.Vehicle, BuildState.ERROR));
    assertEquals(StartBlocker.NOT_BUILT, find(Router.Vehicle, BuildState.NONE));
  }

  @Test
  public void missingEndComesBeforeAnEarlierRefusal()
  {
    assertEquals(StartBlocker.MISSING_END, StartBlocker.find(Router.Vehicle, false, BuildState.NONE, true, true));
  }

  @Test
  public void refusedPlanDependsOnStops()
  {
    assertEquals(StartBlocker.SAME_NEIGHBOURS, StartBlocker.find(Router.Vehicle, true, BuildState.NONE, true, true));
    assertEquals(StartBlocker.SAME_PLACE, StartBlocker.find(Router.Vehicle, true, BuildState.NONE, true, false));
  }

  @Test
  public void buildErrorIsRepeatedOnlyWhileThereIsOne() throws ReflectiveOperationException
  {
    final RoutingController.Container container = mock(RoutingController.Container.class);
    final RoutingController controller = createPlanning(container, ResultCodes.ROUTE_NOT_FOUND);

    set(controller, "mBuildState", BuildState.BUILDING);
    controller.repeatBuildError();
    verify(container, never()).onCommonBuildError(anyInt(), any());

    set(controller, "mBuildState", BuildState.ERROR);
    controller.repeatBuildError();
    verify(container).onCommonBuildError(ResultCodes.ROUTE_NOT_FOUND, NO_MAPS);
    assertEquals(0, mBuilds);
  }

  @Test
  public void solvableBuildErrorBuildsAgain() throws ReflectiveOperationException
  {
    for (int code : new int[] {ResultCodes.NO_POSITION, ResultCodes.NEED_MORE_MAPS})
    {
      final RoutingController.Container container = mock(RoutingController.Container.class);
      final RoutingController controller = createPlanning(container, code);
      set(controller, "mBuildState", BuildState.ERROR);
      mBuilds = 0;
      controller.repeatBuildError();
      assertEquals(1, mBuilds);
      verify(container, never()).onCommonBuildError(anyInt(), any());
    }
  }

  private RoutingController createPlanning(RoutingController.Container container, int resultCode)
      throws ReflectiveOperationException
  {
    final RoutingController controller = new RoutingController() {
      @Override
      public void checkAndBuildRoute()
      {
        mBuilds++;
      }
    };
    controller.attach(container);
    set(controller, "mLastRouterType", Router.Ruler); // Asks for no native routing options.
    set(controller, "mLastResultCode", resultCode);
    set(controller, "mLastMissingMaps", NO_MAPS);
    final Field state = RoutingController.class.getDeclaredField("mState");
    state.setAccessible(true);
    for (Object value : state.getType().getEnumConstants())
      if (value.toString().equals("PREPARE"))
        state.set(controller, value);
    return controller;
  }

  private static void set(RoutingController controller, String name, Object value) throws ReflectiveOperationException
  {
    final Field field = RoutingController.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(controller, value);
  }
}

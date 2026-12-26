package app.organicmaps.car.screens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import org.junit.Test;

public class AfterMapShownTest
{
  private final List<String> mOpened = new ArrayList<>();
  private final Queue<Runnable> mMainThread = new ArrayDeque<>();
  private final AfterMapShown mAfterMapShown = new AfterMapShown();

  private void runMainThread()
  {
    while (!mMainThread.isEmpty())
      mMainThread.remove().run();
  }

  @Test
  public void opensOnlyAfterTheHostGotTheMap()
  {
    mAfterMapShown.set(() -> mOpened.add("fuel"));
    runMainThread();
    assertTrue(mOpened.isEmpty());

    mAfterMapShown.onMapTemplate(mMainThread::add);
    // Still inside the call that gives the map to the host.
    assertTrue(mOpened.isEmpty());

    runMainThread();
    assertEquals(List.of("fuel"), mOpened);
  }

  @Test
  public void opensOnce()
  {
    mAfterMapShown.set(() -> mOpened.add("fuel"));
    mAfterMapShown.onMapTemplate(mMainThread::add);
    mAfterMapShown.onMapTemplate(mMainThread::add);
    runMainThread();
    assertEquals(List.of("fuel"), mOpened);
  }

  @Test
  public void aForgottenChoiceIsNotOpened()
  {
    mAfterMapShown.set(() -> mOpened.add("fuel"));
    mAfterMapShown.clear();
    mAfterMapShown.onMapTemplate(mMainThread::add);
    runMainThread();
    assertTrue(mOpened.isEmpty());
  }

  @Test
  public void nothingChosenOpensNothing()
  {
    mAfterMapShown.onMapTemplate(mMainThread::add);
    assertTrue(mMainThread.isEmpty());
  }
}

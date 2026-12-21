package app.organicmaps.sdk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class ViewportListenersTest
{
  /** Stands in for the native single-listener slot. */
  private static final class Slot
  {
    Framework.ViewportChangedListener current;
    int sets;
  }

  private static ViewportListeners listeners(Slot slot)
  {
    return new ViewportListeners(l -> {
      slot.current = l;
      slot.sets++;
    });
  }

  @Test
  public void everyListenerGetsTheChange()
  {
    final Slot slot = new Slot();
    final ViewportListeners listeners = listeners(slot);
    final List<String> calls = new ArrayList<>();
    final Framework.ViewportChangedListener hazards = () -> calls.add("hazards");
    final Framework.ViewportChangedListener nearby = () -> calls.add("nearby");
    listeners.add(hazards);
    listeners.add(nearby);
    // The native slot holds the dispatcher, set once.
    assertSame(listeners, slot.current);
    assertEquals(1, slot.sets);
    slot.current.onViewportChanged();
    assertEquals(List.of("hazards", "nearby"), calls);
  }

  @Test
  public void removingOneKeepsTheOtherAndTheLastClearsTheSlot()
  {
    final Slot slot = new Slot();
    final ViewportListeners listeners = listeners(slot);
    final List<String> calls = new ArrayList<>();
    final Framework.ViewportChangedListener hazards = () -> calls.add("hazards");
    final Framework.ViewportChangedListener nearby = () -> calls.add("nearby");
    listeners.add(hazards);
    listeners.add(nearby);
    listeners.add(nearby); // Idempotent.
    listeners.remove(nearby);
    slot.current.onViewportChanged();
    assertEquals(List.of("hazards"), calls);
    listeners.remove(hazards);
    assertNull(slot.current);
    listeners.remove(hazards); // Removing an unknown listener is a no-op.
    assertEquals(2, slot.sets);
  }
}

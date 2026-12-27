package app.organicmaps.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import app.organicmaps.sdk.downloader.CountryItem;
import org.junit.Test;

public class PhraseRouteRulesTest
{
  private static CountryItem map(String id, boolean present)
  {
    final CountryItem item = new CountryItem(id);
    item.present = present;
    return item;
  }

  @Test
  public void planIsNotReplacedWhileItIsUsed()
  {
    assertTrue(PhraseRouteRules.canPlan(false, false));
    assertFalse(PhraseRouteRules.canPlan(true, false));
    assertFalse(PhraseRouteRules.canPlan(false, true));
  }

  @Test
  public void missingMapsAreOfferedOneByOne()
  {
    final CountryItem from = map("Barcelona", false);
    final CountryItem to = map("Sevilla", false);
    assertSame(from, PhraseRouteRules.getMissingMap(from, to));
    from.present = true;
    assertSame(to, PhraseRouteRules.getMissingMap(from, to));
    to.present = true;
    assertNull(PhraseRouteRules.getMissingMap(from, to));
    // An old map works while it is being updated.
    to.status = CountryItem.STATUS_PROGRESS;
    assertNull(PhraseRouteRules.getMissingMap(from, to));
  }

  @Test
  public void regionTellsNamesakesApart()
  {
    final CountryItem item = map("US_Ohio_Toledo", true);
    item.name = "Ohio — Toledo";
    item.directParentId = "Ohio";
    item.directParentName = "Ohio";
    item.topmostParentId = "USA";
    item.topmostParentName = "USA";
    assertEquals("Ohio, USA", PhraseRouteRules.getRegion(item, false));
    item.directParentId = "USA";
    assertEquals("USA", PhraseRouteRules.getRegion(item, false));
    item.name = "Luxembourg";
    assertEquals("Luxembourg", PhraseRouteRules.getRegion(item, true));
  }
}

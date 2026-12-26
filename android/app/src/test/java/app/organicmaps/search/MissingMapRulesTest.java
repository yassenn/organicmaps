package app.organicmaps.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.organicmaps.sdk.downloader.CountryItem;
import org.junit.Test;

public class MissingMapRulesTest
{
  private static final String QUERY = "puerto de Algeciras";

  @Test
  public void offersMissingMap()
  {
    assertEquals(MissingMapRules.Offer.DOWNLOAD, MissingMapRules.getOffer(CountryItem.STATUS_DOWNLOADABLE));
    assertEquals(MissingMapRules.Offer.RETRY, MissingMapRules.getOffer(CountryItem.STATUS_FAILED));
  }

  @Test
  public void doesNotOfferDownloadedMap()
  {
    assertEquals(MissingMapRules.Offer.NONE, MissingMapRules.getOffer(CountryItem.STATUS_DONE));
    assertEquals(MissingMapRules.Offer.NONE, MissingMapRules.getOffer(CountryItem.STATUS_UPDATABLE));
    assertEquals(MissingMapRules.Offer.NONE, MissingMapRules.getOffer(CountryItem.STATUS_UNKNOWN));
  }

  @Test
  public void showsProgressOfActiveDownload()
  {
    assertEquals(MissingMapRules.Offer.PROGRESS, MissingMapRules.getOffer(CountryItem.STATUS_ENQUEUED));
    assertEquals(MissingMapRules.Offer.PROGRESS, MissingMapRules.getOffer(CountryItem.STATUS_PROGRESS));
    assertEquals(MissingMapRules.Offer.PROGRESS, MissingMapRules.getOffer(CountryItem.STATUS_APPLYING));
  }

  @Test
  public void looksUpTypedQueriesOnly()
  {
    assertTrue(MissingMapRules.canLookUp(QUERY, false));
    assertFalse(MissingMapRules.canLookUp(QUERY, true));
    assertFalse(MissingMapRules.canLookUp("  ", false));
  }

  @Test
  public void ignoresAnswerForChangedSearch()
  {
    assertTrue(MissingMapRules.isActual(QUERY, 2, QUERY, 2));
    // An older request, another text in the search field, a dropped request.
    assertFalse(MissingMapRules.isActual(QUERY, 2, QUERY, 1));
    assertFalse(MissingMapRules.isActual(QUERY, 2, "puerto de Tarifa", 2));
    assertFalse(MissingMapRules.isActual(null, 2, QUERY, 2));
  }
}

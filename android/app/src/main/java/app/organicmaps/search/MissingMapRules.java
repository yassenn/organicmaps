package app.organicmaps.search;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.downloader.CountryItem;

/**
 * Decides when the search offers to download the map with the place named in the query.
 */
final class MissingMapRules
{
  enum Offer
  {
    // Nothing to download.
    NONE,
    DOWNLOAD,
    // The last download has failed.
    RETRY,
    // Is being downloaded or waits in the queue.
    PROGRESS
  }

  private MissingMapRules() {}

  static boolean canLookUp(@NonNull String query, boolean isCategory)
  {
    return !isCategory && !query.trim().isEmpty();
  }

  /**
   * The download has finished or was cancelled: the next one may be started elsewhere.
   * @param status One of CountryItem.STATUS_* constants.
   */
  static boolean isDownloadEnded(int status)
  {
    final Offer offer = getOffer(status, true);
    return offer != Offer.PROGRESS && offer != Offer.RETRY;
  }

  /**
   * The answer is only for the query it was requested for.
   * @param requestedQuery {@code null} if there is no active request.
   */
  static boolean isActual(@Nullable String requestedQuery, long requestTimestamp, @NonNull String currentQuery,
                          long answerTimestamp)
  {
    return requestTimestamp == answerTimestamp && currentQuery.equals(requestedQuery);
  }

  /**
   * @param status One of CountryItem.STATUS_* constants.
   * @param isStartedHere The user has started this download from the offer: other downloads are not shown.
   */
  @NonNull
  static Offer getOffer(int status, boolean isStartedHere)
  {
    return switch (status)
    {
      case CountryItem.STATUS_DOWNLOADABLE -> Offer.DOWNLOAD;
      case CountryItem.STATUS_FAILED -> Offer.RETRY;
      case CountryItem.STATUS_ENQUEUED, CountryItem.STATUS_PROGRESS, CountryItem.STATUS_APPLYING ->
        isStartedHere ? Offer.PROGRESS : Offer.NONE;
      default -> Offer.NONE;
    };
  }
}

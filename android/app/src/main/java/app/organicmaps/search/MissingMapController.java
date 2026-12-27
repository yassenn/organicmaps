package app.organicmaps.search;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.downloader.MapManagerHelper;
import app.organicmaps.sdk.downloader.CountryItem;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.util.UiUtils;
import java.util.List;

/**
 * The row above the search results that offers to download the map with the place named in the query.
 */
class MissingMapController implements MapManager.StorageCallback
{
  // The search ends after every short pause in typing: wait longer to not look up unfinished words.
  private static final long LOOKUP_DELAY_MS = 600;

  @NonNull
  private final View mFrame;
  @NonNull
  private final TextView mStatus;
  @NonNull
  private final TextView mName;
  @NonNull
  private final TextView mDetails;
  @NonNull
  private final Button mButton;
  @NonNull
  private final SearchPageViewModel mViewModel;
  @NonNull
  private final Runnable mOnDownloaded;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final int mStorageSlot;

  @Nullable
  private String mQuery;
  private long mTimestamp;
  @Nullable
  private CountryItem mCountry;
  // Tells what route the map is needed for, if it is offered for a route.
  @Nullable
  private String mRouteStatus;

  /**
   * @param onDownloaded Called when the offered map becomes available and the query is still the same.
   */
  MissingMapController(@NonNull View frame, @NonNull SearchPageViewModel viewModel, @NonNull Runnable onDownloaded)
  {
    mFrame = frame;
    mStatus = frame.findViewById(R.id.missing_map_status);
    mName = frame.findViewById(R.id.missing_map_name);
    mDetails = frame.findViewById(R.id.missing_map_details);
    mButton = frame.findViewById(R.id.missing_map_download);
    mButton.setOnClickListener(v -> onDownloadClicked());
    mViewModel = viewModel;
    mOnDownloaded = onDownloaded;
    mStorageSlot = MapManager.nativeSubscribe(this);

    // The download could end while there was no controller.
    final String started = mViewModel.getStartedMissingMap();
    if (started != null)
      forgetEndedDownload(started, CountryItem.fill(started).status);
  }

  void destroy()
  {
    reset();
    MapManager.nativeUnsubscribe(mStorageSlot);
  }

  /** Hides the offer and drops the pending lookup. */
  void reset()
  {
    mHandler.removeCallbacksAndMessages(null);
    mQuery = null;
    mCountry = null;
    mRouteStatus = null;
    UiUtils.hide(mFrame);
  }

  /** A new search cancels the lookup in the engine, but a shown offer stays until the query is changed. */
  void onSearchStart()
  {
    if (mCountry == null)
      reset();
  }

  void onSearchEnd(@NonNull String query, boolean isCategory)
  {
    // The same query may be searched again, e.g. when the map is moved: keep the offer then.
    if (query.equals(mQuery))
      return;

    reset();
    if (!MissingMapRules.canLookUp(query, isCategory))
      return;

    mQuery = query;
    mHandler.postDelayed(() -> {
      mTimestamp = System.nanoTime();
      SearchEngine.findPlaceMap(mFrame.getContext(), query, mTimestamp);
    }, LOOKUP_DELAY_MS);
  }

  /** Offers the map of one of the ends of the route in {@code query}. */
  void offerForRoute(@NonNull String query, @NonNull CountryItem country, @NonNull String status)
  {
    if (!query.equals(mQuery) || !country.equals(mCountry))
      reset();

    mQuery = query;
    mCountry = country;
    mRouteStatus = status;
    update();
  }

  void onPlaceMapFound(@NonNull String countryId, @NonNull String currentQuery, long timestamp)
  {
    if (!MissingMapRules.isActual(mQuery, mTimestamp, currentQuery, timestamp))
      return;

    final CountryItem country = CountryItem.fill(countryId);
    // The map is already downloaded.
    if (MissingMapRules.getOffer(country.status, true) == MissingMapRules.Offer.NONE)
      return;

    // If the map is being downloaded, then the row is hidden, but the search will be repeated with the new map.
    mCountry = country;
    update();
  }

  @Override
  public void onStatusChanged(List<MapManager.StorageCallbackData> data)
  {
    // The search may be closed or changed.
    for (MapManager.StorageCallbackData item : data)
      forgetEndedDownload(item.countryId, item.newStatus);

    if (mCountry == null)
      return;

    for (MapManager.StorageCallbackData item : data)
    {
      if (!item.countryId.equals(mCountry.id))
        continue;

      if (item.newStatus == CountryItem.STATUS_DONE)
      {
        reset();
        mOnDownloaded.run();
      }
      else
      {
        mCountry.update();
        update();
      }
      return;
    }
  }

  @Override
  public void onProgress(String countryId, long localSize, long remoteSize)
  {
    if (mCountry == null || !mCountry.id.equals(countryId))
      return;

    mCountry.update();
    update();
  }

  private void forgetEndedDownload(@NonNull String countryId, int status)
  {
    if (countryId.equals(mViewModel.getStartedMissingMap()) && MissingMapRules.isDownloadEnded(status))
      mViewModel.setStartedMissingMap(null);
  }

  private boolean isStartedHere(@NonNull CountryItem country)
  {
    // The route needs the map, whoever has started the download.
    return mRouteStatus != null || country.id.equals(mViewModel.getStartedMissingMap());
  }

  private void onDownloadClicked()
  {
    if (mCountry == null)
      return;

    final CountryItem country = mCountry;
    final Runnable onAccept = () -> mViewModel.setStartedMissingMap(country.id);
    if (MissingMapRules.getOffer(country.status, isStartedHere(country)) == MissingMapRules.Offer.RETRY)
      MapManagerHelper.warn3gAndRetry(mFrame.getContext(), country.id, onAccept);
    else
      MapManagerHelper.warn3gAndDownload(mFrame.getContext(), country.id, onAccept);
  }

  private void update()
  {
    final MissingMapRules.Offer offer = MissingMapRules.getOffer(mCountry.status, isStartedHere(mCountry));
    if (offer == MissingMapRules.Offer.NONE)
    {
      UiUtils.hide(mFrame);
      return;
    }

    final Context context = mFrame.getContext();
    final String size = StringUtils.getFileSizeString(context, mCountry.totalSize);
    final boolean hasParent = !CountryItem.isRoot(mCountry.topmostParentId);

    mStatus.setText(getStatus(context, offer));
    // Screen readers announce the change of the name in the visible row: don't repeat it with every progress update.
    if (!UiUtils.isVisible(mFrame))
    {
      UiUtils.show(mFrame);
      mName.setText(mCountry.name);
    }
    mDetails.setText(hasParent ? mCountry.topmostParentName + " • " + size : size);

    final int buttonText = offer == MissingMapRules.Offer.RETRY ? R.string.downloader_retry : R.string.download;
    mButton.setText(buttonText);
    mButton.setContentDescription(context.getString(buttonText) + ", " + mCountry.name + ", " + size);
    UiUtils.showIf(offer != MissingMapRules.Offer.PROGRESS, mButton);
  }

  @NonNull
  private String getStatus(@NonNull Context context, @NonNull MissingMapRules.Offer offer)
  {
    if (offer != MissingMapRules.Offer.PROGRESS)
      return mRouteStatus != null ? mRouteStatus : context.getString(R.string.search_map_not_downloaded);
    if (mCountry.status == CountryItem.STATUS_ENQUEUED)
      return context.getString(R.string.downloader_queued);
    return context.getString(R.string.downloader_downloading) + " "
  + StringUtils.formatPercent(mCountry.progress / 100, true);
  }
}

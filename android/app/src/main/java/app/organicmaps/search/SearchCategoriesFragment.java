package app.organicmaps.search;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.base.BaseMwmRecyclerFragment;

public class SearchCategoriesFragment
    extends BaseMwmRecyclerFragment<CategoriesAdapter> implements CategoriesAdapter.CategoriesUiListener
{
  @Override
  public void onViewCreated(View view, Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    ViewCompat.setOnApplyWindowInsetsListener(getRecyclerView(), null);
    getAdapter().updateCategories(this);

    ((SearchFragment) getParentFragment()).setRecyclerScrollListener(getRecyclerView());

    // SCA-180 Rev 3 §R5 — the Where-to quick cells. The hosting activity is MwmActivity; the
    // cells navigate to a saved Home/Work place (or offer to set it) and arm a route stop.
    final Activity activity = requireActivity();
    if (activity instanceof MwmActivity mwmActivity)
    {
      view.findViewById(R.id.quick_cell_home).setOnClickListener(v -> mwmActivity.onSearchQuickCellHome());
      view.findViewById(R.id.quick_cell_work).setOnClickListener(v -> mwmActivity.onSearchQuickCellWork());
      view.findViewById(R.id.quick_cell_add_stop).setOnClickListener(v -> mwmActivity.onSearchQuickCellAddStop());
    }
  }

  @NonNull
  @Override
  protected CategoriesAdapter createAdapter()
  {
    return new CategoriesAdapter(this);
  }

  @Override
  protected int getLayoutRes()
  {
    return R.layout.fragment_search_categories;
  }

  @Override
  public void onSearchCategorySelected(String category)
  {
    if (!passCategory(getParentFragment(), category))
      passCategory(requireActivity(), category);
  }

  private static boolean passCategory(Object listener, String category)
  {
    if (!(listener instanceof CategoriesAdapter.CategoriesUiListener))
      return false;

    ((CategoriesAdapter.CategoriesUiListener) listener).onSearchCategorySelected(category);
    return true;
  }
}

package app.organicmaps.util.bottomsheet;

import android.text.method.LinkMovementMethod;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.R;

/** The last row of the main menu: the map data credit that DATA_LICENSE.txt asks for, with its links. */
class MapDataCreditAdapter extends RecyclerView.Adapter<MapDataCreditAdapter.ViewHolder>
{
  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
  {
    final TextView view = (TextView) LayoutInflater.from(parent.getContext())
                              .inflate(R.layout.bottom_sheet_map_data_credit, parent, false);
    view.setMovementMethod(LinkMovementMethod.getInstance());
    return new ViewHolder(view);
  }

  @Override
  public void onBindViewHolder(@NonNull ViewHolder holder, int position)
  {}

  @Override
  public int getItemCount()
  {
    return 1;
  }

  static class ViewHolder extends RecyclerView.ViewHolder
  {
    ViewHolder(@NonNull TextView view)
    {
      super(view);
    }
  }
}

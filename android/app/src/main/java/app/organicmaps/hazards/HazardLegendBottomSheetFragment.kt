package app.organicmaps.hazards

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.scarpirates.hazards.HazardSigns
import app.scarpirates.hazards.HazardType
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * "What the map shows" — the hazard legend bottom sheet (SCA-54 Rev 10 §6).
 *
 * The rows come from [HazardLegendRows.all]: one row per hazard type (its road sign, name,
 * meaning, the spoken phrase in quotes), three extra camera rows, then the block "Colours on the
 * route" with one swatch row per colour. Everything, the closing notes included, is in the one
 * scrolling list, so nothing is cut off on a small screen.
 *
 * The spoken phrases match HazardAlertService.speech() so the legend words are the voice words
 * (recognition over recall).
 */
class HazardLegendBottomSheetFragment : BottomSheetDialogFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.hazard_legend_bottom_sheet, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<TextView>(R.id.hazardLegendTitle).setText(R.string.hazard_legend_title)
        view.findViewById<TextView>(R.id.hazardLegendSubtitle).setText(R.string.hazard_legend_subtitle)

        val list = view.findViewById<RecyclerView>(R.id.hazardLegendList)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = HazardLegendAdapter(HazardLegendRows.all(), isInMorocco())
    }

    /** The signs of the country the driver is in. */
    private fun isInMorocco(): Boolean {
        val location = MwmApplication.from(requireContext()).locationHelper.savedLocation ?: return false
        return HazardSigns.isMoroccan(location.latitude, location.longitude)
    }

    private class HazardLegendAdapter(private val rows: List<HazardLegendRow>, private val isMoroccan: Boolean) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        // One view type per kind of row, so a recycled swatch row never becomes an icon row.
        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is HazardLegendRow.Type -> VIEW_TYPE
            is HazardLegendRow.Extra -> VIEW_EXTRA
            is HazardLegendRow.RouteColour -> VIEW_COLOUR
            is HazardLegendRow.Header -> VIEW_HEADER
            is HazardLegendRow.Note -> VIEW_NOTE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                VIEW_HEADER -> TextHolder(inflater.inflate(R.layout.hazard_legend_header, parent, false))
                VIEW_NOTE -> TextHolder(inflater.inflate(R.layout.hazard_legend_note, parent, false))
                else -> RowHolder(inflater.inflate(R.layout.hazard_legend_row, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val context = holder.itemView.context
            when (val row = rows[position]) {
                is HazardLegendRow.Type -> {
                    holder as RowHolder
                    holder.icon.setImageResource(signOf(row.type))
                    holder.name.setText(HazardLegendRows.nameOf(row.type))
                    holder.meaning.setText(HazardLegendRows.meaningOf(row.type))
                    // Spoken phrase in typographic quotes; the words are the voice words.
                    holder.says.text = "\u201C" + context.getString(HazardLegendRows.saysOf(row.type)) + "\u201D"
                    holder.says.visibility = View.VISIBLE
                }
                is HazardLegendRow.Extra -> {
                    holder as RowHolder
                    holder.icon.setImageResource(
                        when (row.look) {
                            HazardLegendRow.Extra.Look.MOTORWAY_CAMERA -> app.scarpirates.hazards.R.drawable.scar_sign_radar_es_motorway
                            HazardLegendRow.Extra.Look.WATCHED_STRETCH -> HazardSigns.of(HazardType.POSSIBLE_RADAR, false)
                            else -> HazardSigns.of(HazardType.FIXED_CAMERA, isMoroccan)
                        })
                    val isOtherSide = row.look == HazardLegendRow.Extra.Look.CAMERA_OTHER_SIDE
                    holder.icon.setBackgroundResource(if (isOtherSide) R.drawable.bg_scar_other_side else 0)
                    val edge = if (isOtherSide) context.resources.getDimensionPixelSize(R.dimen.scar_space_1) else 0
                    holder.icon.setPadding(edge, edge, edge, edge)
                    holder.name.setText(row.name)
                    holder.meaning.setText(row.meaning)
                    holder.says.visibility = View.GONE
                }
                is HazardLegendRow.RouteColour -> {
                    holder as RowHolder
                    holder.icon.setImageResource(R.drawable.scar_legend_route_swatch)
                    ImageViewCompat.setImageTintList(
                        holder.icon, ColorStateList.valueOf(ContextCompat.getColor(context, row.colour)))
                    holder.name.setText(row.name)
                    holder.meaning.setText(row.meaning)
                    holder.says.visibility = View.GONE
                }
                is HazardLegendRow.Header -> (holder as TextHolder).text.setText(row.title)
                is HazardLegendRow.Note -> (holder as TextHolder).text.setText(row.text)
            }
        }

        /** The official radar zones, which that row is about, are Moroccan. */
        private fun signOf(type: HazardType): Int =
            HazardSigns.of(type, isMoroccan || type == HazardType.POSSIBLE_RADAR)

        override fun getItemCount(): Int = rows.size

        class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.hazard_legend_row_icon)
            val name: TextView = view.findViewById(R.id.hazard_legend_row_name)
            val meaning: TextView = view.findViewById(R.id.hazard_legend_row_meaning)
            val says: TextView = view.findViewById(R.id.hazard_legend_row_says)
        }

        class TextHolder(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.hazard_legend_text)
        }

        private companion object {
            const val VIEW_TYPE = 0
            const val VIEW_EXTRA = 1
            const val VIEW_COLOUR = 2
            const val VIEW_HEADER = 3
            const val VIEW_NOTE = 4
        }
    }

    companion object {
        const val TAG = "hazard_legend"

        @JvmStatic
        fun show(fragmentManager: FragmentManager) {
            HazardLegendBottomSheetFragment().show(fragmentManager, TAG)
        }
    }
}

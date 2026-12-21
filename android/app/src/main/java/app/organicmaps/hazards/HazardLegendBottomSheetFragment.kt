package app.organicmaps.hazards

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import app.scarpirates.hazards.HazardType
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * "What the map shows" — the hazard legend bottom sheet (SCA-54 Rev 10 §6).
 *
 * One row per [HazardType], generated from [HazardType.entries] so the row set
 * extends automatically with any future type: 28 dp glyph-on-plate + type name +
 * one-line meaning + the spoken phrase in quotes. The mobile-camera row uses its
 * dedicated green plate ([R.color.scar_marker_camera]); the other five reuse the
 * [R.color.scar_severity_critical] / warning / caution / info / neutral tokens.
 *
 * The spoken phrases match HazardAlertService.speech() so the legend words are
 * the voice words (recognition over recall).
 *
 * Reuses the menu-sheet chrome (handle + title + RecyclerView, see
 * util/bottomsheet/MenuBottomSheetFragment) with an added subtitle and footer.
 */
class HazardLegendBottomSheetFragment : BottomSheetDialogFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.hazard_legend_bottom_sheet, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<TextView>(R.id.hazardLegendTitle).setText(R.string.hazard_legend_title)
        view.findViewById<TextView>(R.id.hazardLegendSubtitle).setText(R.string.hazard_legend_subtitle)
        view.findViewById<TextView>(R.id.hazardLegendFooter).setText(R.string.hazard_legend_footer)

        val list = view.findViewById<RecyclerView>(R.id.hazardLegendList)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = HazardLegendAdapter(HazardType.entries)
    }

    private class HazardLegendAdapter(private val types: List<HazardType>) :
        RecyclerView.Adapter<HazardLegendAdapter.RowHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.hazard_legend_row, parent, false)
            return RowHolder(view)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val type = types[position]
            val context = holder.itemView.context
            holder.icon.setImageResource(iconOf(type))
            holder.name.setText(nameOf(type))
            holder.meaning.setText(meaningOf(type))
            // Spoken phrase in typographic quotes; the words are the voice words.
            holder.says.text = "\u201C" + context.getString(saysOf(type)) + "\u201D"
        }

        override fun getItemCount(): Int = types.size

        class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.hazard_legend_row_icon)
            val name: TextView = view.findViewById(R.id.hazard_legend_row_name)
            val meaning: TextView = view.findViewById(R.id.hazard_legend_row_meaning)
            val says: TextView = view.findViewById(R.id.hazard_legend_row_says)
        }
    }

    companion object {
        const val TAG = "hazard_legend"

        @JvmStatic
        fun show(fragmentManager: FragmentManager) {
            HazardLegendBottomSheetFragment().show(fragmentManager, TAG)
        }

        // Exhaustive `when`: adding a HazardType is a compile error here until a
        // glyph, a name, a meaning line, and a spoken phrase are supplied.
        @DrawableRes
        private fun iconOf(type: HazardType): Int = when (type) {
            HazardType.FIXED_CAMERA -> R.drawable.scar_hazard_fixed_camera
            HazardType.MOBILE_CAMERA -> R.drawable.scar_hazard_mobile_camera
            HazardType.POLICE -> R.drawable.scar_hazard_police
            HazardType.ACCIDENT -> R.drawable.scar_hazard_accident
            HazardType.HAZARD -> R.drawable.scar_hazard_hazard
            HazardType.TRAFFIC_JAM -> R.drawable.scar_hazard_traffic_jam
            HazardType.RED_LIGHT_CAMERA -> R.drawable.scar_hazard_traffic_jam
            HazardType.ROADWORKS -> R.drawable.scar_hazard_roadworks
            HazardType.CLOSURE -> R.drawable.scar_hazard_closure
            HazardType.WEATHER -> R.drawable.scar_hazard_weather
            HazardType.OBSTACLE -> R.drawable.scar_hazard_obstacle
            HazardType.DANGER_ZONE -> R.drawable.scar_hazard_danger_zone
            HazardType.SURVEILLANCE_CAMERA -> R.drawable.scar_hazard_surveillance
        }

        @StringRes
        private fun nameOf(type: HazardType): Int = when (type) {
            HazardType.FIXED_CAMERA -> R.string.pref_hazards_fixed_camera
            HazardType.MOBILE_CAMERA -> R.string.pref_hazards_mobile_camera
            HazardType.POLICE -> R.string.pref_hazards_police
            HazardType.ACCIDENT -> R.string.pref_hazards_accident
            HazardType.HAZARD -> R.string.pref_hazards_hazard
            HazardType.TRAFFIC_JAM -> R.string.pref_hazards_traffic_jam
            HazardType.RED_LIGHT_CAMERA -> R.string.pref_hazards_red_light_camera
            HazardType.ROADWORKS -> R.string.pref_hazards_roadworks
            HazardType.CLOSURE -> R.string.pref_hazards_closure
            HazardType.WEATHER -> R.string.pref_hazards_weather
            HazardType.OBSTACLE -> R.string.pref_hazards_obstacle
            HazardType.DANGER_ZONE -> R.string.pref_hazards_danger_zone
            HazardType.SURVEILLANCE_CAMERA -> R.string.pref_hazards_surveillance_camera
        }

        @StringRes
        private fun meaningOf(type: HazardType): Int = when (type) {
            HazardType.FIXED_CAMERA -> R.string.hazard_legend_meaning_fixed_camera
            HazardType.MOBILE_CAMERA -> R.string.hazard_legend_meaning_mobile_camera
            HazardType.POLICE -> R.string.hazard_legend_meaning_police
            HazardType.ACCIDENT -> R.string.hazard_legend_meaning_accident
            HazardType.HAZARD -> R.string.hazard_legend_meaning_hazard
            HazardType.TRAFFIC_JAM -> R.string.hazard_legend_meaning_traffic_jam
            HazardType.RED_LIGHT_CAMERA -> R.string.hazard_legend_meaning_red_light_camera
            HazardType.ROADWORKS -> R.string.hazard_legend_meaning_roadworks
            HazardType.CLOSURE -> R.string.hazard_legend_meaning_closure
            HazardType.WEATHER -> R.string.hazard_legend_meaning_weather
            HazardType.OBSTACLE -> R.string.hazard_legend_meaning_obstacle
            HazardType.DANGER_ZONE -> R.string.hazard_legend_meaning_danger_zone
            HazardType.SURVEILLANCE_CAMERA -> R.string.hazard_legend_meaning_surveillance_camera
        }

        @StringRes
        private fun saysOf(type: HazardType): Int = when (type) {
            HazardType.FIXED_CAMERA -> R.string.hazard_legend_says_fixed_camera
            HazardType.MOBILE_CAMERA -> R.string.hazard_legend_says_mobile_camera
            HazardType.POLICE -> R.string.hazard_legend_says_police
            HazardType.ACCIDENT -> R.string.hazard_legend_says_accident
            HazardType.HAZARD -> R.string.hazard_legend_says_hazard
            HazardType.TRAFFIC_JAM -> R.string.hazard_legend_says_traffic_jam
            HazardType.RED_LIGHT_CAMERA -> R.string.hazard_legend_says_red_light_camera
            HazardType.ROADWORKS -> R.string.hazard_legend_says_roadworks
            HazardType.CLOSURE -> R.string.hazard_legend_says_closure
            HazardType.WEATHER -> R.string.hazard_legend_says_weather
            HazardType.OBSTACLE -> R.string.hazard_legend_says_obstacle
            HazardType.DANGER_ZONE -> R.string.hazard_legend_says_danger_zone
            HazardType.SURVEILLANCE_CAMERA -> R.string.hazard_legend_says_surveillance_camera
        }
    }
}

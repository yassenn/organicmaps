package app.organicmaps.journey

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.util.ThemeUtils
import app.organicmaps.util.UiUtils
import app.scarpirates.journey.DriveCards
import app.scarpirates.journey.FoundStop
import app.scarpirates.journey.Service
import app.scarpirates.journey.StopFilter
import app.scarpirates.journey.StopSearch
import app.scarpirates.journey.StopText
import app.scarpirates.journey.StopsAhead
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import app.scarpirates.journey.R as Words

/** Places to stop at on the next stretch of the route, or car parks near its end. A tap adds one to the route. */
class StopsAheadSheet : BottomSheetDialogFragment() {
    private var rows: List<FoundStop>? = null
    private var filter = StopFilter.ALL
    private val adapter = StopsAdapter(::onTap)

    private val parkingAt: DoubleArray? get() = arguments?.getDoubleArray(ARG_PARKING_AT)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.scar_stops_sheet, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        view.findViewById<RecyclerView>(R.id.scar_stops_list).apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@StopsAheadSheet.adapter
        }
        val parking = parkingAt
        if (parking != null) {
            view.findViewById<TextView>(R.id.scar_stops_title).setText(Words.string.scar_stops_parking_title)
            StopSearch.parking(parking[0], parking[1], ::found)
        } else {
            addFilters(view.findViewById(R.id.scar_stops_filters)) {
                filter = it
                show()
            }
            findAhead()
        }
    }

    private fun findAhead() {
        StopSearch.ahead(MwmApplication.from(requireContext()).locationHelper.savedLocation, ::found)
    }

    private fun found(found: List<FoundStop>) {
        rows = found
        show()
    }

    private fun show() {
        val view = view ?: return
        val shown = rows?.filter { parkingAt != null || it.stop.matches(filter) } ?: return
        adapter.rows = shown
        val message = view.findViewById<TextView>(R.id.scar_stops_message)
        UiUtils.showIf(shown.isEmpty(), message)
        UiUtils.showIf(shown.isNotEmpty(), view.findViewById(R.id.scar_stops_list))
        message.text = if (parkingAt != null) {
            getString(Words.string.scar_stops_parking_none, distance(DriveCards.PARKING_RADIUS_M))
        } else {
            getString(Words.string.scar_stops_none, distance(StopsAhead.AHEAD_M))
        }
    }

    private fun distance(meters: Double) = StringUtils.nativeFormatDistance(meters).toString(requireContext())

    private fun onTap(row: FoundStop) {
        dismiss()
        val kind = StopText.kinds(row.stop).firstOrNull()?.let(::getString).orEmpty()
        StopAdder.add(row.stop.name, kind, row.stop.lat, row.stop.lon)
    }

    companion object {
        private const val TAG = "StopsAheadSheet"
        private const val ARG_PARKING_AT = "parking_at"

        internal fun addFilters(parent: LinearLayout, onChosen: (StopFilter) -> Unit) {
            val padding = parent.resources.getDimensionPixelSize(R.dimen.scar_space_1)
            val white = ContextCompat.getColor(parent.context, R.color.white_primary)
            val attributes = parent.context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
            val plain = attributes.getColor(0, Color.GRAY)
            attributes.recycle()
            val colors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(white, plain))
            for (value in StopFilter.entries) {
                val filter = TextView(parent.context).apply {
                    setText(title(value))
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setTextColor(colors)
                    setBackgroundResource(R.drawable.bg_scar_filter)
                    minHeight = parent.resources.getDimensionPixelSize(R.dimen.scar_filter_height)
                    setPadding(padding, padding, padding, padding)
                    isSelected = value == StopFilter.ALL
                    setOnClickListener {
                        for (i in 0 until parent.childCount) parent.getChildAt(i).isSelected = i == value.ordinal
                        onChosen(value)
                    }
                }
                val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                params.marginEnd = padding
                parent.addView(filter, params)
            }
        }

        private fun title(filter: StopFilter) = when (filter) {
            StopFilter.ALL -> Words.string.scar_stops_all
            StopFilter.FUEL -> Words.string.scar_stops_fuel
            StopFilter.FOOD -> Words.string.scar_stops_food
            StopFilter.PARKING -> Words.string.scar_stops_parking
        }

        fun showAhead(activity: FragmentActivity) = show(activity, StopsAheadSheet())

        fun showParking(activity: FragmentActivity, lat: Double, lon: Double) = show(
            activity,
            StopsAheadSheet().apply { arguments = bundleOf(ARG_PARKING_AT to doubleArrayOf(lat, lon)) },
        )

        private fun show(activity: FragmentActivity, sheet: StopsAheadSheet) {
            val manager = activity.supportFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) sheet.show(manager, TAG)
        }
    }
}

internal class StopsAdapter(private val onTap: (FoundStop) -> Unit) :
    RecyclerView.Adapter<StopsAdapter.Holder>() {
    var rows: List<FoundStop> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val distance: TextView = view.findViewById(R.id.scar_stop_distance)
        val name: TextView = view.findViewById(R.id.scar_stop_name)
        val note: TextView = view.findViewById(R.id.scar_stop_note)
        val services: LinearLayout = view.findViewById(R.id.scar_stop_services)
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.scar_stop_row, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val stop = row.stop
        val context = holder.itemView.context
        holder.itemView.setOnClickListener { onTap(row) }
        holder.distance.text = StringUtils.nativeFormatDistance(row.distanceM).toString(context)
        holder.name.text = StopText.name(context, stop)
        val notes = StopText.notes(context, stop)
        holder.note.text = notes
        UiUtils.showIf(notes.isNotEmpty(), holder.note)
        // The words say it already when there is only one thing.
        val hasIcons = stop.isServiceArea || stop.isRestArea || stop.services.size > 1
        UiUtils.showIf(hasIcons && stop.services.isNotEmpty(), holder.services)
        holder.services.removeAllViews()
        if (hasIcons) for (service in stop.services) holder.services.addView(icon(holder, service))
    }

    private fun icon(holder: Holder, service: Service) = ImageView(holder.itemView.context).apply {
        setImageResource(StopText.iconOf(service))
        contentDescription = context.getString(StopText.nameOf(service))
        ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(ThemeUtils.getColor(context, R.attr.iconTint)))
        val size = resources.getDimensionPixelSize(R.dimen.scar_space_5)
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginEnd = resources.getDimensionPixelSize(R.dimen.scar_space_2)
        }
    }
}

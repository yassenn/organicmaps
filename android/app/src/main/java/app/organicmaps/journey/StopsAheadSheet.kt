package app.organicmaps.journey

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.util.ThemeUtils
import app.organicmaps.util.UiUtils
import app.scarpirates.journey.RouteLine
import app.scarpirates.journey.RouteStop
import app.scarpirates.journey.Service
import app.scarpirates.journey.StopFilter
import app.scarpirates.journey.StopsAhead
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.util.concurrent.Executors

/** Places to stop at on the next stretch of the route, or car parks near its end. A tap adds one to the route. */
class StopsAheadSheet : BottomSheetDialogFragment() {
    internal class Row(val distanceM: Double, val stop: RouteStop)

    private val handler = Handler(Looper.getMainLooper())
    private var rows: List<Row>? = null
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
            view.findViewById<TextView>(R.id.scar_stops_title).setText(R.string.scar_stops_parking_title)
            findParking(parking[0], parking[1])
        } else {
            addFilters(view.findViewById(R.id.scar_stops_filters)) {
                filter = it
                show()
            }
            findAhead()
        }
    }

    override fun onDestroyView() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroyView()
    }

    private fun findAhead() {
        val location = MwmApplication.from(requireContext()).locationHelper.savedLocation
        val points = Framework.nativeGetRoutePolyline()
        if (location == null || points.size < 4) return found(emptyList())
        val region = MapManager.nativeFindCountry(location.latitude, location.longitude)
        val remainingM = DriveCards.remainingM
        search {
            val route = RouteLine(points)
            val currentM =
                route.projectCar(location.latitude, location.longitude, MAX_OFF_ROUTE_M, remainingM)?.alongM ?: 0.0
            StopsAhead.find(route, currentM, StopsAhead.AHEAD_M, StopsAhead.isLeftHandTraffic(region))
                .map { Row(it.alongM - currentM, it) }
        }
    }

    private fun findParking(lat: Double, lon: Double) = search {
        StopsAhead.parkingsNear(lat, lon, DriveCards.PARKING_RADIUS_M).map { place ->
            val metersAway = RouteLine(doubleArrayOf(lat, lon, place.lat, place.lon)).lengthM
            Row(
                metersAway,
                RouteStop(
                    place.name, place.lat, place.lon, metersAway, setOf(Service.PARKING), isServiceArea = false,
                    isRestArea = false, isOtherSide = false, isClosedNow = place.isClosedNow,
                ),
            )
        }
    }

    private fun search(find: () -> List<Row>) {
        SEARCHES.execute {
            // A map that is just being replaced cannot be read: then there is nothing to show.
            val found = try {
                find()
            } catch (_: RuntimeException) {
                emptyList()
            }
            handler.post { found(found) }
        }
    }

    private fun found(found: List<Row>) {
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
            getString(R.string.scar_stops_parking_none, distance(DriveCards.PARKING_RADIUS_M))
        } else {
            getString(R.string.scar_stops_none, distance(StopsAhead.AHEAD_M))
        }
    }

    private fun distance(meters: Double) = StringUtils.nativeFormatDistance(meters).toString(requireContext())

    private fun onTap(row: Row) {
        dismiss()
        val kind = StopsAdapter.kinds(row.stop).firstOrNull()?.let(::getString).orEmpty()
        StopAdder.add(row.stop.name, kind, row.stop.lat, row.stop.lon)
    }

    companion object {
        private const val TAG = "StopsAheadSheet"
        private const val ARG_PARKING_AT = "parking_at"
        private const val MAX_OFF_ROUTE_M = 500.0
        private val SEARCHES = Executors.newSingleThreadExecutor { Thread(it, "StopsAhead") }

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
            StopFilter.ALL -> R.string.scar_stops_all
            StopFilter.FUEL -> R.string.scar_stops_fuel
            StopFilter.FOOD -> R.string.scar_stops_food
            StopFilter.PARKING -> R.string.scar_stops_parking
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

internal class StopsAdapter(private val onTap: (StopsAheadSheet.Row) -> Unit) :
    RecyclerView.Adapter<StopsAdapter.Holder>() {
    var rows: List<StopsAheadSheet.Row> = emptyList()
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
        val kinds = kinds(stop).map(context::getString)
        holder.name.text = stop.name.ifEmpty { kinds.firstOrNull().orEmpty() }
        // Without a name the kind is the title already.
        val notes = kinds.drop(if (stop.name.isEmpty()) 1 else 0) + listOfNotNull(
            context.getString(R.string.scar_stop_other_side).takeIf { stop.isOtherSide },
            context.getString(R.string.scar_stop_closed).takeIf { stop.isClosedNow },
        )
        holder.note.text = notes.joinToString(", ")
        UiUtils.showIf(notes.isNotEmpty(), holder.note)
        // The words say it already when there is only one thing.
        val hasIcons = stop.isServiceArea || stop.isRestArea || stop.services.size > 1
        UiUtils.showIf(hasIcons && stop.services.isNotEmpty(), holder.services)
        holder.services.removeAllViews()
        if (hasIcons) for (service in stop.services) holder.services.addView(icon(holder, service))
    }

    private fun icon(holder: Holder, service: Service) = ImageView(holder.itemView.context).apply {
        setImageResource(iconOf(service))
        contentDescription = context.getString(nameOf(service))
        ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(ThemeUtils.getColor(context, R.attr.iconTint)))
        val size = resources.getDimensionPixelSize(R.dimen.scar_space_5)
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginEnd = resources.getDimensionPixelSize(R.dimen.scar_space_2)
        }
    }

    companion object {
        /** What it is, in words: the area, or each thing that is there. */
        fun kinds(stop: RouteStop): List<Int> = when {
            stop.isServiceArea -> listOf(R.string.scar_stop_service_area)
            stop.isRestArea -> listOf(R.string.scar_stop_rest_area)
            else -> stop.services.map(::nameOf)
        }

        fun nameOf(service: Service) = when (service) {
            Service.FUEL -> R.string.scar_stops_fuel
            Service.CHARGING -> R.string.scar_stop_charging
            Service.RESTAURANT -> R.string.scar_stop_restaurant
            Service.FAST_FOOD -> R.string.scar_stop_fast_food
            Service.CAFE -> R.string.scar_stop_cafe
            Service.PARKING -> R.string.scar_stops_parking
        }

        @DrawableRes
        fun iconOf(service: Service) = when (service) {
            Service.FUEL -> R.drawable.ic_scar_fuel
            Service.CHARGING -> R.drawable.ic_scar_charging
            Service.RESTAURANT -> R.drawable.ic_scar_restaurant
            Service.FAST_FOOD -> R.drawable.ic_scar_fast_food
            Service.CAFE -> R.drawable.ic_scar_cafe
            Service.PARKING -> R.drawable.ic_scar_parking_p
        }
    }
}

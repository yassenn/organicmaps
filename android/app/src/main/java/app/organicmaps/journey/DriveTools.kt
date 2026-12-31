package app.organicmaps.journey

import android.view.View
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.util.UiUtils
import app.scarpirates.journey.AvoidRoad
import app.scarpirates.journey.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The row of tools in the opened navigation menu: the whole route, places to stop at, a way around. */
@androidx.annotation.UiThread
class DriveTools(private val activity: FragmentActivity, private val row: View, private val closeMenu: Runnable) {
    init {
        onTap(app.organicmaps.R.id.scar_tool_overview) { Framework.nativeShowRouteOverview() }
        onTap(app.organicmaps.R.id.scar_tool_stops) { StopsAheadSheet.showAhead(activity) }
        onTap(app.organicmaps.R.id.scar_tool_avoid) { askWhatToAvoid() }
    }

    private fun onTap(id: Int, action: () -> Unit) {
        row.findViewById<View>(id).setOnClickListener {
            closeMenu.run()
            action()
        }
    }

    /** Stops and ways around are for cars, and for a real drive: a preview shows the plan as it is. */
    fun update() {
        val routing = RoutingController.get()
        val isDriving = routing.isVehicleNavigation && !routing.isPreview
        UiUtils.showIf(isDriving, row.findViewById(app.organicmaps.R.id.scar_tool_stops))
        UiUtils.showIf(isDriving, row.findViewById(app.organicmaps.R.id.scar_tool_avoid))
    }

    private fun askWhatToAvoid() {
        val items = AvoidRoad.LENGTHS_KM.map { AvoidRoad.title(activity, it) } +
            if (AvoidRoad.isAvoiding()) listOf(activity.getString(R.string.scar_avoid_stop)) else emptyList()
        MaterialAlertDialogBuilder(activity, app.organicmaps.R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.scar_avoid_title)
            .setItems(items.toTypedArray()) { _, which ->
                val km = AvoidRoad.LENGTHS_KM.getOrNull(which)
                if (km == null) {
                    AvoidRoad.stop()
                } else {
                    AvoidRoad.avoid(km) { Toast.makeText(activity, it, Toast.LENGTH_SHORT).show() }
                }
            }
            .setNegativeButton(app.organicmaps.R.string.cancel, null)
            .show()
    }
}

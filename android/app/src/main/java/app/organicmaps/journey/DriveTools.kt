package app.organicmaps.journey

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import app.organicmaps.R
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.sdk.util.concurrency.UiThread
import app.organicmaps.util.UiUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The row of tools in the opened navigation menu: the whole route, places to stop at, a way around. */
@androidx.annotation.UiThread
class DriveTools(private val activity: FragmentActivity, private val row: View, private val closeMenu: Runnable) {
    init {
        onTap(R.id.scar_tool_overview) { Framework.nativeShowRouteOverview() }
        onTap(R.id.scar_tool_stops) { StopsAheadSheet.showAhead(activity) }
        onTap(R.id.scar_tool_avoid) { askWhatToAvoid() }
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
        UiUtils.showIf(isDriving, row.findViewById(R.id.scar_tool_stops))
        UiUtils.showIf(isDriving, row.findViewById(R.id.scar_tool_avoid))
    }

    private fun askWhatToAvoid() {
        val lengths = LENGTHS_KM.map { StringUtils.nativeFormatDistance(it * 1000.0).toString(activity) }
        val items = lengths.map { activity.getString(R.string.scar_avoid_next, it) } +
            if (Framework.nativeGetAvoidState() != Framework.AVOID_NOTHING) listOf(activity.getString(R.string.scar_avoid_stop)) else emptyList()
        MaterialAlertDialogBuilder(activity, R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.scar_avoid_title)
            .setItems(items.toTypedArray()) { _, which ->
                if (which < LENGTHS_KM.size) avoid(activity, LENGTHS_KM[which] * 1000.0) else stopAvoiding()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private val LENGTHS_KM = listOf(1, 2, 5, 10, 20)
        private const val WAIT_MS = 60_000L

        /** Told once, after the route that was to lead around it has been built. */
        private var askedAtMs = 0L

        private fun avoid(context: Context, meters: Double) {
            val isPossible = Framework.nativeAvoidRouteAhead(meters)
            // Asked for before, in vain: no new route is on its way.
            val isKnown = isPossible && Framework.nativeGetAvoidState() == Framework.AVOID_NO_WAY
            askedAtMs = if (isPossible && !isKnown) SystemClock.elapsedRealtime() else 0L
            val message = when {
                isKnown -> R.string.scar_avoid_no_way
                isPossible -> R.string.scar_avoid_working
                else -> R.string.scar_avoid_failed
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }

        private fun stopAvoiding() {
            askedAtMs = 0L
            Framework.nativeStopAvoiding()
        }

        @JvmStatic
        fun onRouteBuilt(context: Context) {
            if (askedAtMs == 0L) return
            // It may be another route that was on its way: then the engine starts the right one just after this.
            val app = context.applicationContext
            UiThread.runLater({ tellIfThereIsNoWay(app) }, REBUILD_BEGUN_MS)
        }

        private fun tellIfThereIsNoWay(context: Context) {
            if (askedAtMs == 0L) return
            val state = Framework.nativeGetAvoidState()
            val isRecent = SystemClock.elapsedRealtime() - askedAtMs < WAIT_MS
            if (state == Framework.AVOID_CALCULATING && isRecent) return
            askedAtMs = 0L
            if (state == Framework.AVOID_NO_WAY && isRecent && RoutingController.get().isNavigating)
                Toast.makeText(context, R.string.scar_avoid_no_way, Toast.LENGTH_LONG).show()
        }

        private const val REBUILD_BEGUN_MS = 300L
    }
}

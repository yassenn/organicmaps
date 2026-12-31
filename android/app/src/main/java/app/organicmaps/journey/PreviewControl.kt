package app.organicmaps.journey

import android.content.Context
import android.widget.Toast
import androidx.annotation.UiThread
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.PreviewDrive
import app.organicmaps.sdk.location.TrackRecorder
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.concurrency.UiThread as MainThread

/**
 * Shows the planned drive on the map while the car stands still. Everything that learns from positions or saves them
 * is told that it is only a preview.
 */
@UiThread
object PreviewControl {
    fun interface Listener {
        fun onPreviewChanged()
    }

    private var listener: Listener? = null
    private var helper: LocationHelper? = null
    private var isListeningToNavigation = false

    /** The running preview, or null. */
    var drive: PreviewDrive? = null
        private set

    fun setListener(listener: Listener) {
        this.listener = listener
        val drive = drive ?: return
        drive.setHidden(false)
        if (drive.isAtEnd) MainThread.runLater(::stopIfShown, END_PAUSE_MS)
    }

    /** The screen that takes over may already have set its own. */
    fun removeListener(listener: Listener) {
        if (this.listener !== listener) return
        this.listener = null
        drive?.setHidden(true)
    }

    /** Only from the plan of a route that can be shown. */
    @JvmStatic
    fun start(context: Context) {
        val routing = RoutingController.get()
        if (drive != null || !routing.isPlanning || !routing.isBuilt) return
        if (TrackRecorder.nativeIsTrackRecordingEnabled()) {
            Toast.makeText(context, R.string.scar_preview_recording, Toast.LENGTH_LONG).show()
            return
        }
        val seconds = routing.cachedRoutingInfo?.totalTimeInSeconds ?: 0
        val drive = PreviewDrive.create(Framework.nativeGetRoutePolyline(), seconds.toDouble()) ?: return
        if (!isListeningToNavigation) {
            isListeningToNavigation = true
            routing.addNavigationStateListener { isNavigating -> if (!isNavigating) onNavigationEnded() }
        }
        this.drive = drive
        drive.setListener { onDriveChanged() }
        Framework.nativeSetPreviewDrive(true)
        helper = MwmApplication.from(context).locationHelper.also { it.startPreview(drive) }
        routing.startPreview()
        listener?.onPreviewChanged()
    }

    /** Back to the plan it was started from. False if there is no preview. */
    @JvmStatic
    fun stop(): Boolean {
        if (drive == null) return false
        RoutingController.get().endPreview()
        // A plan from the user's position begins where the engine knows them to be: it has to hear of that first.
        MainThread.runLater({ RoutingController.get().restorePreviewed() }, POSITION_BACK_MS)
        return true
    }

    private fun onDriveChanged() {
        listener?.onPreviewChanged()
        // Not from inside the position that ended it.
        if (drive?.isAtEnd == true) MainThread.runLater(::stopIfShown, END_PAUSE_MS)
    }

    /** Without a screen nothing could bring the plan back: then it ends when the screen is there again. */
    private fun stopIfShown() {
        if (listener != null && drive?.isAtEnd == true) stop()
    }

    /** By [stop], or in any other way: the phone's own position comes back at once. */
    private fun onNavigationEnded() {
        val ended = drive ?: return
        drive = null
        ended.setListener(null)
        // The route is closed after the state has changed, and until then the engine must not see the car jump.
        MainThread.runLater {
            // A new preview may have begun meanwhile.
            if (drive != null) return@runLater
            helper?.stopPreview()
            Framework.nativeSetPreviewDrive(false)
        }
        listener?.onPreviewChanged()
    }

    private const val END_PAUSE_MS = 2_500L
    private const val POSITION_BACK_MS = 500L
}

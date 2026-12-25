package app.organicmaps.selfinstall

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.widget.TextView
import app.organicmaps.BuildConfig
import app.organicmaps.MwmActivity
import app.organicmaps.R
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.concurrency.UiThread
import app.organicmaps.settings.SettingsActivity
import com.google.android.material.snackbar.Snackbar

/**
 * Every update from a computer takes the app out of Android Auto again. Says so on the map once per app version, only
 * to someone who has used the reinstall before, and never while there is a route.
 */
internal class AutoSelfInstallReminder(private val app: Application) : Application.ActivityLifecycleCallbacks {
    private val currentVersion = "${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}"
    private var mapActivity: Activity? = null
    private var snackbar: Snackbar? = null
    private val showIfNeeded = Runnable { mapActivity?.let(::remind) }

    fun register() {
        app.registerActivityLifecycleCallbacks(this)
        RoutingController.get().addNavigationStateListener { isNavigating -> if (isNavigating) hide() }
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !is MwmActivity || !isDue()) return
        mapActivity = activity
        UiThread.runLater(showIfNeeded, DELAY_MS)
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity !== mapActivity) return
        UiThread.cancelDelayedTasks(showIfNeeded)
        mapActivity = null
        hide()
    }

    private fun isDue(): Boolean {
        // The cheap check first: most of the time there is nothing to ask the system about.
        if (!AutoSelfInstaller.hasBeenUsed(app)) return false
        val routing = RoutingController.get()
        return AutoSelfInstallRules.shouldRemind(
            state = AutoSelfInstaller.getState(app),
            hasUsedReinstall = true,
            remindedVersion = AutoSelfInstaller.remindedVersion(app),
            currentVersion = currentVersion,
            isRouteActive = routing.isNavigating || routing.isPlanning,
        )
    }

    private fun remind(activity: Activity) {
        val root = activity.findViewById<View>(R.id.coordinator)
        if (root == null || !isDue()) return
        val bar = Snackbar.make(root, R.string.auto_self_install_reminder, DURATION_MS)
        bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = MAX_LINES
        bar.setAction(R.string.auto_self_install_reminder_action) { SettingsActivity.startForAndroidAuto(activity) }
        bar.show()
        snackbar = bar
        AutoSelfInstaller.markReminded(app, currentVersion)
    }

    private fun hide() {
        snackbar?.dismiss()
        snackbar = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val DELAY_MS = 4_000L
        const val DURATION_MS = 12_000
        const val MAX_LINES = 3
    }
}

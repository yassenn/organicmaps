package app.scarpirates.journey

import android.content.Context
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.sdk.util.concurrency.UiThread as MainThread

/** Leads the route around the road ahead, for the phone and the car screen alike. */
@UiThread
object AvoidRoad {
    fun interface Teller {
        fun tell(@StringRes message: Int)
    }

    @JvmField
    val LENGTHS_KM = listOf(1, 2, 5, 10, 20)
    private const val WAIT_MS = 60_000L
    private const val REBUILD_BEGUN_MS = 300L

    /** Told once, after the route that was to lead around it has been built. */
    private var askedAtMs = 0L

    @JvmStatic
    fun isAvoiding() = Framework.nativeGetAvoidState() != Framework.AVOID_NOTHING

    @JvmStatic
    fun title(context: Context, km: Int): String =
        context.getString(R.string.scar_avoid_next, StringUtils.nativeFormatDistance(km * 1000.0).toString(context))

    @JvmStatic
    fun avoid(km: Int, teller: Teller) {
        val isPossible = Framework.nativeAvoidRouteAhead(km * 1000.0)
        // Asked for before, in vain: no new route is on its way.
        val isKnown = isPossible && Framework.nativeGetAvoidState() == Framework.AVOID_NO_WAY
        askedAtMs = if (isPossible && !isKnown) SystemClock.elapsedRealtime() else 0L
        teller.tell(
            when {
                isKnown -> R.string.scar_avoid_no_way
                isPossible -> R.string.scar_avoid_working
                else -> R.string.scar_avoid_failed
            },
        )
    }

    @JvmStatic
    fun stop() {
        askedAtMs = 0L
        Framework.nativeStopAvoiding()
    }

    @JvmStatic
    fun onRouteBuilt(teller: Teller) {
        if (askedAtMs == 0L) return
        // It may be another route that was on its way: then the engine starts the right one just after this.
        MainThread.runLater({ tellIfThereIsNoWay(teller) }, REBUILD_BEGUN_MS)
    }

    private fun tellIfThereIsNoWay(teller: Teller) {
        if (askedAtMs == 0L) return
        val state = Framework.nativeGetAvoidState()
        val isRecent = SystemClock.elapsedRealtime() - askedAtMs < WAIT_MS
        if (state == Framework.AVOID_CALCULATING && isRecent) return
        askedAtMs = 0L
        if (state == Framework.AVOID_NO_WAY && isRecent && RoutingController.get().isNavigating)
            teller.tell(R.string.scar_avoid_no_way)
    }
}

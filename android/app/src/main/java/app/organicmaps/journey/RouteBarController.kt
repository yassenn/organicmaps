package app.organicmaps.journey

import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.annotation.VisibleForTesting
import androidx.constraintlayout.widget.ConstraintLayout
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.routing.RouteMarkType
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.util.UiUtils
import app.scarpirates.hazards.Hazard
import app.scarpirates.hazards.HazardSigns
import app.scarpirates.hazards.HazardType
import app.scarpirates.hazards.RouteHazards
import app.scarpirates.hazards.WatchedZone
import app.scarpirates.journey.BarMark
import app.scarpirates.journey.DriveCards
import app.scarpirates.journey.JourneySettings
import app.scarpirates.journey.RouteBar
import app.scarpirates.journey.RouteLine
import java.util.concurrent.Executors

/** Fills the [RouteBarView] of the navigation screen with what the map shows on the route. */
class RouteBarController private constructor(private val view: RouteBarView) {
    private class Measured(val points: DoubleArray, val line: RouteLine)
    private class Ready(val line: RouteLine, val marks: List<BarMark<RouteBarView.Icon>>)

    private val handler = Handler(Looper.getMainLooper())
    private val helper = MwmApplication.from(view.context).locationHelper
    private val hazardsListener = RouteHazards.Listener(::onRouteHazards)
    private val locationListener = LocationListener { onLocation() }
    private val driveCardsListener = DriveCards.Listener(::show)

    /** Of the worker's thread: a route is measured once. */
    private var measured: Measured? = null
    private var ready: Ready? = null
    private var isWhole = false
    private var isStarted = false

    init {
        view.setOnClickListener {
            isWhole = !isWhole
            show()
        }
        view.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) view.post(::show) }
    }

    fun start() {
        // Read again each time: the settings are another screen.
        if (!JourneySettings(view.context).hasRouteBar) {
            UiUtils.hide(view)
            return
        }
        isStarted = true
        RouteHazards.addListener(hazardsListener)
        DriveCards.addListener(driveCardsListener)
        helper.addListener(locationListener)
        onRouteHazards(RouteHazards.current)
    }

    fun stop() {
        isStarted = false
        RouteHazards.removeListener(hazardsListener)
        DriveCards.removeListener(driveCardsListener)
        helper.removeListener(locationListener)
        handler.removeCallbacksAndMessages(null)
    }

    private fun onRouteHazards(snapshot: RouteHazards.Snapshot?) {
        if (snapshot == null) {
            ready = null
            show()
            return
        }
        val stops = Framework.nativeGetRoutePoints().filter { it.mPointType == RouteMarkType.Intermediate && !it.mIsPassed }
            .map { doubleArrayOf(it.mLat, it.mLon) }
        worker.execute {
            val line = measured?.takeIf { it.points.contentEquals(snapshot.route) }?.line
                ?: RouteLine(snapshot.route).also { measured = Measured(snapshot.route, it) }
            val marks = marks(line, snapshot.hazards, stops)
            handler.post {
                if (!isStarted) return@post
                ready = Ready(line, marks)
                show()
            }
        }
    }

    private fun onLocation() {
        if (isStarted) show()
    }

    private fun show() {
        val ready = ready
        val location = helper.savedLocation
        val current = if (ready == null || location == null) {
            null
        } else {
            ready.line.projectCar(location.latitude, location.longitude, OFF_ROUTE_M, DriveCards.remainingM)
        }
        // On a low screen there is no room for it between the other buttons.
        val hasRoom = view.height >= MIN_HEIGHT_DP * view.resources.displayMetrics.density
        val isWanted = isStarted && current != null && !DriveCards.isJunctionShown &&
            RoutingController.get().isVehicleNavigation
        // Invisible, not gone: its height is asked for above.
        view.visibility = if (isWanted && hasRoom) View.VISIBLE else View.INVISIBLE
        if (!isWanted || !hasRoom || ready == null || current == null) return
        val content = RouteBar.layOut(ready.marks, current.alongM, ready.line.lengthM, isWhole, view.minGap)
        val distance = StringUtils.nativeFormatDistance(content.shownM).toString(view.context)
        view.show(content, distance)
        view.contentDescription =
            view.context.getString(if (isWhole) R.string.scar_route_bar_whole else R.string.scar_route_bar_near, distance)
    }

    companion object {
        private const val OFF_ROUTE_M = 300.0
        private const val ON_ROUTE_M = 200.0
        private const val MIN_HEIGHT_DP = 140

        internal fun marks(line: RouteLine, hazards: List<Hazard>, stops: List<DoubleArray>): List<BarMark<RouteBarView.Icon>> {
            val out = ArrayList<BarMark<RouteBarView.Icon>>()
            for (hazard in hazards) {
                val type = WatchedZone.shownType(hazard)
                // The middle of a long stretch may lie beside a bend: then one of its ends is on the route.
                val places = listOf(listOf(hazard.lat, hazard.lon)) +
                    hazard.line?.filter { it.size >= 2 }.orEmpty().let { listOfNotNull(it.firstOrNull(), it.lastOrNull()) }
                val at = places.firstNotNullOfOrNull { p -> line.projectAll(p[0], p[1], ON_ROUTE_M).ifEmpty { null } }
                at?.mapTo(out) { BarMark(it.alongM, priority(type), RouteBarView.Icon(HazardSigns.of(hazard))) }
            }
            for (stop in stops) {
                val at = line.project(stop[0], stop[1], ON_ROUTE_M) ?: continue
                out += BarMark(at.alongM, STOP_PRIORITY, RouteBarView.Icon(R.drawable.ic_scar_bar_stop))
            }
            return out
        }

        private const val STOP_PRIORITY = 10

        private fun priority(type: HazardType) = when (type) {
            HazardType.CLOSURE -> 9
            HazardType.ACCIDENT -> 8
            HazardType.FIXED_CAMERA, HazardType.RED_LIGHT_CAMERA -> 7
            HazardType.MOBILE_CAMERA, HazardType.POLICE -> 6
            HazardType.TRAFFIC_JAM, HazardType.POSSIBLE_RADAR -> 5
            HazardType.OBSTACLE, HazardType.HAZARD, HazardType.WEATHER -> 4
            HazardType.ROADWORKS -> 3
            HazardType.DANGER_ZONE -> 2
            HazardType.SURVEILLANCE_CAMERA -> 1
        }

        @VisibleForTesting
        internal fun params(res: Resources) =
            ConstraintLayout.LayoutParams(res.getDimensionPixelSize(R.dimen.scar_route_bar_width), 0).apply {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                bottomToTop = R.id.zoom_buttons_container
                // Over the middle of the round buttons, as wide as they are.
                startToStart = R.id.zoom_buttons_container
                endToEnd = R.id.zoom_buttons_container
                // Clear of the button that shows a track being recorded.
                topMargin = (TOP_DP * res.displayMetrics.density).toInt()
                bottomMargin = res.getDimensionPixelSize(R.dimen.scar_space_3)
                matchConstraintMaxHeight = (MAX_HEIGHT_DP * res.displayMetrics.density).toInt()
                verticalBias = 1f
            }

        /** Null on the screens without navigation. */
        @JvmStatic
        fun create(frame: View): RouteBarController? {
            if (frame !is ConstraintLayout) return null
            val buttons = frame.findViewById<ViewGroup>(R.id.map_buttons_inner_right) as? ConstraintLayout ?: return null
            val res = frame.resources
            val bar = RouteBarView(frame.context).apply { id = R.id.scar_route_bar }
            buttons.addView(bar, params(res))
            return RouteBarController(bar)
        }

        private val worker = Executors.newSingleThreadExecutor { Thread(it, "RouteBar") }
        private const val TOP_DP = 24
        private const val MAX_HEIGHT_DP = 320
    }
}

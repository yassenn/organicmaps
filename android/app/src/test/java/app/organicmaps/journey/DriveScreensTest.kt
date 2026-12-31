package app.organicmaps.journey

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import app.organicmaps.sdk.routing.CarDirection
import app.organicmaps.sdk.routing.LaneInfo
import app.organicmaps.sdk.routing.LaneWay
import app.organicmaps.sdk.routing.roadshield.RoadShield
import app.organicmaps.sdk.routing.roadshield.RoadShieldInfo
import app.organicmaps.sdk.routing.roadshield.RoadShieldType
import app.organicmaps.sdk.util.Distance
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.sdk.widgets.speedlimit.SpeedLimitView
import app.scarpirates.hazards.HazardSigns
import app.scarpirates.hazards.HazardType
import app.scarpirates.journey.BarMark
import app.scarpirates.journey.BarView
import app.scarpirates.journey.DriveCards
import app.scarpirates.journey.FoundStop
import app.scarpirates.journey.JourneySettings
import app.scarpirates.journey.Junction
import app.scarpirates.journey.JunctionSign
import app.scarpirates.journey.RouteStop
import app.scarpirates.journey.Service
import com.google.android.material.bottomsheet.BottomSheetBehavior
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** The parts of the navigation screen on the real layouts. With SCAR_SHOTS_DIR set it also saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [DriveScreensTest.Formats::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DriveScreensTest {
    /** The engine writes distances, and there is none here. */
    @Implements(StringUtils::class)
    object Formats {
        @JvmStatic
        @Implementation
        fun nativeFormatDistance(meters: Double): Distance =
            if (meters < 1000) Distance(meters, "%.0f".format(meters), 0) else Distance(meters / 1000, "%.0f".format(meters / 1000), 1)
    }

    private val shots = System.getenv("SCAR_SHOTS_DIR")?.let(::File)
    private val screens = listOf(
        "portrait" to "w360dp-h780dp-port", "small" to "w360dp-h640dp-port", "landscape" to "w780dp-h360dp-land",
        "small-landscape" to "w640dp-h360dp-land",
    )
    private lateinit var root: FrameLayout
    private lateinit var frame: ViewGroup

    @After
    fun clean() = DriveCards.close()

    private fun context(qualifiers: String): Context {
        RuntimeEnvironment.setQualifiers("$qualifiers-xhdpi")
        // Its inflater draws the vector images of the layouts.
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity.get().setTheme(R.style.MwmTheme_MainActivity)
        return activity.create().get()
    }

    private fun showNavigation(qualifiers: String, isMenuOpen: Boolean = false) {
        val context = context(qualifiers)
        root = FrameLayout(context)
        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.layout_nav, root, true)
        root.findViewById<TextView>(R.id.street).text = "AP-7, Girona"
        root.findViewById<TextView>(R.id.distance).text = "400 m"
        root.findViewById<ImageView>(R.id.turn).setImageResource(app.organicmaps.sdk.R.drawable.ic_turn_left_sharp)
        BottomSheetBehavior.from(root.findViewById<View>(R.id.nav_bottom_sheet)).apply {
            peekHeight = context.resources.getDimensionPixelSize(R.dimen.nav_menu_height)
            state = if (isMenuOpen) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_COLLAPSED
        }
        frame = inflater.inflate(R.layout.map_buttons_layout_navigation, root, false) as ViewGroup
        root.addView(frame, 0)
        frame.findViewById<View>(R.id.track_recording_status)?.visibility = View.GONE
        root.findViewById<SpeedLimitView>(R.id.nav_speed_limit).setSpeedLimit(80, false)
    }

    private fun layOut(view: View = root, height: Int = view.resources.displayMetrics.heightPixels) {
        val width = view.resources.displayMetrics.widthPixels
        repeat(2) {
            view.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, if (height == 0) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, width, view.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun picture(name: String, view: View = root) {
        val dir = shots ?: return
        dir.mkdirs()
        val isNight = view.resources.configuration.uiMode and 0x30 == 0x20
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (isNight) Color.rgb(38, 44, 52) else Color.rgb(238, 234, 224))
        view.draw(Canvas(bitmap))
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun rect(view: View) = Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }

    private fun lane(way: LaneWay, isActive: Boolean) = LaneInfo(arrayOf(way), if (isActive) way else LaneWay.None)

    private val exit = arrayOf(
        lane(LaneWay.Through, false), lane(LaneWay.Through, false), lane(LaneWay.SlightRight, true),
    )

    private fun junction(direction: CarDirection, vararg lanes: LaneInfo) = Junction.of(direction, arrayOf(*lanes))

    @Test
    fun junctionIsReadFromTheLanes() {
        assertEquals(Junction(3, 2, 2, true, 1, true), junction(CarDirection.ExitHighwayToRight, *exit))
        assertEquals(
            Junction(3, 0, 1, true, 1, false),
            junction(
                CarDirection.GoStraight, lane(LaneWay.Through, true), lane(LaneWay.Through, true),
                lane(LaneWay.SlightRight, false),
            ),
        )
        assertNull("one lane", junction(CarDirection.ExitHighwayToRight, lane(LaneWay.SlightRight, true)))
        assertNull("wrong side", junction(CarDirection.ExitHighwayToLeft, *exit))
        assertNull("a crossing", junction(CarDirection.TurnRight, *exit))
        assertNull(
            "a gap",
            junction(
                CarDirection.ExitHighwayToRight, lane(LaneWay.Through, true), lane(LaneWay.Through, false),
                lane(LaneWay.SlightRight, true),
            ),
        )
        assertNull(
            "no exit",
            junction(CarDirection.GoStraight, lane(LaneWay.Through, true), lane(LaneWay.Through, true)),
        )
    }

    private fun shield(text: String) = RoadShield::class.java.declaredConstructors.first { it.parameterCount == 3 }
        .apply { isAccessible = true }.newInstance(RoadShieldType.GenericBlue, text, null) as RoadShield

    private val signs = mapOf(
        "exit" to JunctionSign.of(CarDirection.ExitHighwayToRight, "14", arrayOf(shield("C-17")), " > Mollet;Vic;Puigcerdà"),
        "left" to JunctionSign.of(CarDirection.ExitHighwayToLeft, "", arrayOf(shield("AP-7"), shield("E-15")), " > Tarragona;Lleida"),
        "past" to JunctionSign.of(CarDirection.GoStraight, "", arrayOf(shield("A-2")), " : Autovía del Nordeste"),
    )

    @Test
    fun boardIsReadFromTheStreet() {
        val exit = signs.getValue("exit")!!
        assertEquals(listOf("Mollet", "Vic"), exit.places)
        assertEquals(listOf("C-17"), exit.roads)
        assertEquals("14", exit.exit)
        assertEquals(listOf("Autovía del Nordeste"), signs.getValue("past")!!.places)
        assertNull(JunctionSign.of(CarDirection.ExitHighwayToRight, "", emptyArray(), " "))
    }

    /** The text and the places in it as GetFullRoadName in routing_session.cpp makes them. */
    @Test
    fun boardIsCutOutOfTheWholeText() {
        fun read(street: String, vararg at: Int, roads: Array<RoadShield> = arrayOf(shield("A-7"))) = JunctionSign.of(
            CarDirection.ExitHighwayToRight,
            street,
            RoadShieldInfo::class.java.declaredConstructors.single().apply { isAccessible = true }
                .newInstance(roads, at[0], at[1], at[2], at[3]) as RoadShieldInfo,
        )!!

        val whole = read("14B : [A-7] > Tánger;طنجة", 6, 11, 0, 3)
        assertEquals("14B", whole.exit)
        assertEquals(listOf("A-7"), whole.roads)
        assertEquals(listOf("Tánger", "طنجة"), whole.places)

        val astral = read("𝟭𝟰 > Vic", 0, 0, 0, 2, roads = emptyArray())
        assertEquals("𝟭𝟰", astral.exit)
        assertEquals(listOf("Vic"), astral.places)

        val named = read("[A-7] Autovía", 0, 5, 0, 0)
        assertEquals("", named.exit)
        assertEquals(listOf("Autovía"), named.places)
        assertNull(JunctionSign.of(CarDirection.GoStraight, "", null))
    }

    @Test
    fun forkToAMotorwayIsBlueWhereItsNumberSaysSo() {
        val fork = JunctionSign.of(CarDirection.TurnSlightLeft, "", arrayOf(shield("AP-7")), "")!!
        assertTrue(fork.isBlue("Spain_Catalonia_Provincia de Barcelona"))
        assertFalse(fork.isBlue("France_Occitanie"))
    }

    @Test
    fun arrowPointsWhereTheDriverGoes() {
        showNavigation("${screens.first().second}-notnight")
        val view = root.findViewById<JunctionView>(R.id.scar_junction_view)
        view.visibility = View.VISIBLE
        layOut()
        for (lanes in 2..8) {
            for (taken in 1..lanes) {
                val right = view.picture.heading(Junction(lanes, lanes - taken, lanes - 1, isRight = true, taken, takesExit = true))
                assertTrue("right, $taken of $lanes: $right", right.first > 0.6f && right.second < 0)
                val left = view.picture.heading(Junction(lanes, 0, taken - 1, isRight = false, taken, takesExit = true))
                assertEquals("left, $taken of $lanes", -right.first, left.first, 0.01f)
                if (taken == lanes) continue
                for (isRight in listOf(true, false)) {
                    val first = if (isRight) 0 else lanes - taken
                    val on = view.picture.heading(Junction(lanes, first, first + taken - 1, isRight, lanes - taken, takesExit = false))
                    assertEquals("straight on, $taken of $lanes", 0f, on.first, 0.01f)
                }
            }
        }
    }

    @Test
    fun junctionPictures() {
        val left = Junction(4, 0, 1, isRight = false, exitLanes = 2, takesExit = true)
        val past = Junction(3, 0, 1, isRight = true, exitLanes = 1, takesExit = false)
        val fork = Junction(4, 2, 3, isRight = true, exitLanes = 2, takesExit = true)
        val wide = Junction(6, 5, 5, isRight = true, exitLanes = 1, takesExit = true)
        val pastLeft = Junction(3, 1, 2, isRight = false, exitLanes = 1, takesExit = false)
        for ((screen, size) in screens) {
            for (night in listOf("notnight", "night")) {
                for ((name, junction) in listOf("exit" to Junction.of(CarDirection.ExitHighwayToRight, exit)!!, "left" to left, "past" to past, "fork" to fork, "wide" to wide, "pastleft" to pastLeft)) {
                    showNavigation("$size-$night")
                    val view = root.findViewById<JunctionView>(R.id.scar_junction_view)
                    view.visibility = View.VISIBLE
                    view.show(junction, signs[name])
                    layOut()
                    picture("junction-$name-$screen-$night")
                    for (id in listOf(R.id.street_frame, R.id.nav_next_turn_frame, R.id.nav_bottom_sheet, R.id.nav_speed_limit)) {
                        val other = rect(root.findViewById(id))
                        assertFalse("$name $screen on ${root.resources.getResourceEntryName(id)}", Rect.intersects(rect(view), other))
                    }
                    assertTrue(view.width > 200 * view.resources.displayMetrics.density)
                }
            }
        }
    }

    @Test
    fun routeBarStandsOverTheZoomButtons() {
        // On a phone held sideways there is no room for it.
        for ((screen, size) in screens.filter { it.second.endsWith("port") }) {
            showNavigation("$size-notnight")
            val bar = RouteBarView(frame.context)
            frame.findViewById<ViewGroup>(R.id.map_buttons_inner_right).addView(bar, RouteBarController.params(frame.resources))
            val icon = { type: HazardType -> RouteBarView.Icon(HazardSigns.of(type, false)) }
            bar.show(
                BarView(
                    listOf(
                        0.15f to BarMark(3000.0, 7, icon(HazardType.FIXED_CAMERA)),
                        0.4f to BarMark(8000.0, 3, icon(HazardType.ROADWORKS)),
                        0.7f to BarMark(14000.0, 10, RouteBarView.Icon(R.drawable.ic_scar_bar_stop)),
                    ),
                    20_000.0, hasEnd = true,
                ),
                "20 km",
            )
            layOut()
            picture("bar-$screen")
            for (id in listOf(R.id.nav_zoom_in, R.id.nav_zoom_out)) {
                val button = root.findViewById<View>(id)
                if (button != null && button.isLaidOut) assertFalse(screen, Rect.intersects(rect(bar), rect(button)))
            }
            assertTrue("$screen ${bar.height}", rect(bar).bottom <= root.height)
        }
    }

    @Test
    fun toolsInTheOpenMenu() {
        for ((screen, size) in screens) {
            for (language in listOf("en", "es")) {
                showNavigation("$language-$size-notnight", isMenuOpen = true)
                layOut()
                picture("tools-$screen-$language")
                for (id in listOf(R.id.scar_tool_overview, R.id.scar_tool_stops, R.id.scar_tool_avoid)) {
                    val tool = root.findViewById<View>(id)
                    assertTrue("$screen $language", tool.height >= 48 * tool.resources.displayMetrics.density)
                    assertTrue("$screen $language ${rect(tool)}", rect(tool).bottom <= root.height)
                }
            }
        }
    }

    @Test
    fun previewControls() {
        for ((screen, size) in screens) {
            showNavigation("$size-night")
            PreviewBar.create(frame) {}
            val bar = frame.findViewById<View>(R.id.scar_preview_pause).parent as View
            var shown: View = bar
            while (shown !== frame) {
                shown.visibility = View.VISIBLE
                shown = shown.parent as View
            }
            frame.findViewById<TextView>(R.id.scar_preview_speed_text).text = "\u00D74"
            layOut()
            picture("preview-$screen")
            assertFalse(screen, Rect.intersects(rect(bar), rect(root.findViewById(R.id.nav_bottom_sheet))))
        }
    }

    @Test
    fun cardsOfTheDrive() {
        val cards = listOf(
            "france" to DriveCards.Card.Country("France", "France_Occitanie_Aude"),
            "morocco" to DriveCards.Card.Country("Morocco", "Morocco_Rabat-Sale-Zemmour-Zaer"),
            "parking" to DriveCards.Card.Parking(3, 34.0, -6.8),
        )
        for ((screen, size) in screens) {
            for ((name, card) in cards) {
                showNavigation("$size-notnight")
                val view = DriveCardView.create(root.context as AppCompatActivity, frame, 0) {}!!
                view.start()
                DriveCards.show(card, 1000)
                layOut()
                picture("card-$name-$screen")
                // On a low screen it may lie over the zoom buttons for the seconds it is there.
                val others = listOf(R.id.nav_next_turn_frame, R.id.nav_bottom_sheet) +
                    if (screen == "small") emptyList() else listOf(R.id.nav_zoom_in)
                for (id in others)
                    assertFalse("$name $screen", Rect.intersects(rect(view.shown!!), rect(root.findViewById(id))))
                view.stop()
            }
        }
    }

    @Test
    fun stopsList() {
        for (qualifiers in listOf("en-w360dp-h780dp-port-notnight", "es-w360dp-h780dp-port-night")) {
            val context = context(qualifiers)
            val sheet = LayoutInflater.from(context).inflate(R.layout.scar_stops_sheet, FrameLayout(context), false)
            val list = sheet.findViewById<RecyclerView>(R.id.scar_stops_list)
            list.layoutManager = LinearLayoutManager(context)
            var tapped: FoundStop? = null
            fun row(km: Int, name: String, vararg services: Service, isArea: Boolean = false, isOtherSide: Boolean = false) =
                FoundStop(
                    km * 1000.0,
                    RouteStop(name, 41.0, 2.0, km * 1000.0, setOf(*services), isArea, false, isOtherSide, false),
                )
            val rows = listOf(
                row(4, "Àrea del Montseny", Service.FUEL, Service.RESTAURANT, Service.CAFE, Service.CHARGING, isArea = true),
                row(9, "Repsol", Service.FUEL, isOtherSide = true),
                row(12, "", Service.PARKING),
                row(18, "Àrea de Servei de l'Empordà Nord amb un nom molt llarg", Service.FUEL, Service.FAST_FOOD, isArea = true),
            )
            list.adapter = StopsAdapter { tapped = it }.also { it.rows = rows }
            StopsAheadSheet.addFilters(sheet.findViewById(R.id.scar_stops_filters)) {}
            list.visibility = View.VISIBLE
            sheet.findViewById<View>(R.id.scar_stops_message).visibility = View.GONE
            layOut(sheet, 0)
            picture("stops-${qualifiers.take(2)}", sheet)
            list.getChildAt(1).performClick()
            assertEquals("Repsol", tapped?.stop?.name)
        }
    }
}

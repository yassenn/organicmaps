package app.organicmaps.maplayer

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.preference.Preference
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import app.organicmaps.maplayer.MapButtonsController.LayoutMode
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.settings.DrivingNames
import app.organicmaps.settings.HabitPreference
import app.scarpirates.drive.DrivingFix
import app.scarpirates.drive.DrivingHabits
import app.scarpirates.drive.DrivingHabitsService
import app.scarpirates.drive.DrivingHabitsTracker
import app.scarpirates.drive.Habit
import app.scarpirates.drive.HabitTotals
import app.scarpirates.drive.Nickname
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The nickname's card on the real map screen and its settings rows. With SCAR_SHOTS_DIR set it also saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrivingNicknameCardTest {
    private val shots = System.getenv("SCAR_SHOTS_DIR")?.let(::File)
    private var nowMs = 1_000_000L
    private lateinit var root: FrameLayout
    private var card: DrivingNicknameCard? = null

    private fun use(tracker: DrivingHabitsTracker?) = DrivingHabitsService::class.java.getDeclaredField("tracker").run {
        isAccessible = true
        set(DrivingHabitsService, tracker)
    }

    private fun parked(habits: DrivingHabits) = DrivingHabitsTracker({ nowMs }, { null }, habits) {}.also {
        repeat(200) { _ ->
            nowMs += 1_000
            it.onFix(DrivingFix(nowMs, 40.0, -3.0, 0.0, null, 5.0))
        }
        use(it)
    }

    private fun show(qualifiers: String, layout: Int = R.layout.map_buttons_layout_regular) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val context = ContextThemeWrapper(
            Robolectric.buildActivity(Activity::class.java).get(),
            R.style.MwmTheme_MainActivity,
        )
        root = FrameLayout(context)
        val frame = LayoutInflater.from(context).inflate(layout, root, false) as ViewGroup
        root.addView(frame)
        val margin = context.resources.run {
            getDimensionPixelSize(R.dimen.scar_dock_height) + getDimensionPixelSize(R.dimen.scar_space_4)
        }
        card = DrivingNicknameCard.create(frame, margin) {}?.also { it.start() }
        layOut()
    }

    private fun layOut() {
        val metrics = root.resources.displayMetrics
        repeat(2) {
            root.measure(
                MeasureSpec.makeMeasureSpec(metrics.widthPixels, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(metrics.heightPixels, MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun picture(name: String, background: Int) {
        val dir = shots ?: return
        dir.mkdirs()
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap).apply { drawColor(background) })
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun rect(v: View) = Rect(0, 0, v.width, v.height).also { root.offsetDescendantRectToMyCoords(v, it) }

    private fun text(id: Int) = root.findViewById<TextView>(id).text.toString()

    @After
    fun stop() {
        card?.stop()
        use(null)
    }

    @Test
    fun everyNicknameFitsOnEveryScreen() {
        val screens =
            listOf(
                "en-w320dp-h568dp-notnight-xhdpi",
                "es-w384dp-h832dp-night-xhdpi",
                "es-w700dp-h330dp-land-notnight-xhdpi",
            )
        for (screen in screens) {
            for (nickname in Nickname.entries) {
                val tracker = parked(DrivingHabits(HabitTotals(countedKm = 10.0), nickname))
                show(screen)
                val label = "$screen $nickname"
                val shown = card!!.shown
                assertNotNull(label, shown)
                val place = rect(shown!!)
                assertTrue("$label $place", place.top >= 0 && place.left >= 0 && place.right <= root.width)
                assertTrue(label, place.right <= rect(root.findViewById(R.id.report_hazard_fab)).left)
                assertTrue(label, place.bottom <= rect(root.findViewById(R.id.map_buttons_bottom)).top)
                for (id in listOf(
                    R.id.driving_nickname_name,
                    R.id.driving_nickname_line,
                    R.id.driving_nickname_dismiss,
                )) {
                    val lines = root.findViewById<TextView>(id).layout
                    assertEquals(label, 0, lines.getEllipsisCount(lines.lineCount - 1))
                }
                assertEquals(View.VISIBLE, root.findViewById<View>(R.id.driving_nickname_note).visibility)
                if (nickname ==
                    Nickname.TYRE_SLAYER
                ) {
                    picture(
                        "card-$screen",
                        if ("-night" in
                            screen
                        ) {
                            Color.DKGRAY
                        } else {
                            Color.LTGRAY
                        },
                    )
                }
                card!!.stop()
                assertEquals(nickname, tracker.habits.nickname)
            }
        }
    }

    @Test
    fun buttonDismissesIt() {
        val tracker = parked(DrivingHabits(HabitTotals(countedKm = 10.0), Nickname.LEAD_FOOT, Nickname.ICE_VEINS))
        show("en-w384dp-h832dp-xhdpi")
        assertEquals(root.context.getString(R.string.driving_nickname_card_new), text(R.id.driving_nickname_title))
        assertEquals(View.GONE, root.findViewById<View>(R.id.driving_nickname_note).visibility)
        root.findViewById<View>(R.id.driving_nickname_dismiss).performClick()
        assertNull(card!!.shown)
        assertEquals(Nickname.LEAD_FOOT, tracker.habits.seen)
    }

    @Test
    fun warningCoversItAndMovingHidesIt() {
        val tracker = parked(DrivingHabits(HabitTotals(countedKm = 10.0), Nickname.LEAD_FOOT))
        show("en-w384dp-h832dp-xhdpi")
        card!!.setCovered(true)
        assertNull(card!!.shown)
        card!!.setCovered(false)
        assertNotNull(card!!.shown)
        nowMs += 1_000
        tracker.onFix(DrivingFix(nowMs, 40.0, -3.0, 3.0, null, 5.0))
        card!!.setCovered(true)
        card!!.setCovered(false)
        assertNull(card!!.shown)
    }

    /** The real controller with only the card in it; its view models say nothing but the layout mode. */
    private class Controller(layoutMode: MutableLiveData<LayoutMode>, card: DrivingNicknameCard) :
        MapButtonsController() {
        private val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }

        init {
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            for (field in MapButtonsController::class.java.declaredFields) {
                field.isAccessible = true
                if (field.type == DrivingNicknameCard::class.java) field.set(this, card)
                if (!ViewModel::class.java.isAssignableFrom(field.type)) continue
                val model = mock(field.type) { call ->
                    when {
                        call.method.name == "getLayoutMode" -> layoutMode
                        call.method.returnType.isAssignableFrom(MutableLiveData::class.java) -> MutableLiveData<Any>()
                        else -> null
                    }
                }
                field.set(this, model)
            }
        }

        override fun getViewLifecycleOwner() = owner
    }

    @Test
    fun routePlanningHidesItAtOnce() {
        parked(DrivingHabits(HabitTotals(countedKm = 10.0), Nickname.LEAD_FOOT))
        show("en-w384dp-h832dp-xhdpi")
        val layoutMode = MutableLiveData(LayoutMode.regular)
        val controller = Controller(layoutMode, card!!)
        val routing = RoutingController.get()
        val state = RoutingController::class.java.getDeclaredField("mState").apply { isAccessible = true }
        val before = state.get(routing)
        try {
            controller.onStart()
            assertNotNull(card!!.shown)
            state.set(routing, state.type.enumConstants!!.first { it.toString() == "PREPARE" })
            assertNotNull(card!!.shown)
            layoutMode.value = LayoutMode.planning
            assertNull(card!!.shown)
        } finally {
            state.set(routing, before)
        }
        layoutMode.value = LayoutMode.regular
        assertNotNull(card!!.shown)
    }

    @Test
    fun missingKmAgreeWithTheirNumber() {
        fun missing(km: Double) = DrivingNames.missing(
            RuntimeEnvironment.getApplication(),
            DrivingHabits(HabitTotals(countedKm = DrivingHabits.LEARNING_KM - km)),
        )
        RuntimeEnvironment.setQualifiers("es")
        assertEquals("Falta 1 km de conducción para tu apodo", missing(0.4))
        assertEquals("Faltan 5 km de conducción para tu apodo", missing(5.0))
        RuntimeEnvironment.setQualifiers("en")
        assertEquals("1 km of driving to go until your nickname", missing(1.0))
    }

    @Test
    fun navigationScreenHasNoCard() {
        parked(DrivingHabits(HabitTotals(countedKm = 10.0), Nickname.LEAD_FOOT))
        show("en-w384dp-h832dp-xhdpi", R.layout.map_buttons_layout_navigation)
        assertNull(card)
    }

    @Test
    fun settingsRowsShowTheHabits() {
        for (screen in listOf("en-w384dp-h832dp-notnight-xhdpi", "es-w384dp-h832dp-night-xhdpi")) {
            RuntimeEnvironment.setQualifiers(screen)
            val context = ContextThemeWrapper(
                Robolectric.buildActivity(Activity::class.java).get(),
                R.style.MwmTheme,
            )
            val preferences: PreferenceScreen =
                PreferenceManager(context).inflateFromResource(context, R.xml.prefs_driving_nickname, null)
            preferences.findPreference<Preference>("driving_nickname_name")!!.apply {
                setTitle(DrivingNames.name(Nickname.TYRE_SLAYER))
                setSummary(DrivingNames.line(Nickname.TYRE_SLAYER))
            }
            val wildness = listOf(0.0, 90.0, 55.0, 20.0)
            for (habit in Habit.entries) {
                preferences.findPreference<HabitPreference>("driving_nickname_${habit.name.lowercase()}")!!.apply {
                    setTitle(DrivingNames.habit(habit))
                    show(wildness[habit.ordinal])
                    assertEquals(context.getString(DrivingNames.wildness(wildness[habit.ordinal])), summary)
                }
            }
            root = FrameLayout(context)
            val rows = RecyclerView(context)
            rows.layoutManager = LinearLayoutManager(context)
            rows.adapter = PreferenceGroupAdapter(preferences)
            rows.setBackgroundColor(context.getColor(R.color.bg_cards))
            root.addView(rows)
            layOut()
            assertEquals(9, rows.childCount)
            picture("settings-$screen", Color.WHITE)
        }
    }
}

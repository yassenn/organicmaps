package app.organicmaps.maplayer

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import app.organicmaps.R
import app.scarpirates.hazards.Hazard
import app.scarpirates.hazards.HazardAlert
import app.scarpirates.hazards.HazardFix
import app.scarpirates.hazards.HazardType
import app.scarpirates.hazards.RadarHere
import java.io.File
import java.time.Duration
import java.util.concurrent.ExecutorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "Radar here" button on the real screens' layouts: its size, its place clear of everything
 * else, and what a tap, a double tap and Undo do. With SCAR_SHOTS_DIR set it also saves pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadarHereButtonTest {
  private val zone = Hazard(
    id = "ma-bo7052-row-1", type = HazardType.POSSIBLE_RADAR, lat = 35.05, lon = -5.5, createdAt = "2021-12-30T00:00:00Z",
    road = "N1 km 1-9", line = listOf(listOf(35.0, -5.5), listOf(35.05, -5.5), listOf(35.1, -5.5)),
  )
  private val shots = System.getenv("SCAR_SHOTS_DIR")?.let(::File)

  private lateinit var root: FrameLayout
  private lateinit var frame: ViewGroup
  private var button: RadarHereButton? = null

  private fun set(name: String, value: Any?) = RadarHere::class.java.getDeclaredField(name).run {
    isAccessible = true
    set(RadarHere, value)
  }

  /** On the zone, driving, with a good position: as after a location fix. */
  private fun inZone(offered: Boolean = true) {
    val now = System.currentTimeMillis()
    val place = Class.forName("app.scarpirates.hazards.RadarHere\$Place").declaredConstructors.first { it.parameterCount == 3 }
    place.isAccessible = true
    set("place", place.newInstance(HazardFix(35.05, -5.5, headingDeg = 0.0, speedMps = 20.0), 5f, now))
    set("zone", if (offered) zone else null)
    set("checkedAtMs", now)
  }

  @Before
  fun clean() {
    set("saved", null)
    set("zone", null)
  }

  @After
  fun stop() {
    button?.stop()
    awaitWrites()
  }

  private fun awaitWrites() {
    val writes = RadarHere::class.java.getDeclaredField("writes").run { isAccessible = true; get(RadarHere) as ExecutorService }
    writes.submit {}.get()
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun show(navigation: Boolean, qualifiers: String) {
    RuntimeEnvironment.setQualifiers(qualifiers)
    val activity = Robolectric.buildActivity(Activity::class.java).get()
    val context = ContextThemeWrapper(activity, R.style.MwmTheme_MainActivity)
    root = FrameLayout(context)
    // Without a window nothing settles it, and start/end icons stay out.
    root.layoutDirection = context.resources.configuration.layoutDirection
    val inflater = LayoutInflater.from(context)
    if (navigation) {
      inflater.inflate(R.layout.layout_nav, root, true)
      root.findViewById<TextView>(R.id.street).text = "N1, Route d'Azemmour"
      root.findViewById<TextView>(R.id.distance).text = "1.2 km"
      root.findViewById<android.widget.ImageView>(R.id.turn).setImageResource(app.organicmaps.sdk.R.drawable.ic_turn_left_sharp)
      root.findViewById<TextView>(R.id.speed_value).text = "87"
      root.findViewById<TextView>(R.id.speed_dimen).text = "km/h"
      val sheet = root.findViewById<View>(R.id.nav_bottom_sheet)
      com.google.android.material.bottomsheet.BottomSheetBehavior.from(sheet).apply {
        peekHeight = context.resources.getDimensionPixelSize(R.dimen.nav_menu_height)
        state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED
      }
    }
    frame = inflater.inflate(if (navigation) R.layout.map_buttons_layout_navigation else R.layout.map_buttons_layout_regular, root, false) as ViewGroup
    root.addView(frame, 0)
    frame.findViewById<View>(R.id.free_drive_speed)?.visibility = View.VISIBLE
    frame.findViewById<TextView>(R.id.free_drive_speed_value)?.text = "87"
    frame.findViewById<TextView>(R.id.free_drive_speed_units)?.text = "km/h"
    listOf(R.id.track_recording_status, R.id.search_button_frame).forEach { frame.findViewById<View>(it)?.visibility = View.GONE }
    root.findViewById<app.organicmaps.sdk.widgets.speedlimit.SpeedLimitView>(if (navigation) R.id.nav_speed_limit else R.id.free_drive_speed_limit)
      ?.setSpeedLimit(80, true)
    button = RadarHereButton.create(frame) {
      // As MapButtonsController does.
      frame.findViewById<View>(R.id.build_version)?.visibility = if (button?.isShown == false) View.VISIBLE else View.GONE
    }!!.also { it.start() }
    layout()
  }

  private fun layout() {
    val metrics = root.resources.displayMetrics
    repeat(2) {
      root.measure(MeasureSpec.makeMeasureSpec(metrics.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(metrics.heightPixels, MeasureSpec.EXACTLY))
      root.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
      shadowOf(Looper.getMainLooper()).idle()
    }
  }

  private fun rect(v: View): Rect = Rect(0, 0, v.width, v.height).also {
    root.offsetDescendantRectToMyCoords(v, it)
    it.offset(v.translationX.toInt(), v.translationY.toInt())
  }

  /** View.isShown is always false without a window. */
  private fun isUp(v: View): Boolean = v.visibility == View.VISIBLE && (v === root || isUp(v.parent as View))

  private fun dp(v: Int) = (v * root.resources.displayMetrics.density).toInt()
  private val main get() = frame.findViewById<TextView>(R.id.scar_radar_here_main)
  private val touch get() = frame.findViewById<View>(R.id.scar_radar_here_touch)
  private val undo get() = frame.findViewById<View>(R.id.scar_radar_here_undo)
  private val whole get() = frame.findViewById<View>(R.id.scar_radar_here)

  /** Everything else on screen a driver reads or taps, with a name for the failure. */
  private fun others(): List<Pair<String, Rect>> {
    val ids = listOf(
      R.id.free_drive_speed, R.id.scar_dock, R.id.report_hazard_fab, R.id.nearby_fab, R.id.places_fab, R.id.parking_fab, R.id.my_position,
      R.id.nav_zoom_in, R.id.nav_zoom_out, R.id.scar_hazard_capsule, R.id.scar_hazard_mode_chip, R.id.btn_search, R.id.btn_bookmarks, R.id.street_frame,
      R.id.nav_next_turn_frame, R.id.nav_speed_limit, R.id.nav_bottom_sheet, R.id.lanes, R.id.build_version,
    )
    return ids.mapNotNull { id ->
      val v = root.findViewById<View>(id) ?: return@mapNotNull null
      if (!isUp(v) || v.width == 0) null else root.resources.getResourceEntryName(id) to rect(v)
    }
  }

  private fun picture(name: String) {
    val dir = shots ?: return
    dir.mkdirs()
    val night = root.resources.configuration.uiMode and 0x30 == 0x20
    val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(if (night) Color.rgb(38, 44, 52) else Color.rgb(238, 234, 224))
    val road = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    fun line(width: Float, colour: Int, vararg p: Float) {
      road.strokeWidth = dp(1) * width
      road.color = colour
      for (i in 0 until p.size - 2 step 2) canvas.drawLine(p[i] * root.width, p[i + 1] * root.height, p[i + 2] * root.width, p[i + 3] * root.height, road)
    }
    val minor = if (night) Color.rgb(62, 70, 82) else Color.WHITE
    line(8f, minor, 0f, .3f, 1f, .22f)
    line(8f, minor, 0f, .62f, 1f, .7f)
    line(8f, minor, .22f, 0f, .15f, 1f)
    line(16f, Color.rgb(170, 71, 255), .6f, 1f, .5f, .6f, .62f, .3f, .55f, 0f)
    root.draw(canvas)
    File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private val screens = listOf(
    "portrait" to "w360dp-h780dp-port", "landscape" to "w780dp-h360dp-land",
    "small-portrait" to "w360dp-h640dp-port", "small-landscape" to "w640dp-h360dp-land", "large-portrait" to "w412dp-h915dp-port", "big-font" to "w412dp-h915dp-port",
  )

  private fun onEveryScreen(check: (name: String) -> Unit) {
    for (navigation in listOf(false, true)) for ((name, size) in screens) for (night in listOf(false, true)) for (lang in listOf("en", "es", "ar")) {
      clean()
      inZone()
      val label = "${if (navigation) "navigation" else "free"}-$name-${if (night) "night" else "day"}${if (lang == "en") "" else "-$lang"}"
      if (name == "big-font") RuntimeEnvironment.setFontScale(1.3f)
      show(navigation, "$lang-${if (lang == "ar") "ldrtl" else "ldltr"}-$size-${if (night) "night" else "notnight"}-xhdpi")
      check(label)
      RuntimeEnvironment.setFontScale(1f)
      button!!.stop()
      awaitWrites()
      root.context.deleteDatabase("hazards.db")
    }
  }

  @Test
  fun bigLowAndClearOfEverythingElseOnEveryScreen() = onEveryScreen { label ->
    val screen = Rect(0, 0, root.width, root.height)
    picture(label)
    assertTrue(label, isUp(whole))
    assertTrue("$label: icon", main.compoundDrawables.any { it != null && it.bounds.width() >= dp(36) })
    assertTrue("$label: size ${main.width}x${main.height}", main.width >= dp(72) && main.height >= dp(72))
    assertTrue("$label: touch area", touch.width >= main.width + dp(24) && touch.height >= main.height + dp(24))
    assertTrue("$label: on screen", screen.contains(rect(touch)))
    assertTrue("$label: in the lower part: ${rect(main)}", rect(main).centerY() > root.height / 2)
    for ((name, r) in others()) assertFalse("$label: the button's touch area ${rect(touch)} on $name $r", Rect.intersects(rect(touch), r))

    val before = rect(touch)
    touch.performClick()
    awaitWrites()
    layout()
    picture("$label-saved")
    assertEquals("$label: it stays where it is", before, rect(touch))
    assertTrue("$label: undo", isUp(undo) && undo.height >= dp(48) && screen.contains(rect(undo)))
    assertFalse("$label: undo apart from the button", Rect.intersects(rect(undo), Rect(before).apply { inset(-dp(12), -dp(12)) }))
    for ((name, r) in others()) assertFalse("$label: undo ${rect(undo)} on $name $r", Rect.intersects(rect(undo), r))
  }

  @Test
  fun aWarningCardGoesAboveTheButtonWhichStays() = onEveryScreen { label ->
    val card = LayoutInflater.from(frame.context).inflate(R.layout.scar_hazard_alerter_card, frame, false)
    card.findViewById<TextView>(R.id.scar_alerter_text).text =
      MapButtonsController.alertText(frame.context, HazardAlert(zone.copy(approxM = 2000), 500.0, 9_000.0))
    // Bottom centre, where MapButtonsController puts it.
    val lp = whole.layoutParams.let {
      if (it is android.widget.RelativeLayout.LayoutParams) android.widget.RelativeLayout.LayoutParams(-2, -2).apply {
        addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL)
        addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
        bottomMargin = dp(92)
      } else androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(-2, -2).apply {
        startToStart = 0
        endToEnd = 0
        bottomToBottom = 0
        bottomMargin = root.resources.getDimensionPixelSize(R.dimen.nav_menu_height) + dp(16)
      }
    }
    val before = rect(touch)
    frame.addView(card, lp)
    card.visibility = View.VISIBLE
    button!!.setCard(card)
    layout()
    picture("$label-card")
    assertEquals(label, before, rect(touch))
    assertFalse("$label: card ${rect(card)} button ${rect(touch)}", Rect.intersects(rect(card), rect(touch)))
    assertTrue("$label: card on screen ${rect(card)}", rect(card).top >= 0)
  }

  /** The map draws the own car in the middle of the screen, above this room over the menu. */
  @Test
  fun theOwnCarIsAboveTheButtonInNavigation() {
    val split = listOf("split-wide" to "w400dp-h340dp-land")
    for ((name, size) in screens + split) for (offered in listOf(false, true)) for (lang in listOf("en", "es", "ar")) {
      clean()
      inZone(offered)
      if (name == "big-font") RuntimeEnvironment.setFontScale(2f)
      show(true, "$lang-${if (lang == "ar") "ldrtl" else "ldltr"}-$size-notnight-xhdpi")
      val label = "$name-$lang-${if (offered) "zone" else "road"}"
      val room = RadarHereButton.getRoomOverNavMenu(root.resources)
      val carBottom = root.height - root.resources.getDimensionPixelSize(R.dimen.nav_menu_height) - room
      // The car of the usual size, with its outline.
      val car = Rect(root.width / 2 - dp(32), carBottom - dp(64), root.width / 2 + dp(32), carBottom)
      assertFalse("$label: ${rect(main)} on the car $car", Rect.intersects(rect(main), car))
      touch.performClick()
      awaitWrites()
      layout()
      assertFalse("$label: saved, ${rect(main)} on the car $car", Rect.intersects(rect(main), car))
      assertTrue(label, isUp(undo))
      if (name != "split-wide") assertFalse("$label: undo ${rect(undo)} on the car $car", Rect.intersects(rect(undo), car))
      RuntimeEnvironment.setFontScale(1f)
      this.button!!.stop()
      awaitWrites()
      root.context.deleteDatabase("hazards.db")
    }
  }

  private fun marks(): Int {
    awaitWrites()
    val db = root.context.getDatabasePath("hazards.db")
    return android.database.sqlite.SQLiteDatabase.openDatabase(db.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { sql ->
      sql.rawQuery("SELECT COUNT(*) FROM hazards WHERE id LIKE '${RadarHere.MARK_PREFIX}%'", null).use { it.moveToFirst(); it.getInt(0) }
    }
  }

  @Test
  fun aDoubleTapSavesOneRadarAndNeverUndoesIt() {
    inZone()
    show(true, "en-w360dp-h780dp-port-xhdpi")
    assertEquals(root.resources.getString(R.string.scar_radar_here), main.text.toString())
    touch.performClick()
    // Changed and felt before anything is stored.
    assertEquals(root.resources.getString(R.string.scar_radar_here_saving), main.text.toString())
    assertEquals(HapticFeedbackConstants.CONFIRM, shadowOf(touch).lastHapticFeedbackPerformed())
    touch.performClick()
    undo.performClick() // wherever the second tap lands
    assertEquals(1, marks())
    assertEquals(root.resources.getString(R.string.scar_radar_here_saved), main.text.toString())

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHereButton.UNDO_DEAF_MS))
    undo.performClick()
    assertEquals("Undo works a moment later", 0, marks())
  }

  @Test
  fun awayFromAZoneThereIsNoButton() {
    inZone(offered = false)
    show(false, "en-w360dp-h780dp-port-xhdpi")
    assertFalse(isUp(whole))
    assertTrue("the version label has its corner", isUp(frame.findViewById(R.id.build_version)))
    inZone()
    button!!.stop()
    button!!.start()
    assertTrue("back in one it is there", isUp(whole))
    assertFalse("and the label is gone", isUp(frame.findViewById(R.id.build_version)))
  }

  @Test
  fun inNavigationASmallButtonIsThereOnAnyRoad() {
    for ((name, size) in screens) for (night in listOf(false, true)) for (lang in listOf("en", "es", "ar")) {
      clean()
      inZone(offered = false)
      if (name == "big-font") RuntimeEnvironment.setFontScale(1.3f)
      show(true, "$lang-${if (lang == "ar") "ldrtl" else "ldltr"}-$size-${if (night) "night" else "notnight"}-xhdpi")
      val label = "road-$name-${if (night) "night" else "day"}-$lang"
      picture(label)
      val screen = Rect(0, 0, root.width, root.height)
      assertTrue(label, isUp(whole) && !isUp(undo))
      assertEquals(label, root.resources.getString(R.string.scar_radar_here), main.text.toString())
      assertEquals(label, root.resources.getString(R.string.scar_radar_here_cd), touch.contentDescription)
      assertTrue("$label: one line: ${main.lineCount}", main.lineCount == 1)
      assertTrue("$label: size ${main.width}x${main.height}", main.width in dp(96)..dp(191) && main.height in dp(48)..dp(79))
      assertTrue("$label: on screen", screen.contains(rect(touch)))
      for ((other, r) in others()) assertFalse("$label: ${rect(touch)} on $other $r", Rect.intersects(rect(touch), r))
      // The search buttons that open beside it stay free too.
      for (id in listOf(R.id.search_fuel, R.id.search_parking, R.id.search_eat, R.id.search_food, R.id.search_atm)) {
        val r = rect(root.findViewById(id))
        assertFalse("$label: ${rect(main)} on ${root.resources.getResourceEntryName(id)} $r", Rect.intersects(rect(main), r))
      }

      val before = rect(main)
      touch.performClick()
      awaitWrites()
      layout()
      picture("$label-saved")
      assertEquals("$label: big to say so", root.resources.getString(R.string.scar_radar_here_saved), main.text.toString())
      assertTrue("$label: a second tap lands on it: $before ${rect(touch)}", rect(touch).contains(before))
      assertFalse("$label: and not on Undo", Rect.intersects(rect(undo), before))
      assertEquals(label, 1, marks())
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RadarHereButton.UNDO_DEAF_MS))
      undo.performClick()
      assertEquals("$label: undone", 0, marks())
      layout()
      assertEquals("$label: small again", before, rect(main))
      RuntimeEnvironment.setFontScale(1f)
      button!!.stop()
      awaitWrites()
      root.context.deleteDatabase("hazards.db")
    }
  }

  @Test
  fun inNavigationWithoutAFixItSavesNothing() {
    set("place", null)
    show(true, "en-w360dp-h780dp-port-xhdpi")
    assertTrue(isUp(whole))
    touch.performClick()
    awaitWrites()
    assertEquals(root.resources.getString(R.string.scar_radar_here_no_position), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    assertEquals(root.resources.getString(R.string.scar_radar_here), main.text.toString())
    assertFalse(isUp(undo))
  }

  @Test
  fun inNavigationItGrowsInAZoneAndIsOneButton() {
    inZone(offered = false)
    show(true, "en-w360dp-h780dp-port-xhdpi")
    val small = rect(main)
    inZone()
    button!!.stop()
    button!!.start()
    layout()
    assertEquals(dp(192), main.width)
    assertTrue(main.height >= dp(80) && small.height() < dp(80))
    assertEquals(1, (0 until frame.childCount).count { frame.getChildAt(it).id == R.id.scar_radar_here })
  }

  @Test
  fun theWarningSaysThatAZoneIsApproximate() {
    show(false, "en-w360dp-h780dp-port-xhdpi")
    fun text(h: Hazard) = MapButtonsController.alertText(frame.context, HazardAlert(h, 500.0, 9_000.0))
    assertEquals("Possible radar · approximate · next 9 km", text(zone.copy(approxM = 2000)))
    assertEquals("Possible radar · next 9 km", text(zone))
    assertTrue(frame.context.getString(R.string.hazard_legend_meaning_possible_radar).contains("approximate"))
  }
}

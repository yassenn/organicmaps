package app.scarpirates.trucks

import android.graphics.Bitmap
import android.graphics.Color
import app.organicmaps.sdk.routing.roadshield.RoadShield
import app.organicmaps.sdk.routing.roadshield.RoadShieldType
import app.organicmaps.sdk.widget.roadshield.DirectionBoardDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The signs drawn in code, looked at pixel by pixel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TruckSignsTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun isRed(c: Int) = Color.alpha(c) == 255 && Color.red(c) > 180 && Color.green(c) < 80
  private fun isWhite(c: Int) = Color.red(c) > 230 && Color.green(c) > 230 && Color.blue(c) > 230

  private fun sign(kind: LimitKind, value: Int): Bitmap = TruckSigns.bitmapOf(context, TruckLimit(kind, value), SIZE)

  @Test
  fun everyLimitWithASignIsARedRingOnWhite() {
    for (kind in LimitKind.entries.filter { TruckSigns.kindOf(it) != null }) {
      val sign = sign(kind, 350)
      assertEquals(kind.name, 0, sign.getPixel(1, 1))
      assertTrue(kind.name, isRed(sign.getPixel(SIZE / 2, SIZE * 9 / 100)))
      assertTrue(kind.name, isRed(sign.getPixel(SIZE * 9 / 100, SIZE / 2)))
      assertTrue(kind.name, isWhite(sign.getPixel(SIZE * 30 / 100, SIZE * 26 / 100)))
    }
  }

  @Test
  fun theNumberIsOnTheSign() {
    for (kind in LimitKind.entries.filter { TruckSigns.kindOf(it) != null })
      assertFalse(kind.name, sign(kind, 350).sameAs(sign(kind, 420)))
    assertFalse(sign(LimitKind.BAN, 0).sameAs(sign(LimitKind.BAN, 350)))
  }

  @Test
  fun aRoadThatIsJustUnsuitableGetsTheDangerSign() {
    assertNull(TruckSigns.kindOf(LimitKind.UNSUITABLE))
    val sign = sign(LimitKind.UNSUITABLE, 0)
    assertEquals(0, sign.getPixel(1, 1))
    assertTrue((0 until SIZE).any { isRed(sign.getPixel(it, SIZE * 3 / 4)) })
  }

  /** Only the native code makes them. */
  private fun shield(): RoadShield =
    RoadShield::class.java.getDeclaredConstructor(RoadShieldType::class.java, String::class.java, String::class.java)
      .apply { isAccessible = true }.newInstance(RoadShieldType.GenericBlue, "A-7", null)

  private fun board(exit: String, places: List<String>, isMotorway: Boolean, country: String): DirectionBoardDrawable =
    DirectionBoardDrawable(
      context, arrayOf(shield()), exit, places,
      DirectionBoardDrawable.Arrow.SLIGHT_RIGHT, isMotorway, country, BOARD_WIDTH,
    )

  private fun ground(board: DirectionBoardDrawable): Int {
    val bitmap = Bitmap.createBitmap(BOARD_WIDTH, board.intrinsicHeight, Bitmap.Config.ARGB_8888)
    board.setBounds(0, 0, BOARD_WIDTH, board.intrinsicHeight)
    board.draw(android.graphics.Canvas(bitmap))
    return bitmap.getPixel(BOARD_WIDTH / 2, board.intrinsicHeight - BOARD_WIDTH * 3 / 100)
  }

  @Test
  fun theBoardHasTheColoursOfItsRoadAndCountry() {
    val places = listOf("Algeciras")
    val blue = ground(board("112", places, true, "Spain_Andalusia_Cadiz"))
    assertTrue(Color.blue(blue) > 130 && Color.red(blue) < 60)
    val green = ground(board("112", places, true, "Morocco_Southern"))
    assertTrue(Color.green(green) > 90 && Color.red(green) < 60 && Color.blue(green) < 100)
    assertTrue(isWhite(ground(board("", places, false, "Spain_Andalusia_Cadiz"))))
  }

  @Test
  fun theBoardGrowsWithItsContentAndCopesWithNone() {
    val empty = board("", emptyList(), true, "Spain").intrinsicHeight
    val one = board("", listOf("Algeciras"), true, "Spain").intrinsicHeight
    val two = board("", listOf("Algeciras", "Jerez de la Frontera - Aeropuerto"), true, "Spain").intrinsicHeight
    assertTrue("$empty $one $two", empty in 1..<one && one < two)
    assertTrue(board("112B", listOf("Algeciras"), true, "Spain").intrinsicHeight > one)
    assertEquals(one, board("", listOf("", "Algeciras"), true, "Spain").intrinsicHeight)
  }

  private companion object {
    const val SIZE = 200
    const val BOARD_WIDTH = 400
  }
}

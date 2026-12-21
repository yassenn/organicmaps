package app.organicmaps.widget

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The speed box must be opaque in light and night themes, so the map scale cannot show through it. */
class FreeDriveSpeedBoxTest {
  private val res = File("src/main/res")

  private fun colour(folder: String, name: String): String {
    val xml = File(res, "$folder/scar_tokens.xml").readText()
    val match = Regex("""<color name="$name">(#[0-9A-Fa-f]+)</color>""").find(xml)
    return requireNotNull(match) { "$name missing in $folder" }.groupValues[1]
  }

  private fun alpha(colour: String): Int = if (colour.length == 9) colour.substring(1, 3).toInt(16) else 0xFF

  @Test
  fun speedBoxSurfaceIsOpaqueInBothThemes() {
    assertEquals(0xFF, alpha(colour("values", "scar_speed_box_surface")))
    assertEquals(0xFF, alpha(colour("values-night", "scar_speed_box_surface")))
  }

  @Test
  fun speedBoxUsesTheOpaqueBackground() {
    val layout = File(res, "layout/map_free_drive_speed.xml").readText()
    assertTrue(layout.contains("@drawable/bg_scar_speed_box"))
    val shape = File(res, "drawable/bg_scar_speed_box.xml").readText()
    assertTrue(shape.contains("@color/scar_speed_box_surface"))
  }
}

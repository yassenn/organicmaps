package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazardRegionsTest {
  @Test
  fun smallBoxStaysOneTile() {
    // Madrid area: well under the 2-degree endpoint cap.
    val tiles = HazardRegions.tileBoundingBox(40.30, -3.85, 40.60, -3.50)
    assertEquals(1, tiles.size)
    assertEquals(40.30, tiles[0][0], 1e-9)
    assertEquals(-3.85, tiles[0][1], 1e-9)
    assertEquals(40.60, tiles[0][2], 1e-9)
    assertEquals(-3.50, tiles[0][3], 1e-9)
  }

  @Test
  fun spainTilesStayUnderEndpointCap() {
    val tiles = HazardRegions.tileBoundingBox(HazardRegions.SPAIN)
    assertTrue("expected tiling for Spain, got ${tiles.size}", tiles.size > 1)
    tiles.forEach { tile ->
      val latSide = tile[2] - tile[0]
      val lonSide = tile[3] - tile[1]
      assertTrue("lat side $latSide > cap", latSide <= HazardRegions.MAX_TILE_SIDE_DEG + 1e-9)
      assertTrue("lon side $lonSide > cap", lonSide <= HazardRegions.MAX_TILE_SIDE_DEG + 1e-9)
    }
  }

  @Test
  fun tilesCoverTheWholeRegionWithoutGaps() {
    val tiles = HazardRegions.tileBoundingBox(HazardRegions.SPAIN)
    assertEquals(
      HazardRegions.SPAIN[0],
      tiles.minOf { it[0] },
      1e-9,
    )
    assertEquals(
      HazardRegions.SPAIN[3],
      tiles.maxOf { it[3] },
      1e-9,
    )
  }
}

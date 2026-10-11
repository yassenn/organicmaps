package app.scarpirates.hazards

/**
 * Sync regions and the bbox tiler. `GET /hazards/region` rejects any side
 * larger than 2.0 degrees (API.md v2), so bigger regions are tiled.
 */
object HazardRegions {
  /** Spain (mainland + islands), matching the bundled snapshot's header bbox. */
  val SPAIN = doubleArrayOf(27.5, -18.5, 44.5, 4.5)

  /** Max side accepted by `GET /hazards/region`. */
  const val MAX_TILE_SIDE_DEG = 2.0

  /**
   * Splits `[minLat, minLon, maxLat, maxLon]` into tiles of at most
   * [maxSideDeg] degrees per side, row-major from the south-west corner.
   * Each tile is `[minLat, minLon, maxLat, maxLon]`.
   */
  fun tileBoundingBox(
    minLat: Double,
    minLon: Double,
    maxLat: Double,
    maxLon: Double,
    maxSideDeg: Double = MAX_TILE_SIDE_DEG,
  ): List<DoubleArray> {
    require(maxSideDeg > 0)
    val latSpan = maxLat - minLat
    val lonSpan = maxLon - minLon
    require(latSpan >= 0 && lonSpan >= 0) { "bbox must be min..max" }
    val latTiles = if (latSpan == 0.0) 1 else ceilDiv(latSpan, maxSideDeg)
    val lonTiles = if (lonSpan == 0.0) 1 else ceilDiv(lonSpan, maxSideDeg)
    val latStep = latSpan / latTiles
    val lonStep = lonSpan / lonTiles
    val tiles = ArrayList<DoubleArray>(latTiles * lonTiles)
    for (i in 0 until latTiles) {
      for (j in 0 until lonTiles) {
        tiles.add(
          doubleArrayOf(
            minLat + i * latStep,
            minLon + j * lonStep,
            minLat + (i + 1) * latStep,
            minLon + (j + 1) * lonStep,
          ),
        )
      }
    }
    return tiles
  }

  /** Convenience overload taking `[minLat, minLon, maxLat, maxLon]`. */
  fun tileBoundingBox(bbox: DoubleArray, maxSideDeg: Double = MAX_TILE_SIDE_DEG): List<DoubleArray> =
    tileBoundingBox(bbox[0], bbox[1], bbox[2], bbox[3], maxSideDeg)

  private fun ceilDiv(span: Double, side: Double): Int = Math.ceil(span / side).toInt()
}

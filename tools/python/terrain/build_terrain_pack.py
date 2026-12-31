#!/usr/bin/env python3
"""Builds the ground heights file of the 3D map (terrain.sctr) from open elevation tiles.

Source: the "Terrain Tiles" open data set on AWS (Terrarium PNG tiles in the Web Mercator tiling), see
https://registry.opendata.aws/terrain-tiles/ for its sources and their attribution. With --copernicus the detailed area
is made from Copernicus DEM GLO-30 (https://registry.opendata.aws/copernicus-dem/), which is newer and more exact; that
needs rasterio. Its licence allows commercial use with the notice that is in data/copyright.html.

The file of the app, about 10 minutes the first time and 50 MB:
  build_terrain_pack.py --copernicus --bbox=-18.2,21,4.5,43.9 --borders data/borders \\
    --regions Spain,Morocco,Gibraltar,Andorra --cache <folder> --output terrain.sctr

File layout, little endian (the reader is libs/drape_frontend/terrain/terrain_pack.cpp):
  char[4] "SCTR", u32 version (1), f32 metres in one height unit, u32 tile side in samples (256), u32 level count,
  then for every level, finest first: u32 zoom, u32 tile count, tile count x {u32 x, u32 y, u64 offset in the file,
  u32 size} sorted by (y, x), then the tiles. A tile of size 0 is all sea. Where a level has no tile, the reader takes
  the next coarser level, so the finest level may cover only some countries.
A tile is zlib(low bytes, then high bytes) of the zigzag residuals of the plane predictor left + up - upleft over the
heights in units, row by row, heights below the sea level being 0.
"""
import argparse
import collections
import concurrent.futures
import io
import math
import os
import struct
import sys
import threading
import time
import urllib.request
import zlib

import numpy as np
from PIL import Image

try:
  import rasterio
except ImportError:
  rasterio = None  # Only for --copernicus.

SOURCE = 'https://elevation-tiles-prod.s3.amazonaws.com/terrarium/{z}/{x}/{y}.png'
TILE = 256


def lon_to_x(lon, zoom):
  return (lon + 180.0) / 360.0 * (1 << zoom)


def lat_to_y(lat, zoom):
  return (1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * (1 << zoom)


def fetch(cache_dir, zoom, x, y):
  path = os.path.join(cache_dir, str(zoom), str(x), '%d.png' % y)
  if not os.path.exists(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    for attempt in range(5):
      try:
        data = urllib.request.urlopen(SOURCE.format(z=zoom, x=x, y=y), timeout=60).read()
        break
      except Exception as e:  # pylint: disable=broad-except
        if attempt == 4:
          raise RuntimeError('No tile %d/%d/%d: %s' % (zoom, x, y, e))
    with open(path + '.part', 'wb') as f:
      f.write(data)
    os.replace(path + '.part', path)
  rgb = np.asarray(Image.open(path).convert('RGB')).astype(np.float64)
  if rgb.shape != (TILE, TILE, 3):
    raise RuntimeError('Unexpected tile size %s in %s' % (rgb.shape, path))
  return rgb[:, :, 0] * 256.0 + rgb[:, :, 1] + rgb[:, :, 2] / 256.0 - 32768.0


class Copernicus:
  """Heights of Copernicus DEM GLO-30, from its overviews with pixels of 2 seconds: about 60 metres."""
  URL = '/vsicurl/https://copernicus-dem-30m.s3.eu-central-1.amazonaws.com/{0}/{0}.tif'
  SIDE = 1800
  # The middle of the first pixel: the ones of a second have theirs on the edge of the degree, two make one here.
  FIRST = 0.25

  def __init__(self, cache_dir):
    self.cache_dir = os.path.join(cache_dir, 'copernicus')
    os.makedirs(self.cache_dir, exist_ok=True)
    self.squares = collections.OrderedDict()
    self.lock = threading.Lock()
    self.locks = collections.defaultdict(threading.Lock)

  def load(self, lon, lat):
    """The square of a degree with this south west corner, in decimetres from its north west corner. None: all sea."""
    path = os.path.join(self.cache_dir, '%d_%d.npy' % (lon, lat))
    if not os.path.exists(path):
      name = 'Copernicus_DSM_COG_10_%s%02d_00_%s%03d_00_DEM' % ('S' if lat < 0 else 'N', abs(lat),
                                                               'W' if lon < 0 else 'E', abs(lon))
      for attempt in range(5):
        try:
          with rasterio.Env(GDAL_HTTP_MAX_RETRY=5, GDAL_HTTP_RETRY_DELAY=2), rasterio.open(self.URL.format(name)) as source:
            metres = source.read(1, out_shape=(self.SIDE, self.SIDE), resampling=rasterio.enums.Resampling.average)
          square = np.clip(np.round(np.nan_to_num(metres) * 10.0), 0, 65535).astype(np.uint16)
          break
        except rasterio.errors.RasterioIOError as e:
          # There are no files for the squares without land. Nor for Armenia and Azerbaijan: not for a bbox with them.
          if '404' in str(e):
            square = np.zeros((0, 0), np.uint16)
            break
          if attempt == 4:
            raise
          time.sleep(1 << attempt)
      np.save(path + '.part.npy', square)
      os.replace(path + '.part.npy', path)
    square = np.load(path)
    return square if square.size else None

  def get(self, lon, lat):
    key = (lon, lat)
    with self.lock:
      lock = self.locks[key]
    with lock:
      with self.lock:
        if key in self.squares:
          self.squares.move_to_end(key)
          return self.squares[key]
      square = self.load(lon, lat)
      with self.lock:
        self.squares[key] = square
        if len(self.squares) > 400:
          self.squares.popitem(last=False)
      return square

  def tile(self, zoom, x, y):
    """Metres of the samples of a tile, each the mean of 2 x 2 points."""
    points = (np.arange(2 * TILE) + 0.5) / (2 * TILE)
    columns = np.array([x_to_lon(x + p, zoom) for p in points]) * self.SIDE - self.FIRST
    rows = -np.array([y_to_lat(y + p, zoom) for p in points]) * self.SIDE - self.FIRST
    left, top = int(math.floor(columns[0])), int(math.floor(rows[0]))
    pixels = np.zeros((int(math.floor(rows[-1])) + 2 - top, int(math.floor(columns[-1])) + 2 - left))
    for north in range(top // self.SIDE, (top + pixels.shape[0] - 1) // self.SIDE + 1):
      for west in range(left // self.SIDE, (left + pixels.shape[1] - 1) // self.SIDE + 1):
        square = self.get(west, -north - 1)
        if square is None:
          continue
        r0, c0 = north * self.SIDE - top, west * self.SIDE - left
        r1, c1 = max(r0, 0), max(c0, 0)
        part = square[r1 - r0:pixels.shape[0] - r0, c1 - c0:pixels.shape[1] - c0]
        pixels[r1:r1 + part.shape[0], c1:c1 + part.shape[1]] = part
    r, c = np.floor(rows).astype(int), np.floor(columns).astype(int)
    fr, fc = (rows - r)[:, None], columns - c
    r, c = (r - top)[:, None], c - left
    metres = ((pixels[r, c] * (1.0 - fc) + pixels[r, c + 1] * fc) * (1.0 - fr) +
              (pixels[r + 1, c] * (1.0 - fc) + pixels[r + 1, c + 1] * fc) * fr)
    return halve(metres) / 10.0


def encode(units):
  v = units.astype(np.int32)
  r = v.copy()
  r[1:, 1:] = v[1:, 1:] - (v[:-1, 1:] + v[1:, :-1] - v[:-1, :-1])
  r[0, 1:] = v[0, 1:] - v[0, :-1]
  r[1:, 0] = v[1:, 0] - v[:-1, 0]
  zz = ((r << 1) ^ (r >> 31)).astype(np.uint32)
  if zz.max() > 0xFFFF:
    raise RuntimeError('A residual does not fit 16 bits')
  return zlib.compress((zz & 0xFF).astype(np.uint8).tobytes() + (zz >> 8).astype(np.uint8).tobytes(), 9)


def read_polygons(borders_dir, prefixes):
  """Outer rings of the .poly files whose name starts with one of |prefixes|, as arrays of (lon, lat)."""
  rings = []
  for name in sorted(os.listdir(borders_dir)):
    if not name.endswith('.poly') or not any(name.startswith(p) for p in prefixes):
      continue
    ring = None
    with open(os.path.join(borders_dir, name)) as f:
      for line in f.read().splitlines()[1:]:
        parts = line.split()
        if len(parts) == 1:
          if parts[0] == 'END':
            if ring:
              rings.append(np.array(ring))
            ring = None
          else:
            # Holes ("!n") are kept as area too: a tile of ground too many costs little.
            ring = []
        elif len(parts) == 2 and ring is not None:
          ring.append((float(parts[0]), float(parts[1])))
  return rings


def inside_any(rings, lon, lat):
  for ring in rings:
    x, y = ring[:, 0], ring[:, 1]
    if lon < x.min() or lon > x.max() or lat < y.min() or lat > y.max():
      continue
    x2, y2 = np.roll(x, -1), np.roll(y, -1)
    crosses = ((y > lat) != (y2 > lat)) & (lon < (x2 - x) * (lat - y) / (y2 - y + 1e-300) + x)
    if np.count_nonzero(crosses) % 2 == 1:
      return True
  return False


def x_to_lon(x, zoom):
  return x / (1 << zoom) * 360.0 - 180.0


def y_to_lat(y, zoom):
  return math.degrees(math.atan(math.sinh(math.pi * (1.0 - 2.0 * y / (1 << zoom)))))


def tile_is_wanted(rings, zoom, x, y):
  """Any of 5 x 5 points of the tile is inside, or a vertex of a ring is in the tile."""
  for i in range(5):
    for j in range(5):
      if inside_any(rings, x_to_lon(x + i / 4.0, zoom), y_to_lat(y + j / 4.0, zoom)):
        return True
  lon0, lon1 = x_to_lon(x, zoom), x_to_lon(x + 1, zoom)
  lat1, lat0 = y_to_lat(y, zoom), y_to_lat(y + 1, zoom)
  for ring in rings:
    if np.any((ring[:, 0] >= lon0) & (ring[:, 0] <= lon1) & (ring[:, 1] >= lat0) & (ring[:, 1] <= lat1)):
      return True
  return False


def to_units(metres, quantum):
  return np.clip(np.round(np.maximum(metres, 0.0) / quantum), 0, 32767).astype(np.int32)


def halve(mosaic):
  h, w = mosaic.shape
  return mosaic.reshape(h // 2, 2, w // 2, 2).mean(axis=(1, 3))


def main():
  parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
  parser.add_argument('--bbox', required=True, help='min lon,min lat,max lon,max lat of the detailed area')
  parser.add_argument('--zoom', type=int, default=10, help='zoom of the finest level')
  parser.add_argument('--borders', help='folder with .poly files (data/borders): the finest level covers only them')
  parser.add_argument('--regions', default='', help='comma separated starts of the .poly names, with --borders')
  parser.add_argument('--skip-regions', default='', help='comma separated starts of the .poly names to leave out')
  parser.add_argument('--levels', type=int, default=3, help='levels of the detailed area, each 4 times coarser')
  parser.add_argument('--world-zooms', default='4,2', help='zooms of the levels for the whole world, finest first')
  parser.add_argument('--quantum', type=float, default=2.0, help='metres in one height unit')
  parser.add_argument('--cache', required=True, help='folder for the downloaded tiles')
  parser.add_argument('--copernicus', action='store_true', help='the detailed area from Copernicus DEM GLO-30')
  parser.add_argument('--threads', type=int, default=16)
  parser.add_argument('--output', required=True)
  args = parser.parse_args()

  min_lon, min_lat, max_lon, max_lat = [float(v) for v in args.bbox.split(',')]
  zoom = args.zoom
  # Whole tiles of the coarsest detailed level, so every level covers the same rect.
  step = 1 << (2 * (args.levels - 1))
  x0 = int(math.floor(lon_to_x(min_lon, zoom))) // step * step
  y0 = int(math.floor(lat_to_y(max_lat, zoom))) // step * step
  x1 = (int(math.floor(lon_to_x(max_lon, zoom))) // step + 1) * step
  y1 = (int(math.floor(lat_to_y(min_lat, zoom))) // step + 1) * step
  print('Finest level: zoom %d, tiles x %d..%d, y %d..%d (%d)' % (zoom, x0, x1 - 1, y0, y1 - 1,
                                                                  (x1 - x0) * (y1 - y0)), flush=True)

  rings = None
  if args.borders:
    skip = [p for p in args.skip_regions.split(',') if p]
    rings = read_polygons(args.borders, [p for p in args.regions.split(',') if p])
    if skip:
      skipped = read_polygons(args.borders, skip)
      rings = [r for r in rings if not any(r.shape == s.shape and np.array_equal(r, s) for s in skipped)]
    print('%d border rings' % len(rings), flush=True)

  if args.copernicus and rasterio is None:
    parser.error('--copernicus needs rasterio')
  if args.copernicus:
    read_tile = Copernicus(args.cache).tile
  else:
    read_tile = lambda z, x, y: fetch(args.cache, z, x, y)

  levels = []  # (zoom, {(x, y): bytes})

  def add_level(level_zoom, tiles):
    levels.append((level_zoom, tiles))
    print('Zoom %d: %d tiles (%d of sea), %.1f MB' % (level_zoom, len(tiles),
                                                     sum(1 for t in tiles.values() if not t),
                                                     sum(len(t) for t in tiles.values()) / 1e6), flush=True)

  with concurrent.futures.ThreadPoolExecutor(args.threads) as pool:
    # Rows of |step| tiles keep the memory small: the coarser levels are made of whole blocks.
    coarse = [dict() for _ in range(args.levels)]
    for by in range(y0, y1, step):
      keys = [(x, y) for y in range(by, by + step) for x in range(x0, x1)]
      metres = dict(zip(keys, pool.map(lambda k: read_tile(zoom, k[0], k[1]), keys)))
      mosaic = np.zeros((step * TILE, (x1 - x0) * TILE))
      for (x, y), m in metres.items():
        mosaic[(y - by) * TILE:(y - by + 1) * TILE, (x - x0) * TILE:(x - x0 + 1) * TILE] = np.maximum(m, 0.0)
      for level in range(args.levels):
        shift = 2 * level
        rows = mosaic.shape[0] // TILE
        cols = mosaic.shape[1] // TILE
        for r in range(rows):
          for c in range(cols):
            key = ((x0 >> shift) + c, (by >> shift) + r)
            if level == 0 and rings is not None and not tile_is_wanted(rings, zoom, key[0], key[1]):
              continue
            units = to_units(mosaic[r * TILE:(r + 1) * TILE, c * TILE:(c + 1) * TILE], args.quantum)
            coarse[level][key] = encode(units) if units.any() else b''
        if level + 1 < args.levels:
          mosaic = halve(halve(mosaic))
      print('Rows up to %d of %d done' % (by + step - y0, y1 - y0), flush=True)
    for level in range(args.levels):
      shift = 2 * level
      add_level(zoom - shift, coarse[level])

    for world_zoom in [int(z) for z in args.world_zooms.split(',') if z]:
      n = 1 << world_zoom
      keys = [(x, y) for y in range(n) for x in range(n)]
      tiles = {}
      for key, m in zip(keys, pool.map(lambda k, z=world_zoom: fetch(args.cache, z, k[0], k[1]), keys)):
        units = to_units(m, args.quantum)
        tiles[key] = encode(units) if units.any() else b''
      add_level(world_zoom, tiles)

  header = struct.pack('<4sIfII', b'SCTR', 1, args.quantum, TILE, len(levels))
  index_size = sum(8 + 20 * len(tiles) for _, tiles in levels)
  offset = len(header) + index_size
  index = io.BytesIO()
  blobs = []
  for level_zoom, tiles in levels:
    index.write(struct.pack('<II', level_zoom, len(tiles)))
    for (x, y) in sorted(tiles, key=lambda k: (k[1], k[0])):
      index.write(struct.pack('<IIQI', x, y, offset, len(tiles[(x, y)])))
      offset += len(tiles[(x, y)])
      blobs.append(tiles[(x, y)])
  assert index.tell() == index_size
  with open(args.output, 'wb') as f:
    f.write(header)
    f.write(index.getvalue())
    for blob in blobs:
      f.write(blob)
  print('%s: %.1f MB' % (args.output, offset / 1e6))


if __name__ == '__main__':
  sys.exit(main())

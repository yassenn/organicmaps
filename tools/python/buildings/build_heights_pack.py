#!/usr/bin/env python3
"""Makes the optional file of estimated numbers of storeys, for the buildings whose height the maps do not know.

The source is GlobalBuildingAtlas LoD1 (https://github.com/zhu-xlab/GlobalBuildingAtlas), in the Parquet form of
https://source.coop/tge-labs/globalbuildingatlas-lod1. Its licence is CC BY-NC 4.0: NO COMMERCIAL USE. So the file
is for a private build only, never for a public release and never in this repository. Needs pyarrow, shapely 2, numpy.

  build_heights_pack.py --out building_heights.sctr data/borders/Morocco_*.poly

The heights come from satellite images and are rough: see to_storeys. landmarks.csv corrects single ones.

Layout, little endian: header and index as in build_buildings_pack.py, with "SCBH" at the beginning. A cell is divided
into 32 x 32 squares, in rows from its top left corner. For each square:
  varint number of buildings; for each one five bytes: x and y of the centre of its bounding box from the top left corner
  of the square in 1/4096 of the cell, half of the width and of the height of the box in 1/2048, number of storeys
The boxes are cut to 1/8 of the cell, about 130 metres.
"""

import argparse
import csv
import math
import os
import zlib
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor

import numpy as np
import pyarrow.fs as pafs
import pyarrow.parquet as pq
import shapely

from build_buildings_pack import EARTH_LENGTH_M, UNITS, ZOOM, read_borders, varint, write

FOLDER = 'us-west-2.opendata.source.coop/tge-labs/globalbuildingatlas-lod1'
DEGREES = 5  # In a file.
SQUARES = 32
MIN_AREA_M2 = 30.0  # Of the bounding box. The app takes all smaller ones for sheds.
MAX_STOREYS = 60
MAX_HALF_SIZE = UNITS // 16


def to_storeys(metres):
    """The most usual number of storeys of the buildings with such an estimate.

    From 3946 buildings in Morocco with known storeys (OpenStreetMap): low ones are estimated too high, high ones too
    low, and nearly all with 3 to 7 metres have two.
    """
    storeys = np.digitize(metres, [2.5, 7.5, 10.5, 13.0, 18.0]) + 1
    return np.where(metres < 18.0, storeys, np.clip(np.rint(metres / 3.0), 6, MAX_STOREYS)).astype(np.int64)


def download(borders):
    """Rows of the buildings with the centre inside the borders: x, y and half sizes in units, storeys."""
    s3 = pafs.S3FileSystem(anonymous=True, region='us-west-2')
    shapely.prepare(borders)

    def name(lon, lat):
        return f"{'w' if lon < 0 else 'e'}{abs(lon):03}_{'s' if lat < 0 else 'n'}{abs(lat):02}"

    def find_groups(place):
        lon, lat = place
        path = f'{FOLDER}/{name(lon, lat + DEGREES)}_{name(lon + DEGREES, lat)}.parquet'
        if s3.get_file_info(path).type == pafs.FileType.NotFound:
            return []
        meta = pq.ParquetFile(path, filesystem=s3).metadata
        columns = {meta.row_group(0).column(i).path_in_schema: i for i in range(meta.num_columns)}
        groups = []
        for group in range(meta.num_row_groups):
            stats = [meta.row_group(group).column(columns[f'bbox.{c}']).statistics
                     for c in ('xmin', 'ymin', 'xmax', 'ymax')]
            if borders.intersects(shapely.box(stats[0].min, stats[1].min, stats[2].max, stats[3].max)):
                groups.append((path, group))
        return groups

    def read(place):
        path, group = place
        table = pq.ParquetFile(path, filesystem=s3).read_row_group(group, columns=['height', 'bbox'])
        box = table.column('bbox').combine_chunks()
        x0, y0, x1, y1 = (np.array(box.field(c)) for c in ('xmin', 'ymin', 'xmax', 'ymax'))
        height = table.column('height').to_numpy()
        lon, lat = (x0 + x1) / 2.0, (y0 + y1) / 2.0
        degree = EARTH_LENGTH_M / 360.0
        area = (x1 - x0) * (y1 - y0) * degree**2 * np.cos(np.radians(lat))
        keep = (height > 0.0) & (area >= MIN_AREA_M2) & shapely.contains_xy(borders, lon, lat)
        return to_rows(x0[keep], y0[keep], x1[keep], y1[keep], to_storeys(height[keep]))

    west, south, east, north = (math.floor(v / DEGREES) * DEGREES for v in borders.bounds)
    files = [(lon, lat) for lon in range(west, east + 1, DEGREES) for lat in range(south, north + 1, DEGREES)
             if borders.intersects(shapely.box(lon, lat, lon + DEGREES, lat + DEGREES))]
    with ThreadPoolExecutor(16) as pool:
        groups = sum(pool.map(find_groups, files), [])
        return np.concatenate(list(pool.map(read, groups)))


def project(lon, lat):
    world = float(UNITS << ZOOM)
    return (lon / 360.0 + 0.5) * world, (0.5 - np.arcsinh(np.tan(np.radians(lat))) / (2.0 * math.pi)) * world


def to_rows(x0, y0, x1, y1, storeys):
    """The boxes in degrees as rows: centre and half sizes in units, storeys."""
    lon, lat = (x0 + x1) / 2.0, (y0 + y1) / 2.0
    world = float(UNITS << ZOOM)
    half_x = (x1 - x0) / 720.0 * world
    half_y = (y1 - y0) / 720.0 * world / np.cos(np.radians(lat))
    halves = np.minimum(np.rint(np.column_stack((half_x, half_y))), MAX_HALF_SIZE).astype(np.int64)
    x, y = project(lon, lat)
    return np.column_stack((x.astype(np.int64), y.astype(np.int64), halves, storeys))


def add_landmarks(buildings):
    """Puts the buildings of landmarks.csv in the place of the estimates there."""
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'landmarks.csv'), encoding='utf-8') as f:
        landmarks = list(csv.DictReader(line for line in f if not line.startswith('#')))
    for landmark in landmarks:
        lat = float(landmark['lat'])
        x, y = project(float(landmark['lon']), lat)
        radius = float(landmark['radius_m']) / (EARTH_LENGTH_M * math.cos(math.radians(lat)) / (UNITS << ZOOM))
        around = np.hypot(buildings[:, 0] - x, buildings[:, 1] - y) <= radius
        print(landmark['name'], 'replaces', np.count_nonzero(around), 'estimates')
        half = min(round(radius), MAX_HALF_SIZE)
        row = np.array([[int(x), int(y), half, half, int(landmark['storeys'])]])
        buildings = np.concatenate((buildings[~around], row))
    return buildings


def encode(buildings):
    """buildings: the same rows, x and y in the cell"""
    side = UNITS // SQUARES
    squares = [[] for _ in range(SQUARES * SQUARES)]
    for x, y, half_x, half_y, storeys in sorted(buildings.tolist()):
        squares[y // side * SQUARES + x // side].append((x % side, y % side, half_x // 2, half_y // 2, storeys))
    data = bytearray()
    for square in squares:
        varint(len(square), data)
        for building in square:
            data.extend(building)
    return zlib.compress(bytes(data), 9)


def write_buildings(buildings, name, note=b''):
    storeys, counts = np.unique(np.minimum(buildings[:, 4], 10), return_counts=True)
    print(len(buildings), 'buildings, by storeys (the last one: and more):', dict(zip(storeys.tolist(), counts.tolist())))

    order = np.lexsort((buildings[:, 0] // UNITS, buildings[:, 1] // UNITS))
    buildings = buildings[order]
    cells = buildings[:, :2] // UNITS
    begins = np.flatnonzero(np.any(np.diff(cells, axis=0, prepend=-1) != 0, axis=1))
    keys = [(int(y), int(x)) for x, y in cells[begins]]
    buildings[:, :2] %= UNITS
    with ProcessPoolExecutor() as pool:
        encoded = dict(zip(keys, pool.map(encode, np.split(buildings, begins[1:]), chunksize=200)))
    print(len(encoded), 'cells')
    write(encoded, name, b'SCBH', note)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--out', required=True)
    parser.add_argument('borders', nargs='+', help='.poly files')
    args = parser.parse_args()

    write_buildings(add_landmarks(download(read_borders(args.borders))), args.out)


if __name__ == '__main__':
    main()

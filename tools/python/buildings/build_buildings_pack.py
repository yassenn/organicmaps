#!/usr/bin/env python3
"""Makes the file of building outlines that fill the blocks where the maps have no buildings.

The source is the buildings theme of Overture Maps (https://docs.overturemaps.org/guides/buildings, ODbL), read
right from its public bucket: outlines traced from aerial imagery. Those that come from OpenStreetMap are left out,
the maps have them already. Courtyards are filled. Needs pyarrow, shapely 2 and numpy.

  build_buildings_pack.py --release 2026-12-16.0 --out buildings.sctr data/borders/Morocco_*.poly

Layout, little endian:
  "SCBL", u32 version, u32 zoom, u32 number of cells
  cells sorted by (y, x): u32 x, u32 y, u32 offset, u32 size   offset from the beginning of the file
  the outlines of each cell, compressed with zlib
A cell is a tile of the Web Mercator tiling of that zoom. It holds the outlines whose centre is inside, one after
another. All numbers are varints, those that may be negative in the zigzag form:
  number of points; first point, relative to the first one of the outline before (0, 0 at the beginning);
  every other point relative to the previous one.
The coordinates are in 1/4096 of the cell from its top left corner, y goes down. The points go around the outline,
the last one is not the first one again.
"""

import argparse
import math
import struct
import zlib
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor

import numpy as np
import pyarrow as pa
import pyarrow.fs as pafs
import pyarrow.parquet as pq
import shapely

VERSION = 1
ZOOM = 15
UNITS = 4096
MIN_AREA_M2 = 15.0
TOLERANCE_M = 0.6
MAX_POINTS = 64
EARTH_LENGTH_M = 40075016.7


def read_borders(files):
    polygons = []
    for name in files:
        points = []
        with open(name) as f:
            for line in f:
                words = line.split()
                if len(words) == 2:
                    try:
                        points.append((float(words[0]), float(words[1])))
                        continue
                    except ValueError:
                        pass
                if line.strip() == 'END' and points:
                    polygons.append(shapely.Polygon(points).buffer(0))
                    points = []
    return shapely.union_all(polygons)


def read_overture(release, borders, columns, convert):
    """What |convert| makes of each part of the buildings, a table of |columns| and an array of who is inside."""
    s3 = pafs.S3FileSystem(anonymous=True, region='us-west-2')
    folder = f'overturemaps-us-west-2/release/{release}/theme=buildings/type=building/'
    box = ['bbox.xmin', 'bbox.ymin', 'bbox.xmax', 'bbox.ymax']
    shapely.prepare(borders)

    def find_groups(path):
        meta = pq.ParquetFile(path, filesystem=s3).metadata
        indexes = {meta.row_group(0).column(i).path_in_schema: i for i in range(meta.num_columns)}
        for group in range(meta.num_row_groups):
            stats = [meta.row_group(group).column(indexes[c]).statistics for c in box]
            if borders.intersects(shapely.box(stats[0].min, stats[1].min, stats[2].max, stats[3].max)):
                yield path, group

    def read(place):
        path, group = place
        table = pq.ParquetFile(path, filesystem=s3).read_row_group(group, columns=[*columns, 'bbox'])
        bbox = table.column('bbox').combine_chunks()
        return convert(table, shapely.contains_xy(borders, np.array(bbox.field('xmin')), np.array(bbox.field('ymin'))))

    paths = [f.path for f in s3.get_file_info(pafs.FileSelector(folder))]
    with ThreadPoolExecutor(32) as pool:
        places = sum(pool.map(lambda p: list(find_groups(p)), paths), [])
    with ThreadPoolExecutor(12) as pool:
        return list(pool.map(read, places))


def download(release, borders):
    """Outlines as WKB of those that are not from OpenStreetMap and begin inside the borders."""
    def convert(table, inside):
        other = np.array([s[0]['dataset'] != 'OpenStreetMap' for s in table.column('sources').to_pylist()], dtype=bool)
        return table.select(['geometry']).filter(pa.array(inside & other))

    return pa.concat_tables(read_overture(release, borders, ['geometry', 'sources'], convert)).column('geometry').to_pylist()


def to_cells(wkbs):
    """{(y, x): [outline as an array of points in units]}"""
    polygons = shapely.get_parts(shapely.from_wkb(wkbs))
    polygons = shapely.polygons(shapely.get_exterior_ring(polygons))
    world = float(UNITS << ZOOM)

    def project(points):
        lat = np.radians(points[:, 1])
        return np.column_stack(((points[:, 0] / 360.0 + 0.5) * world,
                                (0.5 - np.arcsinh(np.tan(lat)) / (2.0 * math.pi)) * world))

    cos_lat = np.cos(np.radians(shapely.get_y(shapely.centroid(polygons))))
    metres = EARTH_LENGTH_M * cos_lat / world  # In a unit.
    polygons = shapely.transform(polygons, project)
    polygons = shapely.simplify(polygons, TOLERANCE_M / metres)
    keep = shapely.is_valid(polygons) & (shapely.area(polygons) * metres**2 >= MIN_AREA_M2)
    cells = {}
    for polygon in polygons[keep]:
        points = np.rint(shapely.get_coordinates(polygon)).astype(np.int64)
        points = points[np.any(points != np.roll(points, 1, axis=0), axis=1)]
        if not 3 <= len(points) <= MAX_POINTS or not shapely.is_valid(shapely.Polygon(points)):
            continue
        # The same as the app: the middle of the bounding box.
        x, y = (points.min(axis=0) + points.max(axis=0)) // 2 // UNITS
        cells.setdefault((int(y), int(x)), []).append(points - (x * UNITS, y * UNITS))
    return cells


def varint(value, out):
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)


def zigzag(value, out):
    varint(value * 2 if value >= 0 else -value * 2 - 1, out)


def encode(outlines):
    # Rows of about 60 m, along each of them: near ones follow each other.
    outlines.sort(key=lambda p: (int(p[0][1]) // 256, int(p[0][0])))
    data = bytearray()
    before = (0, 0)
    for points in outlines:
        points = points.tolist()
        varint(len(points), data)
        previous = before
        for point in points:
            zigzag(point[0] - previous[0], data)
            zigzag(point[1] - previous[1], data)
            previous = point
        before = points[0]
    return zlib.compress(bytes(data), 9)


def write(cells, name, magic, note=b''):
    keys = sorted(cells)
    offset = 16 + 16 * len(keys)
    with open(name, 'wb') as out:
        out.write(magic + struct.pack('<III', VERSION, ZOOM, len(keys)))
        for y, x in keys:
            out.write(struct.pack('<IIII', x, y, offset, len(cells[y, x])))
            offset += len(cells[y, x])
        for key in keys:
            out.write(cells[key])
        out.write(note)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--release', required=True, help='of Overture Maps')
    parser.add_argument('--out', required=True)
    parser.add_argument('borders', nargs='+', help='.poly files')
    args = parser.parse_args()

    wkbs = download(args.release, read_borders(args.borders))
    print(len(wkbs), 'outlines in the source')
    cells = {}
    chunk = 50000
    with ProcessPoolExecutor() as pool:
        for part in pool.map(to_cells, [wkbs[i:i + chunk] for i in range(0, len(wkbs), chunk)]):
            for key, outlines in part.items():
                cells.setdefault(key, []).extend(outlines)
        print(sum(map(len, cells.values())), 'outlines kept in', len(cells), 'cells')
        encoded = dict(zip(cells, pool.map(encode, cells.values(), chunksize=200)))
    write(encoded, args.out, b'SCBL')


if __name__ == '__main__':
    main()

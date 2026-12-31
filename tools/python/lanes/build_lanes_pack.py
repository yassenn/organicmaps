#!/usr/bin/env python3
"""Makes road_lanes.sctr: the numbers of lanes that OpenStreetMap knows, for every map in the app.

  build_lanes_pack.py --ways ways.opl --nodes nodes.opl --out road_lanes.sctr [data/borders/Spain_*.poly ...]

The inputs are the roads with lanes, and their nodes, in osmium's OPL format; collect.sh makes them. With borders, only
the lanes inside are kept. Nothing is guessed: a road without the tags isn't in the file. Data: OpenStreetMap, ODbL.

The maps don't know the ids of OpenStreetMap, so the app finds a road by its place, direction and class. That is why the
file holds points on the roads: one in the middle of a short road, one about every 200 metres on a long one.

Layout, little endian: header and index as in tools/python/buildings/build_buildings_pack.py, with "SCLN" at the
beginning and zoom 11. A cell has 16384 units and is divided into 64 rows of 256 units. For each row:
  varint number of points; for each one, sorted by x: varint x minus the x before, and seven bytes:
  y from the top of the row; direction of the road in 1/256 of the circle, from east to south;
  class, see CLASSES; total number of lanes, forward, backward, both ways; 255 when it is not tagged
Every field has its own column in the row, which compresses better.
"""

import argparse
import math
import struct
import zlib
from concurrent.futures import ProcessPoolExecutor

import numpy as np

VERSION = 1
ZOOM = 11
UNITS = 16384
ROWS = 64
STEP_M = 200.0
EARTH_LENGTH_M = 40075016.7
UNKNOWN = 255
MAX_LANES = 20
# The app has the same list.
CLASSES = ('motorway', 'trunk', 'primary', 'secondary', 'tertiary', 'unclassified', 'residential', 'living_street',
           'service', 'motorway_link', 'trunk_link', 'primary_link', 'secondary_link', 'tertiary_link')
TAGS = ('lanes', 'lanes:forward', 'lanes:backward', 'lanes:both_ways')
CHUNK = 200000


def number(value):
    return int(value) if value.isdecimal() and int(value) <= MAX_LANES else UNKNOWN


def read_ways(path):
    """Chunks of (class and lanes of the ways, number of nodes, ids of all nodes)."""
    rows, counts, refs = [], [], []
    with open(path, encoding='utf-8') as f:
        for line in f:
            parts = line.split()
            tags = next(p for p in parts if p[0] == 'T')
            tags = dict(t.split('=', 1) for t in tags[1:].split(',') if t)
            nodes = next((p for p in parts if p[0] == 'N'), 'N')[1:]
            lanes = [number(tags.get(t, '')) for t in TAGS]
            # "0" is a mistake in the total, but fine in one direction.
            if lanes[0] == 0:
                lanes[0] = UNKNOWN
            if tags.get('highway') not in CLASSES or lanes.count(UNKNOWN) == len(lanes) or ',' not in nodes:
                continue
            ids = [int(n[1:]) for n in nodes.split(',')]
            rows.append([CLASSES.index(tags['highway'])] + lanes)
            counts.append(len(ids))
            refs.extend(ids)
            if len(rows) == CHUNK:
                yield np.array(rows, np.uint8), np.array(counts), np.array(refs, np.int64)
                rows, counts, refs = [], [], []
    if rows:
        yield np.array(rows, np.uint8), np.array(counts), np.array(refs, np.int64)


def parse_nodes(lines):
    rows = []
    for line in lines:
        head, _, xy = line.rpartition(' x')
        x, _, y = xy.partition(' y')
        if x and y.strip():
            rows.append((int(head.split(' ', 1)[0][1:]), round(float(x) * 1e7), round(float(y) * 1e7)))
    return np.array([r[0] for r in rows], np.int64), np.array([r[1:] for r in rows], np.int32).reshape(-1, 2)


def project(lon, lat):
    """World coordinates in units, y goes down."""
    world = float(UNITS << ZOOM)
    lat = np.clip(lat, -85.05, 85.05)
    return (lon / 360.0 + 0.5) * world, (0.5 - np.arcsinh(np.tan(np.radians(lat))) / (2.0 * math.pi)) * world


def to_points(ways, counts, x, y):
    """Points on the ways: x, y, direction, class and lanes. x and y are those of all nodes, one way after another."""
    way = np.repeat(np.arange(len(counts)), counts)
    inside = way[1:] == way[:-1]
    good = np.isfinite(x) & np.isfinite(y)
    use = np.flatnonzero(inside & good[1:] & good[:-1])
    dx, dy = x[use + 1] - x[use], y[use + 1] - y[use]
    units = np.hypot(dx, dy)
    keep = units > 0
    use, dx, dy, units = use[keep], dx[keep], dy[keep], units[keep]
    world = float(UNITS << ZOOM)
    metres = units / np.cosh((0.5 - y[use] / world) * 2.0 * math.pi) * EARTH_LENGTH_M / world
    owner = way[use]
    length = np.bincount(owner, metres, len(counts))
    end = np.cumsum(metres)
    # Where each way begins on the line of all ways together.
    start = np.concatenate(([0.0], np.cumsum(length)))[:-1]
    number_of_points = np.where(length > 0, np.ceil(length / STEP_M), 0).astype(np.int64)
    of_way = np.repeat(np.arange(len(counts)), number_of_points)
    first = np.concatenate(([0], np.cumsum(number_of_points)))[:-1]
    index = np.arange(len(of_way)) - first[of_way]
    place = start[of_way] + (index + 0.5) * length[of_way] / number_of_points[of_way]
    k = np.minimum(np.searchsorted(end, place), len(end) - 1)
    share = np.clip(1.0 - (end[k] - place) / metres[k], 0.0, 1.0)
    px, py = x[use[k]] + dx[k] * share, y[use[k]] + dy[k] * share
    direction = np.rint(np.arctan2(dy[k], dx[k]) / (2.0 * math.pi) * 256.0).astype(np.int64) % 256
    return np.column_stack((px.astype(np.int32), py.astype(np.int32), direction.astype(np.int32),
                            ways[of_way].astype(np.int32)))


def varint(value, out):
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)


def encode(points):
    """points: rows of to_points with x and y in the cell, sorted by row and x"""
    data = bytearray()
    height = UNITS // ROWS
    ends = np.searchsorted(points[:, 1] // height, np.arange(ROWS), side='right')
    begin = 0
    for end in ends:
        row = points[begin:end]
        varint(len(row), data)
        for step in np.diff(row[:, 0], prepend=0).tolist():
            varint(step, data)
        data.extend((row[:, 1] % height).astype(np.uint8).tobytes())
        data.extend(row[:, 2:].astype(np.uint8).T.tobytes())
        begin = end
    return zlib.compress(bytes(data), 9)


def write(points, name, version):
    cell = points[:, :2] // UNITS
    points[:, :2] %= UNITS
    order = np.lexsort((points[:, 0], points[:, 1] // (UNITS // ROWS), cell[:, 0], cell[:, 1]))
    cell = cell[order]
    begins = np.flatnonzero(np.any(np.diff(cell, axis=0, prepend=-1) != 0, axis=1))
    ends = np.append(begins[1:], len(points))
    cells = []
    with ProcessPoolExecutor() as pool:
        for i in range(0, len(begins), 2000):
            part = [points[order[b:e]] for b, e in zip(begins[i:i + 2000], ends[i:i + 2000])]
            cells.extend(pool.map(encode, part, chunksize=50))
    offset = 16 + 16 * len(cells)
    with open(name, 'wb') as out:
        out.write(b'SCLN' + struct.pack('<III', VERSION, ZOOM, len(cells)))
        for (x, y), data in zip(cell[begins].tolist(), cells):
            out.write(struct.pack('<IIII', x, y, offset, len(data)))
            offset += len(data)
        out.writelines(cells)
        out.write(version.encode())
    print(len(points), 'points,', len(cells), 'cells,', offset, 'bytes')


def read_nodes(path):
    """Ids in ascending order, longitudes and latitudes in 1e-7 degrees: the world has to fit into 16 GB."""
    with open(path, encoding='utf-8') as f, ProcessPoolExecutor() as pool:
        jobs = []
        parts = []
        while lines := f.readlines(1 << 26):
            jobs.append(pool.submit(parse_nodes, lines))
            if len(jobs) > 8:
                parts.append(jobs.pop(0).result())
        parts.extend(j.result() for j in jobs)
    ids = np.concatenate([p[0] for p in parts])
    lon_lat = np.concatenate([p[1] for p in parts])
    if np.any(ids[1:] <= ids[:-1]):
        raise SystemExit('The nodes must be sorted by id')
    return ids, lon_lat


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--ways', required=True)
    parser.add_argument('--nodes', required=True)
    parser.add_argument('--out', required=True)
    parser.add_argument('--version', default='', help='of the OpenStreetMap data, written at the end of the file')
    parser.add_argument('borders', nargs='*', help='.poly files')
    args = parser.parse_args()

    borders = None
    if args.borders:
        import os, sys
        import shapely
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'buildings'))
        from build_buildings_pack import read_borders
        borders = read_borders(args.borders)
        shapely.prepare(borders)

    ids, lon_lat = read_nodes(args.nodes)
    print(len(ids), 'nodes')
    parts = []
    for ways, counts, refs in read_ways(args.ways):
        at = np.minimum(np.searchsorted(ids, refs), len(ids) - 1)
        lon, lat = np.where(ids[at] == refs, lon_lat[at].T / 1e7, np.nan)
        if borders is not None:
            outside = ~shapely.contains_xy(borders, lon, lat)
            lon[outside] = np.nan
        parts.append(to_points(ways, counts, *project(lon, lat)))
    write(np.concatenate(parts), args.out, args.version)


if __name__ == '__main__':
    main()

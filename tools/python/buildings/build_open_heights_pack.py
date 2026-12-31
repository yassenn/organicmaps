#!/usr/bin/env python3
"""Makes the file of estimated numbers of storeys from sources that allow commercial use.

For the buildings of Overture Maps (ODbL, see build_buildings_pack.py), in this order:
  the storeys or the height that Overture has, nearly all from OpenStreetMap;
  the storeys of the mapped buildings within 200 metres, if there are three or more: the near ones count more;
  the mean height of the buildings around in 2018, in squares of 3 arc seconds: GHS-BUILT-H R2023A (ANBH) of the Joint
  Research Centre of the European Commission, CC BY 4.0 (https://registry.opendata.aws/jrc-ghsl).
A building with none of them is left out, and the app draws it with its usual height.
The file is a derived database under the ODbL, and both sources need their credit (data/copyright.html). Same layout and
the same place in the app as the one of build_heights_pack.py, whose source forbids commercial use. This one ends with
NOTE: without that android/app/build.gradle takes the file only for a private build.
Needs rasterio, pyarrow, shapely 2, numpy.

  build_open_heights_pack.py --release 2026-12-16.0 --out building_heights.sctr data/borders/Morocco_*.poly
"""

import argparse
import math

import numpy as np
import rasterio
import shapely
from rasterio.windows import Window

from build_buildings_pack import EARTH_LENGTH_M, read_borders, read_overture
from build_heights_pack import MAX_STOREYS, MIN_AREA_M2, add_landmarks, to_rows, write_buildings

GHSL = ('/vsicurl/https://s3.eu-central-1.amazonaws.com/jrc-ghsl/ghs-built-h-anbh/r2023a/4326/3asec/2018/'
        'GHS_BUILT_H_ANBH_E2018_GLOBE_R2023A_4326_3ss_V1_0.tif')
NOTE = b'Commercial use allowed: ODbL (Overture Maps, OpenStreetMap), CC BY 4.0 (GHS-BUILT-H R2023A)'
STOREY_M = 3.0
NEAR_M = 200.0
MIN_NEAR = 3
DEGREE_M = EARTH_LENGTH_M / 360.0


def download(release, borders):
    """Corners of the bounding boxes in degrees, and the mapped storeys: 0 if unknown."""
    def convert(table, inside):
        box = table.column('bbox').combine_chunks()
        corners = np.column_stack([np.array(box.field(c), dtype=float) for c in ('xmin', 'ymin', 'xmax', 'ymax')])
        floors, height = (np.nan_to_num(table.column(c).to_numpy().astype(float)) for c in ('num_floors', 'height'))
        area = (corners[:, 2] - corners[:, 0]) * (corners[:, 3] - corners[:, 1]) * DEGREE_M**2 * np.cos(
            np.radians(corners[:, 1]))
        keep = inside & (area >= MIN_AREA_M2)
        return corners[keep], combine_mapped(floors, height)[keep]

    corners, storeys = zip(*read_overture(release, borders, ['num_floors', 'height'], convert))
    return np.concatenate(corners), np.concatenate(storeys)


def combine_mapped(floors, height):
    storeys = np.where(floors > 0, floors, np.where(height > 0, np.maximum(np.rint(height / STOREY_M), 1), 0))
    # More are typing errors here.
    return np.where(storeys <= MAX_STOREYS, storeys, 0).astype(np.int64)


def from_near(lon, lat, mapped_lon, mapped_lat, mapped_storeys, min_distance=-1.0):
    """The storeys of the mapped buildings around, 0 where they are too few."""
    result = np.zeros(len(lon), dtype=np.int64)
    if len(mapped_lon) == 0:
        return result
    # Rows of a degree of latitude, to measure in metres.
    for row in np.unique(np.floor(lat)):
        scale = DEGREE_M * math.cos(math.radians(row + 0.5))
        near = np.abs(mapped_lat - row - 0.5) < 0.51
        tree = shapely.STRtree(shapely.points(mapped_lon[near] * scale, mapped_lat[near] * DEGREE_M))
        storeys = mapped_storeys[near]
        rows = np.flatnonzero(np.floor(lat) == row)
        for part in np.array_split(rows, len(rows) // 50000 + 1):
            points = shapely.points(lon[part] * scale, lat[part] * DEGREE_M)
            i, j = tree.query(points, predicate='dwithin', distance=NEAR_M)
            distance = shapely.distance(points[i], tree.geometries[j])
            i, j, distance = (a[distance > min_distance] for a in (i, j, distance))
            weights = 1.0 / (distance + 10.0)
            count = np.bincount(i, minlength=len(part))
            enough = count >= MIN_NEAR
            total = np.bincount(i, weights * storeys[j], minlength=len(part))[enough]
            result[part[enough]] = np.rint(total / np.bincount(i, weights, minlength=len(part))[enough])
    return result


def from_satellites(lon, lat):
    """The storeys by the mean height of the buildings in the square of each point, 0 where there is none."""
    with rasterio.open(GHSL) as source:
        columns, rows = (np.floor(a).astype(np.int64) for a in ~source.transform * (lon, lat))
        left, top = columns.min(), rows.min()
        window = Window(left, top, columns.max() - left + 1, rows.max() - top + 1)
        metres = source.read(1, window=window)[rows - top, columns - left].astype(float)
        # The file names no value for no data. No square has such a mean height.
        metres[~((metres >= 0) & (metres < 200))] = 0
    return to_storeys(metres)


def to_storeys(metres):
    """One storey below 3 metres: so have most of the mapped buildings there. From 3 metres on two are usual."""
    storeys = np.where(metres < STOREY_M, 1, np.clip(np.rint(metres / STOREY_M), 2, MAX_STOREYS))
    return np.where(metres > 0, storeys, 0).astype(np.int64)


def report(lon, lat, mapped, satellites):
    """How often the estimates are right where the storeys are mapped. Those beside do not count: often one block."""
    known = mapped > 0
    lon, lat, satellites, mapped = lon[known], lat[known], satellites[known], mapped[known]
    near = from_near(lon, lat, lon, lat, mapped, min_distance=50.0)
    for name, estimate in (('near mapped ones', near), ('satellites', satellites),
                           ('both', np.where(near > 0, near, satellites))):
        used = estimate > 0
        off = np.abs(estimate - mapped)[used]
        print(f'{name}: {np.count_nonzero(used)} compared, right {np.mean(off == 0):.1%}, '
              f'right or one off {np.mean(off <= 1):.1%}')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--release', required=True, help='of Overture Maps')
    parser.add_argument('--out', required=True)
    parser.add_argument('borders', nargs='+', help='.poly files')
    args = parser.parse_args()

    corners, mapped = download(args.release, read_borders(args.borders))
    lon, lat = (corners[:, 0] + corners[:, 2]) / 2.0, (corners[:, 1] + corners[:, 3]) / 2.0
    known = mapped > 0
    near = from_near(lon, lat, lon[known], lat[known], mapped[known])
    satellites = from_satellites(lon, lat)
    report(lon, lat, mapped, satellites)

    storeys = np.where(known, mapped, np.where(near > 0, near, satellites))
    print(len(lon), 'buildings:', np.count_nonzero(known), 'mapped,', np.count_nonzero(~known & (near > 0)),
          'from near ones,', np.count_nonzero(~known & (near == 0) & (satellites > 0)), 'from satellites,',
          np.count_nonzero(storeys == 0), 'unknown')
    keep = storeys > 0
    write_buildings(add_landmarks(to_rows(*corners[keep].T, storeys[keep])), args.out, NOTE)


if __name__ == '__main__':
    main()

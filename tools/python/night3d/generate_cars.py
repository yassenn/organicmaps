#!/usr/bin/env python3
"""Makes the position-marker cars that follow real models: our own geometry, built here from published
dimensions and from what each car looks like. No third-party mesh is read or traced and there is no badge.

  car-peugeot-208-ii   Peugeot 208, second generation (2019 on, the 2021 car), white
  car-renault-megane-iv Renault Megane hatchback, fourth generation (2016-2020, the 2018 car), white
  car-ford-kuga-iii    Ford Kuga, third generation (2019 on, the 2021 car), black

For each it writes to data/symbols/default: <name>.obj, <name>-shadow.obj and <name>.png, in the same
conventions as the other markers: x right, y forward, -z up, ground at z = 0, the
origin is the GPS position, a 4x4 swatch texture, a flat shadow mesh whose u is the intensity.

Scale: 0.727 marker units per metre, which is what makes a 4.4 m car as long as the generic one (3.2 units).
All three use it, so they keep their real sizes against each other.

Published figures used (mm), with the pages they were read from on 2026-12-25:
  208 II     length 4055, width 1745, height 1430, wheelbase 2540, tracks 1500/1500, overhangs 825/690
             https://www.automoli.com/au/vehicles/peugeot/208/208-ii-phase-i-2019-7026/
             https://www.vehiclesizes.com/cars/peugeot/208/208-ii-phase-i-2019-hatchback
  Megane IV  length 4359, width 1814, height 1447, wheelbase 2669, tracks 1591/1586, overhangs 919/771
             https://www.automoli.com/en/vehicles/renault/megane/megane-iv-4654/
             https://cararac.com/spec/renault/megane/hatchback-2016/
  Kuga III   length 4614, width 1883, height 1675, wheelbase 2710, tracks 1597/1588
             https://www.auto-data.net/en/ford-kuga-iii-generation-6739
             https://autotijd.be/en/dimensions/ford/kuga-2019-2023
             Overhangs are not published there: 940 front / 964 rear is our estimate (they must add up to
             length minus wheelbase, 1904).
Everything else (roofline, pillars, glass outline, lamps, grille) is drawn by eye from how the cars look,
so it is close, not measured. Tyres: 195/55 R16, 205/55 R16 and 225/65 R17.

Uses only the standard library, so the output is the same everywhere.
"""

import math
import os
import struct
import zlib

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../data/symbols/default")
SCALE = 0.727  # Marker units per metre.
ORIGIN = 1.30 / 3.20  # The GPS point sits this far from the tail, as on the generic car.
GRID, CELL = 4, 16
STEP = 0.22  # Longest body panel along the car, metres.
LIFT = 0.03  # How far a decal layer stands off the body, metres.

WHITE = {"body": (0xF6, 0xF7, 0xF8), "clad": (0x1C, 0x1F, 0x24)}
BLACK = {"body": (0x34, 0x38, 0x40), "clad": (0x12, 0x14, 0x18)}
COMMON = {
    "glass": (0x1B, 0x2B, 0x40), "tyre": (0x14, 0x16, 0x1A), "rim": (0xB9, 0xC0, 0xCA), "gloss": (0x0A, 0x0C, 0x10),
    "lamp": (0xE9, 0xF1, 0xFA), "drl": (0xFF, 0xFF, 0xFF), "tail": (0xE0, 0x14, 0x1E), "grille": (0x1A, 0x1D, 0x22),
    "plate": (0xF2, 0xF2, 0xEA), "chrome": (0xA9, 0xB1, 0xBC), "spoke": (0x2A, 0x2E, 0x35), "amber": (0xFF, 0x9A, 0x1F),
}
NAMES = ["body", "clad"] + list(COMMON)

CARS = {
    "car-peugeot-208-ii": dict(
        paint=WHITE, length=4.055, half=0.8725, front_axle=0.825, wheelbase=2.540, track=1.500, wheel_r=0.310,
        tyre_w=0.195, mid=0.66, sill=0.24,
        top=[(0, 0.66), (0.10, 0.72), (0.45, 0.84), (1.10, 0.95), (1.25, 1.03), (1.90, 1.38), (2.25, 1.43), (2.90, 1.42),
             (3.45, 1.36), (3.66, 1.33), (3.80, 1.19), (3.95, 1.03), (4.02, 0.98), (4.055, 0.86)],
        belt=[(0, 0.62), (1.00, 0.89), (1.30, 0.93), (2.60, 0.97), (3.40, 1.04), (3.95, 1.00), (4.055, 0.82)],
        roof_half=[(0, 0.50), (0.30, 0.70), (1.10, 0.74), (1.90, 0.57), (3.00, 0.56), (3.66, 0.54), (3.95, 0.66),
                   (4.055, 0.60)],
        belt_half=[(0, 0.52), (0.30, 0.78), (1.10, 0.82), (2.60, 0.82), (3.60, 0.80), (4.055, 0.62)],
        half_width=[(0, 0.56), (0.12, 0.74), (0.40, 0.86), (0.70, 0.8725), (3.50, 0.8725), (3.85, 0.84), (4.00, 0.74),
                    (4.055, 0.60)],
        bottom=[(0, 0.30), (0.25, 0.19), (0.60, 0.14), (3.50, 0.14), (3.85, 0.22), (4.055, 0.32)],
        side_glass=[[(1.22, 0.945), (1.90, 1.335), (2.92, 1.345), (3.36, 1.26), (3.50, 1.05), (2.70, 0.985)]],
        pillars=[(2.36, 2.44)],
        windscreen=[(1.13, 0.69), (1.87, 0.535)], rear_glass=[(1.05, 0.63), (1.30, 0.50)],
        mirror=(1.27, 0.99),
        # Rear: the gloss band from lamp to lamp with three slanted "claws" a side, the outer one running round the
        # corner, plate below it.
        rear_lamps=[("gloss", 1, [((4.055, 0.0, 0.885), (4.055, 0.0, 1.005)), ((4.02, 0.62, 0.885), (4.02, 0.62, 1.005)),
                                  ((3.97, 0.74, 0.885), (3.97, 0.74, 1.005)),
                                  ((3.925, 0.82, 0.885), (3.868, 0.82, 1.005))]),
                    ("tail", 2, [((4.02, 0.66, 0.90), (4.02, 0.70, 0.99)), ((3.97, 0.74, 0.90), (3.95, 0.75, 0.99)),
                                 ((3.947, 0.82, 0.90), (3.893, 0.82, 0.99))])],
        rear=[("tail", 2, [(0.43, 0.90), (0.49, 0.90), (0.53, 0.99), (0.47, 0.99)]),
              ("tail", 2, [(0.54, 0.90), (0.60, 0.90), (0.64, 0.99), (0.58, 0.99)]),
              ("plate", 1, [(-0.26, 0.64), (0.26, 0.64), (0.26, 0.75), (-0.26, 0.75)]),
              ("clad", 1, [(-0.62, 0.30), (0.62, 0.30), (0.56, 0.44), (-0.56, 0.44)])],
        rear_mirror=[0, 1],
        # Front: slim lamps, the vertical "fang" light under each, wide grille, lower intake.
        front=[("grille", 1, [(-0.44, 0.43), (0.44, 0.43), (0.47, 0.655), (-0.47, 0.655)]),
               ("lamp", 1, [(0.49, 0.665), (0.82, 0.70), (0.84, 0.775), (0.50, 0.735)]),
               ("drl", 2, [(0.665, 0.36), (0.705, 0.36), (0.705, 0.675), (0.665, 0.675)]),
               ("clad", 1, [(-0.52, 0.25), (0.52, 0.25), (0.48, 0.37), (-0.48, 0.37)]),
               ("plate", 2, [(-0.26, 0.46), (0.26, 0.46), (0.26, 0.57), (-0.26, 0.57)])],
        front_mirror=[1, 2],
        side=[("lamp", 1, [(0.05, 0.70), (0.42, 0.74), (0.50, 0.79), (0.08, 0.76)])],
    ),
    "car-renault-megane-iv": dict(
        paint=WHITE, length=4.359, half=0.907, front_axle=0.919, wheelbase=2.669, track=1.589, wheel_r=0.316,
        tyre_w=0.205, mid=0.67, sill=0.24,
        top=[(0, 0.66), (0.10, 0.73), (0.50, 0.86), (1.28, 0.98), (1.42, 1.06), (2.10, 1.40), (2.50, 1.447),
             (3.20, 1.43), (3.75, 1.37), (3.95, 1.34), (4.10, 1.20), (4.24, 1.05), (4.31, 1.00), (4.359, 0.86)],
        belt=[(0, 0.62), (1.20, 0.92), (1.50, 0.96), (2.90, 1.00), (3.70, 1.07), (4.24, 1.00), (4.359, 0.82)],
        roof_half=[(0, 0.52), (0.30, 0.72), (1.28, 0.77), (2.10, 0.59), (3.30, 0.58), (3.95, 0.56), (4.24, 0.70),
                   (4.359, 0.62)],
        belt_half=[(0, 0.54), (0.30, 0.80), (1.28, 0.85), (2.90, 0.85), (3.90, 0.83), (4.359, 0.64)],
        half_width=[(0, 0.58), (0.12, 0.76), (0.45, 0.89), (0.80, 0.907), (3.75, 0.907), (4.12, 0.87), (4.30, 0.76),
                    (4.359, 0.62)],
        bottom=[(0, 0.30), (0.25, 0.19), (0.65, 0.145), (3.75, 0.145), (4.12, 0.23), (4.359, 0.33)],
        side_glass=[[(1.40, 0.975), (2.09, 1.365), (3.06, 1.375), (3.60, 1.28), (3.80, 1.09), (2.90, 1.015)]],
        pillars=[(2.58, 2.66)],
        windscreen=[(1.31, 0.72), (2.07, 0.555)], rear_glass=[(1.07, 0.66), (1.32, 0.52)],
        mirror=(1.45, 1.02),
        # Rear: long horizontal lamps that almost meet in the middle, plate down in the bumper.
        rear_lamps=[("tail", 1, [((4.359, 0.12, 0.915), (4.359, 0.12, 0.955)), ((4.33, 0.70, 0.875), (4.33, 0.70, 0.994)),
                                 ((4.14, 0.86, 0.875), (4.06, 0.86, 0.990))]),
                    ("drl", 2, [((4.359, 0.16, 0.930), (4.359, 0.16, 0.942)), ((4.33, 0.70, 0.917), (4.33, 0.70, 0.940))])],
        rear=[("plate", 1, [(-0.26, 0.43), (0.26, 0.43), (0.26, 0.54), (-0.26, 0.54)]),
              ("clad", 1, [(-0.66, 0.26), (0.66, 0.26), (0.60, 0.39), (-0.60, 0.39)])],
        rear_mirror=[],
        # Front: lamps joined by the grille, the C-shaped light running down from each lamp, lower intake.
        front=[("grille", 1, [(-0.50, 0.57), (0.50, 0.57), (0.50, 0.71), (-0.50, 0.71)]),
               ("lamp", 1, [(0.50, 0.675), (0.83, 0.70), (0.85, 0.785), (0.50, 0.745)]),
               ("drl", 2, [(0.80, 0.69), (0.85, 0.69), (0.875, 0.57), (0.835, 0.57)]),
               ("drl", 2, [(0.835, 0.57), (0.875, 0.57), (0.82, 0.44), (0.785, 0.46)]),
               ("drl", 2, [(0.785, 0.46), (0.82, 0.44), (0.70, 0.395), (0.69, 0.43)]),
               ("clad", 1, [(-0.56, 0.26), (0.56, 0.26), (0.52, 0.40), (-0.52, 0.40)]),
               ("plate", 2, [(-0.26, 0.42), (0.26, 0.42), (0.26, 0.53), (-0.26, 0.53)])],
        front_mirror=[1, 2, 3, 4],
        side=[("lamp", 1, [(0.05, 0.71), (0.44, 0.75), (0.54, 0.80), (0.08, 0.77)])],
    ),
    "car-ford-kuga-iii": dict(
        paint=BLACK, length=4.614, half=0.9415, front_axle=0.940, wheelbase=2.710, track=1.593, wheel_r=0.362,
        tyre_w=0.225, mid=0.80, sill=0.34,
        top=[(0, 0.82), (0.10, 0.92), (0.50, 1.04), (1.30, 1.14), (1.45, 1.22), (2.15, 1.62), (2.60, 1.675),
             (3.60, 1.66), (4.20, 1.62), (4.36, 1.60), (4.46, 1.45), (4.55, 1.23), (4.59, 1.16), (4.614, 1.00)],
        belt=[(0, 0.78), (1.20, 1.08), (1.50, 1.12), (3.20, 1.16), (4.10, 1.22), (4.55, 1.18), (4.614, 0.96)],
        roof_half=[(0, 0.54), (0.30, 0.76), (1.30, 0.80), (2.15, 0.62), (3.60, 0.62), (4.36, 0.60), (4.55, 0.72),
                   (4.614, 0.66)],
        belt_half=[(0, 0.56), (0.30, 0.84), (1.30, 0.88), (3.20, 0.88), (4.20, 0.86), (4.614, 0.68)],
        half_width=[(0, 0.62), (0.12, 0.80), (0.45, 0.925), (0.80, 0.9415), (4.00, 0.9415), (4.40, 0.90),
                    (4.56, 0.80), (4.614, 0.66)],
        bottom=[(0, 0.36), (0.25, 0.26), (0.65, 0.19), (4.00, 0.19), (4.40, 0.28), (4.614, 0.38)],
        side_glass=[[(1.46, 1.135), (2.15, 1.565), (3.30, 1.575), (4.00, 1.47), (4.17, 1.24), (3.20, 1.17)]],
        pillars=[(2.66, 2.74), (3.60, 3.67)],
        windscreen=[(1.33, 0.75), (2.12, 0.585)], rear_glass=[(1.24, 0.70), (1.56, 0.57)],
        mirror=(1.52, 1.18),
        # Rear: lamps that taper to a point towards the middle, plate on the tailgate, silver skid plate.
        rear_lamps=[("tail", 1, [((4.614, 0.30, 1.075), (4.614, 0.30, 1.100)), ((4.58, 0.74, 1.035), (4.58, 0.74, 1.136)),
                                 ((4.42, 0.89, 1.030), (4.34, 0.89, 1.140))]),
                    ("drl", 2, [((4.614, 0.50, 1.085), (4.614, 0.50, 1.100)), ((4.58, 0.74, 1.071), (4.58, 0.74, 1.094))])],
        rear=[("plate", 1, [(-0.26, 0.80), (0.26, 0.80), (0.26, 0.91), (-0.26, 0.91)]),
              ("clad", 1, [(-0.86, 0.32), (0.86, 0.32), (0.84, 0.56), (-0.84, 0.56)]),
              ("chrome", 2, [(-0.45, 0.34), (0.45, 0.34), (0.40, 0.42), (-0.40, 0.42)])],
        rear_mirror=[],
        # Front: tall trapezoid grille, swept lamps on top of the wings, lower intake with corner lights.
        front=[("grille", 1, [(-0.37, 0.62), (0.37, 0.62), (0.45, 0.90), (-0.45, 0.90)]),
               ("lamp", 1, [(0.48, 0.865), (0.86, 0.93), (0.88, 1.01), (0.50, 0.935)]),
               ("clad", 1, [(-0.60, 0.33), (0.60, 0.33), (0.55, 0.52), (-0.55, 0.52)]),
               ("drl", 2, [(0.64, 0.50), (0.84, 0.52), (0.84, 0.555), (0.64, 0.535)]),
               ("chrome", 2, [(-0.42, 0.34), (0.42, 0.34), (0.38, 0.40), (-0.38, 0.40)]),
               ("plate", 2, [(-0.26, 0.50), (0.26, 0.50), (0.26, 0.61), (-0.26, 0.61)])],
        front_mirror=[1, 3],
        side=[("lamp", 1, [(0.05, 0.94), (0.46, 0.98), (0.58, 1.02), (0.08, 1.00)]),
              # Black cladding along the sill, and a thin bright strip under the glass.
              ("clad", 1, [(1.36, 0.20), (3.22, 0.20), (3.22, 0.40), (1.36, 0.40)])],
        arch_extra=0.05, rails=(2.35, 4.05, 0.60),
    ),
}


def interp(points, s):
    if s <= points[0][0]:
        return points[0][1]
    for (s0, v0), (s1, v1) in zip(points, points[1:]):
        if s <= s1:
            return v0 + (v1 - v0) * (s - s0) / (s1 - s0)
    return points[-1][1]


def smooth(values, passes=2):
    for _ in range(passes):
        values = [values[0]] + [(a + 2 * b + c) / 4 for a, b, c in zip(values, values[1:], values[2:])] + [values[-1]]
    return values


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(u, w):
    return (u[1] * w[2] - u[2] * w[1], u[2] * w[0] - u[0] * w[2], u[0] * w[1] - u[1] * w[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def unit(v):
    length = math.sqrt(dot(v, v))
    return (v[0] / length, v[1] / length, v[2] / length) if length > 1e-12 else (0.0, 0.0, 0.0)


class Mesh:
    """Triangles in car space: s metres back from the front bumper, x right, h up."""

    def __init__(self):
        self.tris = []  # (colour, [p0, p1, p2], [n0, n1, n2])

    def add(self, colour, pts, outward, normals=None):
        n = cross(sub(pts[1], pts[0]), sub(pts[2], pts[0]))
        if dot(n, n) < 1e-14:
            return
        n = unit(n)
        if dot(n, outward) < 0:
            pts = [pts[0], pts[2], pts[1]]
            n = (-n[0], -n[1], -n[2])
            if normals:
                normals = [normals[0], normals[2], normals[1]]
        self.tris.append((colour, pts, normals or [n, n, n]))

    def polygon(self, colour, pts, outward):
        for i in range(1, len(pts) - 1):
            self.add(colour, [pts[0], pts[i], pts[i + 1]], outward)


def body_ring(car, s):
    """Half cross-section at s, from the roof centre down to the rocker: (x, h) points."""
    top, bottom = interp(car["top"], s), interp(car["bottom"], s)
    belt = min(interp(car["belt"], s), top - 0.045)
    roof_half, belt_half, half = (interp(car[k], s) for k in ("roof_half", "belt_half", "half_width"))
    belt_half = min(belt_half, half - 0.01)
    roof_half = min(roof_half, belt_half - 0.005)
    mid = min(car["mid"], belt - 0.05)
    sill = min(car["sill"], mid - 0.05)
    bottom = min(bottom, sill - 0.02)
    crown = 0.035
    return [(0.0, top), (roof_half * 0.55, top - crown * 0.25), (roof_half * 0.9, top - crown * 0.7),
            (roof_half, top - crown * 1.25), (belt_half, belt), ((belt_half + half) / 2 + 0.012, (belt + mid) / 2),
            (half, mid), (half, sill), (half * 0.93, bottom)]


def make_body(car):
    length = car["length"]
    keys = sorted({s for name in ("top", "belt", "roof_half", "belt_half", "half_width", "bottom") for s, _ in car[name]})
    stations = []
    for a, b in zip(keys, keys[1:]):
        n = max(1, math.ceil((b - a) / STEP))
        stations += [a + (b - a) * i / n for i in range(n)]
    stations.append(length)
    rings = [body_ring(car, s) for s in stations]
    # Round the corners of the profile a little: every ring point is smoothed along the car.
    for k in range(len(rings[0])):
        for axis in (0, 1):
            col = smooth([ring[k][axis] for ring in rings])
            for ring, value in zip(rings, col):
                point = list(ring[k])
                point[axis] = value
                ring[k] = tuple(point)
    full = []  # Each: list of (s, x, h) all the way round, left rocker -> roof -> right rocker.
    for s, ring in zip(stations, rings):
        full.append([(s, -x, h) for x, h in reversed(ring[1:])] + [(s, x, h) for x, h in ring])
    cols = len(full[0])

    def face_normal(i, k):
        a, b, c, d = full[i][k], full[i + 1][k], full[i + 1][k + 1], full[i][k + 1]
        return unit(cross(sub(c, a), sub(b, d)))

    faces = {(i, k): face_normal(i, k) for i in range(len(full) - 1) for k in range(cols - 1)}
    # Outward check on one roof face: h must point up there.
    flip = -1 if faces[(len(full) // 2, cols // 2)][2] < 0 else 1
    faces = {key: (n[0] * flip, n[1] * flip, n[2] * flip) for key, n in faces.items()}

    def vertex_normal(i, k):
        near = [faces[(a, b)] for a in (i - 1, i) for b in (k - 1, k) if (a, b) in faces]
        return unit((sum(n[0] for n in near), sum(n[1] for n in near), sum(n[2] for n in near)))

    normals = [[vertex_normal(i, k) for k in range(cols)] for i in range(len(full))]
    mesh = Mesh()
    sill_cols = (0, cols - 2)  # The rocker strip is dark on every car.
    for (i, k), n in faces.items():
        colour = "clad" if k in sill_cols else "body"
        quad = [(full[i][k], normals[i][k]), (full[i + 1][k], normals[i + 1][k]),
                (full[i + 1][k + 1], normals[i + 1][k + 1]), (full[i][k + 1], normals[i][k + 1])]
        for tri in ((quad[0], quad[1], quad[2]), (quad[0], quad[2], quad[3])):
            mesh.add(colour, [p for p, _ in tri], n, [m for _, m in tri])
    mesh.polygon("body", full[0], (-1, 0, 0))
    mesh.polygon("body", full[-1], (1, 0, 0))
    return mesh


VIEWS = {  # name: (index of the depth axis, +1 when the viewer sits on its positive side)
    "rear": (0, 1), "front": (0, -1), "right": (1, 1), "left": (1, -1), "top": (2, 1),
}


def cut(corners, normal, offset):
    """The part of a convex polygon with dot(point, normal) >= offset. Corners are (point, normal, normal)."""
    out = []
    for c, d in zip(corners, corners[1:] + corners[:1]):
        dp, dq = dot(c[0], normal) - offset, dot(d[0], normal) - offset
        if dp >= 0:
            out.append(c)
        if (dp > 0 and dq < 0) or (dp < 0 and dq > 0):
            t = dp / (dp - dq)
            out.append(tuple(tuple(a + (b - a) * t for a, b in zip(u, v)) for u, v in zip(c, d)))
    return out


class Decals:
    """Cuts lamps, glass and trim out of the body's own triangles and lifts them off it.

    Every piece is parallel to the body facet below it, so the body cannot poke through, the outline is
    exactly the one asked for, and neighbouring pieces shade evenly. Each facet corner carries the normal that is
    smooth over the whole body, flat tail included, and the one the body itself is drawn with."""

    def __init__(self, body):
        near = {}
        for _, pts, _ in body.tris:
            n = cross(sub(pts[1], pts[0]), sub(pts[2], pts[0]))  # Weighted by area.
            for p in pts:
                key = self.key(p)
                near[key] = tuple(a + b for a, b in zip(near.get(key, (0, 0, 0)), n))
        near = {key: unit(n) for key, n in near.items()}
        self.facets = []
        for _, pts, own in body.tris:
            flat = unit(cross(sub(pts[1], pts[0]), sub(pts[2], pts[0])))
            self.facets.append((flat, [(p, near[self.key(p)], n) for p, n in zip(pts, own)]))

    @staticmethod
    def key(p):
        return tuple(round(c, 6) for c in p)

    def cut_out(self, mesh, colour, layer, planes, towards, least, lift=None):
        """lift: the direction to lift in; without one each corner goes along its smooth normal."""
        for flat, corners in self.facets:
            if dot(flat, towards) < least:
                continue  # Faces away, or is seen so edge-on that it would be a sliver.
            for normal, offset in planes:
                corners = cut(corners, normal, offset)
                if len(corners) < 3:
                    break
            else:
                smoothed = [unit(n) for _, n, _ in corners]
                # Glass and wrapped lamps run over the edge of the flat tail, where the body's own normals jump.
                normals = smoothed if colour == "glass" or lift is None else [unit(n) for _, _, n in corners]
                pts = [tuple(c + d * LIFT * layer for c, d in zip(p, lift or n))
                       for (p, _, _), n in zip(corners, smoothed)]
                for i in range(1, len(pts) - 1):
                    mesh.add(colour, [pts[0], pts[i], pts[i + 1]], flat, [normals[0], normals[i], normals[i + 1]])

    def drop(self, mesh, view, colour, layer, outline):
        """Drops a flat convex outline onto the body along one axis."""
        axis, side = VIEWS[view]
        a, b = [i for i in range(3) if i != axis]
        area = sum(p[0] * q[1] - q[0] * p[1] for p, q in zip(outline, outline[1:] + outline[:1]))
        turn = 1 if area > 0 else -1
        planes = []
        for p, q in zip(outline, outline[1:] + outline[:1]):
            normal = [0.0, 0.0, 0.0]
            normal[a], normal[b] = (p[1] - q[1]) * turn, (q[0] - p[0]) * turn
            planes.append((normal, normal[a] * p[0] + normal[b] * p[1]))
        towards = [0.0, 0.0, 0.0]
        towards[axis] = side
        # From above, the steep flank under the windscreen's corners is left out as well.
        self.cut_out(mesh, colour, layer, planes, towards, 0.3 if view == "top" else 0.12, towards)

    def hit(self, center, s, x, h):
        """Where the level ray from the upright axis at (center, 0) through (s, x) leaves the body at height h."""
        origin, ray = (center, 0.0, h), unit((s - center, x, 0.0))
        best = 0.0
        for flat, corners in self.facets:
            slope = dot(flat, ray)
            if slope < 1e-9:
                continue
            t = dot(sub(corners[0][0], origin), flat) / slope
            p = tuple(o + r * t for o, r in zip(origin, ray))
            if t > best and all(dot(cross(sub(q, c), sub(p, c)), flat) >= -1e-9
                                for (c, _, _), (q, _, _) in zip(corners, corners[1:] + corners[:1])):
                best = t
        return tuple(o + r * best for o, r in zip(origin, ray))

    def wrap(self, mesh, colour, layer, center, ribbon, sign):
        """Lays one band around a corner of the body. ribbon: (low, high) edges, each (s, x, h), s and x only
        giving the direction from the upright axis. sign = -1 makes the left-hand one."""
        ends = [[self.hit(center, s, x * sign, h) for s, x, h in pair] for pair in ribbon]
        for (l0, h0), (l1, h1) in zip(ends, ends[1:]):
            quad = [l0, l1, h1, h0]
            middle = tuple(sum(p[i] for p in quad) / 4 for i in range(3))
            towards = unit((middle[0] - center, middle[1], 0.0))
            planes = []
            for p, q in zip(quad, quad[1:] + quad[:1]):
                out = unit((p[0] + q[0] - 2 * center, p[1] + q[1], 0.0))
                normal = unit(cross(sub(q, p), out))
                if dot(sub(middle, p), normal) < 0:
                    normal = tuple(-c for c in normal)
                planes.append((normal, dot(p, normal)))
            self.cut_out(mesh, colour, layer, planes, towards, 0.0)


def mirrored(outline):
    return [(-u, v) for u, v in reversed(outline)]


def clip(outline, s, keep):
    """The part of a convex outline with u >= s (keep = 1) or u <= s (keep = -1)."""
    out = []
    for p, q in zip(outline, outline[1:] + outline[:1]):
        inside_p, inside_q = (p[0] - s) * keep >= 0, (q[0] - s) * keep >= 0
        if inside_p:
            out.append(p)
        if inside_p != inside_q:
            t = (s - p[0]) / (q[0] - p[0])
            out.append((s, p[1] + (q[1] - p[1]) * t))
    return out


def add_details(car, body, mesh):
    decals = Decals(body)
    drop = decals.drop
    length = car["length"]
    for view, key in (("rear", "rear"), ("front", "front")):
        for index, (colour, layer, outline) in enumerate(car[key]):
            drop(mesh, view, colour, layer, outline)
            if index in car[key + "_mirror"]:
                drop(mesh, view, colour, layer, mirrored(outline))
    for view in ("left", "right"):
        for outline in car["side_glass"]:
            drop(mesh, view, "glass", 1, outline)
        for s0, s1 in car["pillars"]:  # The black pillar between the doors, only where there is glass.
            for outline in car["side_glass"]:
                strip = clip(clip(outline, s0, 1), s1, -1)
                if len(strip) > 2:
                    drop(mesh, view, "gloss", 2, strip)
        for colour, layer, outline in car["side"]:
            drop(mesh, view, colour, layer, outline)
    for colour, layer, ribbon in car.get("rear_lamps", []):
        for sign in (-1, 1):
            decals.wrap(mesh, colour, layer, length - 0.9, ribbon, sign)
    # Windscreen and rear window are steep enough to be dropped from the front and from the rear.
    (h0, w0), (h1, w1) = car["rear_glass"]
    drop(mesh, "rear", "glass", 1, [(-w0, h0), (w0, h0), (w1, h1), (-w1, h1)])
    (s0, w0), (s1, w1) = car["windscreen"]
    drop(mesh, "top", "glass", 1, [(s0, -w0), (s1, -w1), (s1, w1), (s0, w0)])
    if "rails" in car:
        s0, s1, x = car["rails"]
        for sign in (-1, 1):
            h0, h1 = interp(car["top"], s0), interp(car["top"], s1)
            lo = [(s0, sign * x, h0 - 0.02), (s1, sign * x, h1 - 0.03)]
            hi = [(s0 + 0.08, sign * x, h0 + 0.035), (s1 - 0.08, sign * x, h1 + 0.03)]
            for dx in (-0.025, 0.025):
                quad = [(p[0], p[1] + dx, p[2]) for p in (lo[0], lo[1], hi[1], hi[0])]
                mesh.polygon("chrome", quad, (0, dx, 0))
            mesh.polygon("chrome", [(hi[0][0], sign * x - 0.025, hi[0][2]), (hi[1][0], sign * x - 0.025, hi[1][2]),
                                    (hi[1][0], sign * x + 0.025, hi[1][2]), (hi[0][0], sign * x + 0.025, hi[0][2])],
                         (0, 0, 1))
    # Door mirrors: a small wedge on each front door.
    s, h = car["mirror"]
    for sign in (-1, 1):
        x0 = sign * (interp(car["belt_half"], s) - 0.02)
        x1 = sign * (car["half"] + 0.10)
        box = [(s, x0, h), (s + 0.17, x0, h), (s + 0.15, x1, h + 0.01), (s + 0.03, x1, h + 0.01)]
        lid = [(p[0], p[1], p[2] + 0.10) for p in box]
        mesh.polygon("body", lid, (0, 0, 1))
        mesh.polygon("gloss", [box[0], box[3], lid[3], lid[0]], (-1, 0, 0))
        mesh.polygon("body", [box[1], box[2], lid[2], lid[1]], (1, 0, 0))
        mesh.polygon("body", [box[3], box[2], lid[2], lid[3]], (0, sign, 0))
    # Wheels: a dark arch on the body, then the wheel itself standing a little proud of it.
    sides = 16
    r = car["wheel_r"]
    arch = r + 0.055 + car.get("arch_extra", 0.0)
    for s in (car["front_axle"], car["front_axle"] + car["wheelbase"]):
        circle = [(math.cos(2 * math.pi * i / sides), math.sin(2 * math.pi * i / sides)) for i in range(sides)]
        for view, sign in (("left", -1), ("right", 1)):
            drop(mesh, view, "clad", 1, [(s + arch * c, r + arch * t) for c, t in circle])
            outer = sign * (car["half"] + 0.022)
            inner = sign * (car["track"] / 2 - car["tyre_w"] / 2)
            ring = [(s + r * c, r + r * t) for c, t in circle]
            rim = [(s + r * 0.66 * c, r + r * 0.66 * t) for c, t in circle]
            mesh.polygon("tyre", [(a, outer, b) for a, b in ring], (0, sign, 0))
            mesh.polygon("rim", [(a, outer + sign * 0.006, b) for a, b in rim], (0, sign, 0))
            for spoke in range(5):  # Dark gaps between five spokes.
                a0 = 2 * math.pi * (spoke + 0.5) / 5
                gap = [(s + r * q * math.cos(a0 + da), r + r * q * math.sin(a0 + da))
                       for q, da in ((0.20, 0.0), (0.58, -0.36), (0.58, 0.36))]
                mesh.polygon("spoke", [(a, outer + sign * 0.012, b) for a, b in gap], (0, sign, 0))
            for (a0, b0), (a1, b1) in zip(ring, ring[1:] + ring[:1]):
                n0, n1 = unit((a0 - s, 0, b0 - r)), unit((a1 - s, 0, b1 - r))
                quad = [(a0, inner, b0), (a0, outer, b0), (a1, outer, b1), (a1, inner, b1)]
                mid = unit((n0[0] + n1[0], 0, n0[2] + n1[2]))
                mesh.add("tyre", [quad[0], quad[1], quad[2]], mid, [n0, n0, n1])
                mesh.add("tyre", [quad[0], quad[2], quad[3]], mid, [n0, n1, n1])
    return length


def to_marker(car, p):
    """Car space (s back from the nose, x right, h up, metres) to marker space."""
    s, x, h = p
    return (x * SCALE, (car["length"] * (1 - ORIGIN) - s) * SCALE, -h * SCALE)


def write_obj(path, car, mesh):
    lines = ["# Generated by tools/python/night3d/generate_cars.py - do not edit."]
    index, vertices = {}, []
    nindex, normals = {}, []
    faces = []
    for colour, pts, ns in mesh.tris:
        a, b, c = (tuple(round(v, 4) for v in to_marker(car, p)) for p in pts)
        if dot(cross(sub(b, a), sub(c, a)), cross(sub(b, a), sub(c, a))) < 1e-16:
            continue  # A sliver that rounding closed up.
        corners = []
        for p, n in zip(pts, ns):
            v = tuple(round(c, 4) + 0.0 for c in to_marker(car, p))
            m = tuple(round(c, 3) + 0.0 for c in unit((n[1], -n[0], -n[2])))
            if v not in index:
                index[v] = len(vertices) + 1
                vertices.append(v)
            if m not in nindex:
                nindex[m] = len(normals) + 1
                normals.append(m)
            corners.append((index[v], NAMES.index(colour) + 1, nindex[m]))
        # Marker space is a mirror image of car space (s runs backwards), which turns the winding over.
        faces.append([corners[0], corners[2], corners[1]])
    lines += ["v %.4f %.4f %.4f" % v for v in vertices]
    for i in range(len(NAMES)):
        lines.append("vt %.4f %.4f" % ((i % GRID + 0.5) / GRID, 1 - (i // GRID + 0.5) / GRID))  # v goes up in OBJ.
    lines += ["vn %.3f %.3f %.3f" % n for n in normals]
    lines += ["f " + " ".join("%d/%d/%d" % c for c in face) for face in faces]
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    return len(faces)


def rounded(half_width, back, front, radius, steps=5):
    points = []
    for cx, cy, start in ((half_width - radius, front - radius, 0), (-half_width + radius, front - radius, 90),
                          (-half_width + radius, back + radius, 180), (half_width - radius, back + radius, 270)):
        for i in range(steps + 1):
            a = math.radians(start + 90 * i / steps)
            points.append((cx + radius * math.cos(a), cy + radius * math.sin(a)))
    return points


def write_shadow(path, car):
    # Drawn 1.2 times larger while navigating, so the full-intensity part is a bit smaller than the car.
    half = car["half"] * SCALE
    front = car["length"] * (1 - ORIGIN) * SCALE
    back = -car["length"] * ORIGIN * SCALE
    inner = rounded(half - 0.10, back + 0.18, front - 0.28, 0.30)
    outer = rounded(half + 0.16, back - 0.08, front - 0.02, 0.56)
    center = (0.0, (front + back) / 2)
    tris = []
    n = len(inner)
    for i in range(n):
        j = (i + 1) % n
        tris.append(((center, 1), (inner[j], 1), (inner[i], 1)))
        tris.append(((inner[i], 1), (inner[j], 1), (outer[i], 0)))
        tris.append(((inner[j], 1), (outer[j], 0), (outer[i], 0)))
    lines = ["# Generated by tools/python/night3d/generate_cars.py - do not edit."]
    lines += ["v %.4f %.4f 0.0" % (p[0] + 0.0, p[1] + 0.0) for tri in tris for p, _ in tri]
    lines += ["vt 0.0 0.0", "vt 1.0 0.0", "vn 0.0 0.0 -1.0", "vn 0.0 0.0 -1.0"]
    for i, tri in enumerate(tris):
        lines.append("f " + " ".join(f"{3 * i + k + 1}/{tri[k][1] + 1}/1" for k in range(3)))
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def palette(car):
    colours = dict(car["paint"])
    colours.update(COMMON)
    return [colours[name] for name in NAMES]


def write_palette(path, car):
    colours = palette(car)
    side = GRID * CELL
    raw = b""
    for y in range(side):
        raw += b"\0"
        for x in range(side):
            i = y // CELL * GRID + x // CELL
            raw += bytes(colours[i] if i < len(colours) else (255, 255, 255)) + b"\xff"

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 6, 0, 0, 0)) +
                chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def build(name):
    car = CARS[name]
    body = make_body(car)
    mesh = Mesh()
    mesh.tris = list(body.tris)
    add_details(car, body, mesh)
    return car, mesh


def main():
    for name in CARS:
        car, mesh = build(name)
        count = write_obj(os.path.join(OUT, name + ".obj"), car, mesh)
        write_shadow(os.path.join(OUT, name + "-shadow.obj"), car)
        write_palette(os.path.join(OUT, name + ".png"), car)
        print(f"{name}: {count} triangles")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Makes the position-marker cars that follow real models: our own geometry, built here from published
dimensions and from what each car looks like. No third-party mesh is read or traced and there is no badge.

  car-peugeot-208-ii   Peugeot 208, second generation (2019 on, the 2021 car), white
  car-renault-megane-iv Renault Megane hatchback, fourth generation (2016-2020, the 2018 car), white
  car-ford-kuga-iii    Ford Kuga, third generation (2019 on, the 2021 car), black

For each it writes to data/symbols/default: <name>.obj, <name>-shadow.obj and <name>.png, in the same
conventions as the other markers: x right, y forward, -z up, ground at z = 0, the origin is the GPS position.
The body is a smooth surface, see car_mesh.py, and lamps, glass and trim are painted on it, see car_paint.py.
The alpha channel of the picture is gloss. The shadow mesh is the flat outline of the car, its u is the intensity;
the app draws the halo around the car with it.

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

Needs Pillow, for the picture.
"""

import math
import os
import sys

from car_mesh import Mesh, Shape, body_grid, outside_circle, sub, table, unit
from car_paint import CORNERS, GLOW, Paint, curve, inset, ribbon, rounded

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../data/symbols/default")
SCALE = 0.727  # Marker units per metre.
ORIGIN = 1.30 / 3.20  # The GPS point sits this far from the tail.

# (colour, gloss)
WHITE = ((0xF6, 0xF7, 0xF9), 0.42)
BLACK = ((0x22, 0x27, 0x2F), 0.85)
GLASS = ((0x0E, 0x14, 0x1C), 1.0)
GLOSS = ((0x0A, 0x0C, 0x0F), 0.8)
CLAD = ((0x1E, 0x21, 0x25), 0.10)
DARK = ((0x08, 0x09, 0x0B), 0.0)
TYRE = ((0x17, 0x18, 0x1B), 0.04)
ALLOY = ((0xC3, 0xC8, 0xCF), 0.55)
CHROME = ((0xC8, 0xCD, 0xD4), 0.9)
RED = ((0xB4, 0x0C, 0x18), 0.75)
SILVER = ((0x8E, 0x95, 0x9E), 0.5)
RED_LIT = ((0xFF, 0x2A, 0x30), GLOW)
LAMP = ((0xB9, 0xC6, 0xD4), 0.95)
LIT = ((0xFF, 0xFF, 0xFF), GLOW)
AMBER = ((0xF0, 0x86, 0x18), 0.6)
PLATE = ((0xF1, 0xF1, 0xEC), 0.2)

CARS = {
    "car-peugeot-208-ii": dict(
        # Degrees around the corner and heights that the close views of the lamps show.
        **{"front corner": (24, 76, 0.28, 0.84), "rear corner": (16, 72, 0.44, 1.06)},
        lamp_tops={"front corner": [(31, 0.680), (40, 0.715), (50, 0.755), (62, 0.787), (72, 0.800)], "rear corner": [(20, 0.99), (48, 1.012), (66, 0.97)]},
        paint=WHITE, length=4.055, half=0.8725, height=1.43, front_axle=0.825, wheelbase=2.540, wheel_r=0.316,
        tyre_w=0.20, arch=0.045,
        width=[(0, 0.80), (0.45, 0.850), (0.85, 0.8725), (1.5, 0.862), (2.4, 0.862), (3.25, 0.8725), (3.7, 0.850),
               (4.055, 0.80)],
        section=[(0.15, 0.075), (0.28, 0.030), (0.45, 0.012), (0.66, 0.0), (0.80, 0.012), (0.95, 0.045), (1.05, 0.09)],
        dents=[(2.10, 0.80, 0.47, 0.12, 0.020)],
        nose=[(0.15, 0.13), (0.24, 0.045), (0.40, 0.0), (0.60, 0.012), (0.72, 0.050), (0.82, 0.14), (0.95, 0.40)],
        nose_bend=(0.13, 0.36), nose_radius=0.16,
        tail=[(0.15, 3.95), (0.25, 4.015), (0.38, 4.048), (0.54, 4.055), (0.66, 4.038), (0.76, 4.018), (0.90, 4.005),
              (1.00, 3.975), (1.08, 3.93)],
        tail_bend=(0.05, 0.20), tail_radius=0.11,
        deck=[(0, 0.735), (0.15, 0.795), (0.45, 0.865), (0.85, 0.925), (1.20, 0.965), (2.0, 0.975), (3.0, 1.005),
              (3.6, 1.055), (4.055, 1.045)],
        deck_crown=0.10, bonnet_dents=[(0.62, 0.42, 0.44, 0.09, 0.012)], shoulder_radius=0.075, shoulder_fill=0.055,
        floor=[(0, 0.20), (0.35, 0.165), (3.5, 0.165), (3.8, 0.18), (4.055, 0.205)],
        belt=0.95, cabin_width=[(1.0, 0.72), (1.6, 0.785), (2.5, 0.795), (3.2, 0.775), (3.7, 0.715), (4.0, 0.64)],
        lean=(0.36, 0.30), roof=[(1.0, 1.31), (1.6, 1.385), (2.2, 1.43), (2.8, 1.424), (3.4, 1.385), (3.9, 1.33)],
        roof_crown=0.085, roof_radius=0.075,
        windscreen=((1.05, 0.93), (1.86, 1.400), 0.16), rear_window=((3.700, 1.345), (3.925, 1.02), 0.13),
        screen_radius=0.06, spoiler=(3.58, 3.91, 0.044), mirror=(1.38, 0.985), mirror_split=-0.05, exhausts=[(0.50, 0.275, 0.045, 0.036)], fin=3.28,
    ),
    "car-renault-megane-iv": dict(
        **{"front corner": (24, 76, 0.26, 0.84), "rear corner": (3, 70, 0.42, 1.04)},
        lamp_tops={"front corner": [(32, 0.718), (46, 0.754), (60, 0.778), (72, 0.790)], "rear corner": [(4, 0.968), (45, 0.970), (62, 0.958)]},
        paint=WHITE, length=4.359, half=0.907, height=1.447, front_axle=0.919, wheelbase=2.669, wheel_r=0.322,
        tyre_w=0.21, arch=0.042,
        width=[(0, 0.83), (0.5, 0.888), (0.95, 0.907), (1.6, 0.888), (2.6, 0.888), (3.45, 0.907), (3.95, 0.880),
               (4.359, 0.83)],
        section=[(0.15, 0.080), (0.28, 0.034), (0.45, 0.018), (0.68, 0.002), (0.78, 0.0), (0.92, 0.030), (1.05, 0.09)],
        dents=[(2.25, 0.62, 0.52, 0.13, 0.026)],
        nose=[(0.15, 0.12), (0.24, 0.035), (0.38, 0.0), (0.56, 0.018), (0.70, 0.045), (0.80, 0.115), (0.95, 0.42)],
        nose_bend=(0.17, 0.42), nose_radius=0.20,
        tail=[(0.15, 4.25), (0.25, 4.315), (0.38, 4.352), (0.54, 4.359), (0.68, 4.342), (0.80, 4.326), (0.94, 4.308),
              (1.02, 4.265), (1.10, 4.20)],
        tail_bend=(0.08, 0.22), tail_radius=0.15,
        deck=[(0, 0.735), (0.15, 0.790), (0.5, 0.865), (0.95, 0.930), (1.35, 0.970), (2.2, 0.975), (3.2, 1.000),
              (3.9, 1.060), (4.359, 1.045)],
        deck_crown=0.12, bonnet_dents=[(0.75, 0.45, 0.30, 0.08, 0.010)], shoulder_radius=0.085, shoulder_fill=0.075,
        floor=[(0, 0.20), (0.35, 0.165), (3.8, 0.165), (4.1, 0.165), (4.359, 0.175)],
        belt=0.95, cabin_width=[(1.1, 0.74), (1.8, 0.800), (2.7, 0.805), (3.4, 0.780), (3.95, 0.705), (4.3, 0.62)],
        lean=(0.38, 0.34), roof=[(1.2, 1.30), (1.9, 1.405), (2.4, 1.447), (3.0, 1.436), (3.6, 1.385), (4.2, 1.31)],
        roof_crown=0.095, roof_radius=0.085,
        windscreen=((1.18, 0.93), (2.04, 1.415), 0.17), rear_window=((3.860, 1.350), (4.215, 1.00), 0.16),
        screen_radius=0.07, spoiler=(3.76, 4.03, 0.034), mirror=(1.52, 0.99), mirror_split=-0.45, exhausts=[(-0.50, 0.225, 0.070, 0.045)], fin=3.42,
    ),
    "car-ford-kuga-iii": dict(
        **{"front corner": (24, 76, 0.44, 1.02), "rear corner": (18, 72, 0.56, 1.24)},
        lamp_tops={"front corner": [(33, 0.865), (46, 0.937), (60, 0.977), (72, 0.980)], "rear corner": [(24, 1.198), (60, 1.192), (68, 1.15)]},
        paint=BLACK, length=4.614, half=0.9415, height=1.675, front_axle=0.940, wheelbase=2.710, wheel_r=0.364,
        tyre_w=0.23, arch=0.050,
        width=[(0, 0.85), (0.5, 0.915), (0.95, 0.9415), (1.7, 0.925), (2.8, 0.925), (3.65, 0.9415), (4.2, 0.910),
               (4.614, 0.85)],
        section=[(0.20, 0.055), (0.34, 0.018), (0.55, 0.012), (0.80, 0.0), (0.95, 0.008), (1.10, 0.042), (1.25, 0.10)],
        dents=[(2.32, 0.70, 0.55, 0.12, 0.022)],
        nose=[(0.20, 0.13), (0.30, 0.040), (0.48, 0.0), (0.70, 0.010), (0.86, 0.035), (0.97, 0.110), (1.12, 0.42)],
        nose_bend=(0.16, 0.36), nose_radius=0.20,
        tail=[(0.20, 4.51), (0.32, 4.580), (0.48, 4.610), (0.64, 4.614), (0.80, 4.596), (0.96, 4.582), (1.12, 4.562),
              (1.20, 4.52), (1.28, 4.46)],
        tail_bend=(0.08, 0.18), tail_radius=0.15,
        deck=[(0, 0.905), (0.15, 0.965), (0.5, 1.045), (1.0, 1.105), (1.4, 1.135), (2.4, 1.140), (3.4, 1.170),
              (4.1, 1.250), (4.614, 1.235)],
        deck_crown=0.12, bonnet_dents=[(0.75, 0.45, 0.36, 0.09, 0.012)], shoulder_radius=0.085, shoulder_fill=0.07,
        floor=[(0, 0.27), (0.35, 0.215), (4.0, 0.215), (4.3, 0.23), (4.614, 0.265)],
        belt=1.12, cabin_width=[(1.2, 0.78), (1.9, 0.835), (2.9, 0.840), (3.7, 0.825), (4.3, 0.755), (4.6, 0.68)],
        lean=(0.33, 0.26), roof=[(1.2, 1.51), (2.0, 1.635), (2.6, 1.675), (3.3, 1.665), (3.9, 1.625), (4.5, 1.55)],
        roof_crown=0.085, roof_radius=0.095,
        windscreen=((1.28, 1.10), (2.12, 1.640), 0.17), rear_window=((4.190, 1.590), (4.480, 1.17), 0.14),
        screen_radius=0.075, spoiler=(4.05, 4.42, 0.046), mirror=(1.66, 1.155), mirror_split=-0.45, exhausts=[(-0.62, 0.345, 0.080, 0.036), (0.62, 0.345, 0.080, 0.036)], fin=3.75, rails=(2.20, 4.00, 0.640),
    ),
}


def under_line(shape, sill):
    return [(-0.05, sill), (shape.length + 0.05, sill), (shape.length + 0.05, 0.0), (-0.05, 0.0)]


def bumper_line(p, h, w):
    """The soft step from the tailgate to the bumper."""
    dark = p.shape.car["paint"] is BLACK
    ends = [(-w, h + 0.02), (-w * 0.6, h), (w * 0.6, h), (w, h + 0.02)]
    p.line("rear", ends, 0.030, (0x05, 0x07, 0x0A) if dark else (0x84, 0x8B, 0x95), 0.3, ["rear", "side"], blur=0.014, strength=0.6)
    p.line("rear", [(a, b - 0.030) for a, b in ends], 0.022, (0x6E, 0x79, 0x87) if dark else (0xFF, 0xFF, 0xFF), 0.6,
           ["rear", "side"], blur=0.010, strength=0.5)


def paint_shell(shape, p):
    """What the three have in common: soft shade at the edges, arches, sill."""
    car = shape.car
    colour, gloss = car["paint"]
    p.everywhere(colour, gloss)
    axles = (car["front_axle"], car["front_axle"] + car["wheelbase"])
    r = car["wheel_r"]
    for s in axles:
        ring = [(s + (r + 0.045) * math.cos(a / 10), r + (r + 0.045) * math.sin(a / 10)) for a in range(63)]
        p.fill("side", ring, (0x10, 0x12, 0x16), 0.1, blur=0.025, strength=0.75)


def arches(shape, p, wide, material):
    car = shape.car
    r = car["wheel_r"] + car["arch"] + wide
    for s in (car["front_axle"], car["front_axle"] + car["wheelbase"]):
        ring = [(s + r * math.cos(a / 15), car["wheel_r"] + r * math.sin(a / 15)) for a in range(95)]
        p.fill("side", ring, *material, views=["side", "front", "rear"])


def seam(p, kind, points, views=None, r=0.05, closed=False, strength=0.6):
    pts = rounded(points, r) if closed else rounded_open(points, r)
    dark = p.shape.car["paint"] is BLACK
    p.line(kind, pts, 0.016, (0, 0, 0) if dark else (0x46, 0x4B, 0x53), 0.1, views, closed, strength=strength)
    # The edge below a gap catches the light.
    if not dark:
        return
    p.line(kind, [(a, b - 0.010) for a, b in pts], 0.006, (0x6B, 0x74, 0x80), 0.5, views, closed, strength=0.45)


def rounded_open(points, r):
    full = rounded(points, [0] + [r] * (len(points) - 2) + [0]) if len(points) > 2 else points
    return full


def side_glass(p, outline, pillars, radii, frame=0.022, chrome=False):
    """Black surround first, then the panes; the whole reads as one dark shape."""
    cx = sum(q[0] for q in outline) / len(outline)
    cy = sum(q[1] for q in outline) / len(outline)
    grown = [(a + frame * 1.4 * (1 if a > cx else -1), b + frame * (1 if b > cy else -1)) for a, b in outline]
    views = ["side", "top", "rear"]
    p.zones["side"] = (min(a for a, _ in grown) - 0.03, max(a for a, _ in grown) + 0.05, min(b for _, b in grown) - 0.03, max(b for _, b in grown) + 0.03)
    if chrome:  # Over the windows and down to the rear corner.
        more = [(a + (0.016 if a > cx else -0.016), b + 0.012 if b > cy else b) for a, b in grown]
        p.fill("side", rounded(more, radii), *CHROME, views=["side", "top"])
    p.fill("side", rounded(grown, radii), *GLOSS, views=views)
    p.fill("side", rounded(outline, radii), *GLASS, views=views)
    # A lighter lower half: the seats and the far windows seen through the glass.
    p.fill("side", rounded([(a, b if b < cy else cy + 0.01) for a, b in outline], 0.02), (0x2C, 0x38, 0x46), 1.0,
           blur=0.05, strength=0.45)
    for s0, s1, lean in pillars:
        # Not beyond the pane, there it would show on the roof.
        lo = min(b for _, b in outline) - 0.01
        hi = max(b0 + (b1 - b0) * (s0 - a0) / (a1 - a0) for (a0, b0), (a1, b1) in zip(outline, outline[1:]) if min(a0, a1) <= s0 <= max(a0, a1) and a0 != a1)
        p.fill("side", [(s0, lo), (s1, lo), (s1 + lean, hi), (s0 + lean, hi)], (0x07, 0x08, 0x0A), 0.5)


def both_sides(points):
    """The right-hand half of an outline, from the top down, and its mirror image."""
    return points + [(-a, b) for a, b in reversed(points)]


def screens(p, front, rear, wiper=True):
    """The windscreen from above, the rear window from behind; both over the middle line. rear: the black surround and the
    glass, each as the right-hand half of its outline."""
    (s0, w0), (s1, w1) = front
    outline = [(s0, -w0), (s1, -w1), (s1, w1), (s0, w0)]
    grown = [(s0 - 0.05, -w0 - 0.03), (s1 + 0.03, -w1 - 0.02), (s1 + 0.03, w1 + 0.02), (s0 - 0.05, w0 + 0.03)]
    p.fill("top", rounded(grown, 0.08), *GLOSS, views=["top"])
    p.fill("top", rounded(outline, 0.07), *GLASS, views=["top"])
    p.fill("top", rounded([(s0 + 0.10, -w0 * 0.8), (s1 - 0.2, -w1 * 0.8), (s1 - 0.2, w1 * 0.8), (s0 + 0.10, w0 * 0.8)], 0.1),
           (0x2C, 0x38, 0x46), 1.0, views=["top"], blur=0.08, strength=0.4)
    p.line("top", [(s0 + 0.02, 0.05), (s0 + 0.05, w0 * 0.86)], 0.014, (0x04, 0x05, 0x06), 0.1, views=["top"])
    surround, pane = rear
    p.zones["rear"] = (0.0, max(a for a, _ in surround) + 0.08, min(b for _, b in surround) - 0.04, max(b for _, b in surround) + 0.05)
    p.fill("rear", rounded(both_sides(surround), 0.03), *GLOSS, views=["rear", "side"])
    p.fill("rear", rounded(both_sides(pane), 0.03), *GLASS, views=["rear", "side"])
    low, high = min(b for _, b in pane), max(b for _, b in pane)
    p.fill("rear", rounded([(-0.45, low + 0.09), (0.45, low + 0.09), (0.40, (low + high) / 2), (-0.40, (low + high) / 2)], 0.03),
           (0x36, 0x42, 0x50), 1.0, blur=0.03, strength=0.45)
    if wiper:
        p.line("rear", [(0.0, low + 0.024), (0.20, low + 0.024)], 0.014, (0x04, 0x05, 0x06), 0.1)


def plate(p, view, h, w=0.255):
    p.fill(view, rounded([(-w - 0.012, h - 0.066), (w + 0.012, h - 0.066), (w + 0.012, h + 0.066), (-w - 0.012, h + 0.066)], 0.02),
           (0x14, 0x15, 0x18), 0.2)
    p.fill(view, rounded([(-w, h - 0.054), (w, h - 0.054), (w, h + 0.054), (-w, h + 0.054)], 0.012), *PLATE)
    for i in range(3):  # Something like characters.
        a = 0.035 + i * 0.066
        p.fill(view, [(a, h - 0.030), (a + 0.036, h - 0.030), (a + 0.036, h + 0.030), (a, h + 0.030)], (0x26, 0x28, 0x2C), 0.1,
               strength=0.8)


def handles(p, places):
    dark = p.shape.car["paint"] is BLACK
    for s, h in places:
        pill = rounded([(s, h - 0.017), (s + 0.21, h - 0.012), (s + 0.21, h + 0.020), (s, h + 0.017)], 0.016)
        p.fill("side", [(a, b - 0.016) for a, b in pill], (0x05, 0x06, 0x08), 0.0, blur=0.008, strength=0.55)
        p.fill("side", pill, *(((0x3A, 0x40, 0x4A), 0.8) if dark else ((0xF6, 0xF7, 0xF8), 0.6)))


def crease(p, points, strength=0.35, width=0.02):
    """A soft fold in the door: a dark line under a light one."""
    dark = p.shape.car["paint"] is BLACK
    views = ["side", "top"]  # It runs along where the car turns from one into the other.
    p.line("side", [(a, b - 0.016) for a, b in points], width, (0x06, 0x08, 0x0B) if dark else (0x7C, 0x84, 0x8E), 0.4,
           views, blur=0.012, strength=strength)
    p.line("side", [(a, b + 0.012) for a, b in points], width * 0.7, (0x7E, 0x8A, 0x98) if dark else (0xFF, 0xFF, 0xFF), 0.6,
           views, blur=0.010, strength=strength)


def headlight(p, outline, r=0.012):
    """A dark housing under a clear cover: a shut line around it, a darker rim inside, a shine along the top."""
    shape = rounded(outline, r)
    p.line("front corner", shape, 0.010, (0x3A, 0x3F, 0x47), 0.2, ["front", "side", "top"], closed=True)
    p.fill("front corner", shape, (0x05, 0x06, 0x08), 0.8, ["front", "side", "top"])
    p.fill("front corner", inset(shape, 0.010), (0x22, 0x29, 0x32), 0.9, blur=0.004)


def lens(p, a, h, r, degree=0.0165):
    """A round lamp unit: a bright ring, a dark tube, the lens with a spot of light."""
    def ball(k, da=0.0, dh=0.0):
        return [(a + da + r * k / degree * math.cos(t / 6), h + dh + r * k * math.sin(t / 6)) for t in range(38)]
    p.fill("front corner", ball(1.0), (0xA8, 0xB2, 0xBE), 0.9)
    p.fill("front corner", ball(0.84), (0x0B, 0x0E, 0x13), 1.0)
    p.fill("front corner", ball(0.68), (0x8E, 0xA0, 0xB4), 1.0)
    p.fill("front corner", ball(0.50, -0.1 * r / degree, 0.12 * r), (0xE8, 0xF0, 0xF8), 1.0, blur=r * 0.12)


def paint_208(shape, p):
    paint_shell(shape, p)
    p.fill("side", under_line(shape, 0.190), *CLAD, views=["side"])
    # Doors, wings, bonnet, fuel flap.
    seam(p, "side", [(1.30, 0.93), (1.24, 0.70), (1.27, 0.23), (2.32, 0.23), (2.36, 0.60), (2.34, 0.96)])
    seam(p, "side", [(2.34, 0.96), (2.36, 0.60), (2.32, 0.23), (2.86, 0.23), (3.02, 0.48), (3.28, 0.80), (3.34, 1.00)])
    seam(p, "top", [(0.10, 0.0), (0.13, 0.40), (0.26, 0.66), (0.60, 0.745), (1.10, 0.735)], ["top"], r=0.1)
    seam(p, "side", [(3.40, 0.76), (3.58, 0.77), (3.60, 0.93), (3.43, 0.93)], ["side"], r=0.05, closed=True, strength=0.45)
    crease(p, [(0.62, 0.86), (1.4, 0.885), (2.4, 0.90), (3.3, 0.935), (3.7, 0.955)])
    crease(p, [(1.32, 0.42), (2.2, 0.40), (2.9, 0.43)], 0.3)
    handles(p, [(2.02, 0.865), (3.00, 0.895)])
    side_glass(p, [(1.36, 0.985), (1.90, 1.335), (2.35, 1.370), (2.95, 1.355), (3.30, 1.27), (3.37, 1.10), (3.24, 1.015)],
               [(2.31, 2.40, -0.02)], [0.03, 0.10, 0.2, 0.2, 0.10, 0.08, 0.06])
    p.line("side", [(3.13, 1.02), (3.20, 1.30)], 0.014, (0x5A, 0x62, 0x6C), 0.5, ["side"])  # The small pane behind.
    screens(p, ((1.13, 0.66), (1.80, 0.545)),
            ([(0.520, 1.312), (0.615, 1.22), (0.585, 1.100), (0.40, 1.072)], [(0.465, 1.300), (0.555, 1.21), (0.545, 1.115), (0.38, 1.090)]))
    # Behind: a gloss band from lamp to lamp, three claws of light in each smoked lamp.
    p.fill("rear", rounded([(-0.62, 0.888), (0.62, 0.888), (0.62, 1.002), (0.54, 1.000), (0.33, 0.975), (-0.33, 0.975), (-0.54, 1.000), (-0.62, 1.002)], 0.03), *GLOSS,
           views=["rear", "top"])
    lamp = rounded([(20, 0.888), (32, 0.886), (50, 0.882), (59, 0.894), (67, 0.945), (60, 0.995), (50, 1.008), (33, 1.002), (20, 0.975)],
                   [0, 1, 2, 3, 2, 3, 2, 1, 0])
    p.fill("rear corner", lamp, *GLOSS, views=["rear", "side", "top"])
    p.fill("rear corner", rounded([(33.4, 0.898), (49, 0.894), (57, 0.905), (62.5, 0.945), (57, 0.982), (49, 0.994), (33.4, 0.990)], 0.012),
           (0x33, 0x33, 0x38), 0.95, views=["rear", "side", "top"], blur=0.004)
    p.line("rear corner", [(34.5, 0.903), (56, 0.905)], 0.005, (0x8A, 0x8E, 0x95), 0.9)
    for a in (35.0, 40.6, 46.2):
        claw = [(a, 0.912), (a + 3.3, 0.912), (a + 3.5, 0.922), (a + 5.3, 0.984), (a + 3.0, 0.984), (a + 1.2, 0.924), (a, 0.922)]
        p.fill("rear corner", claw, (0x9C, 0x08, 0x14), 0.7, views=["rear", "side"], blur=0.010)
        p.fill("rear corner", claw, *RED_LIT, views=["rear", "side", "top"])
    p.line("rear corner", [(32.6, 0.888), (32.8, 1.000)], 0.006, (0x30, 0x34, 0x3A), 0.4)
    # Tailgate, and a large dark panel low in the bumper with the plate in it.
    bumper_line(p, 0.625, 0.80)
    seam(p, "rear", [(-0.57, 0.88), (-0.53, 0.690), (-0.46, 0.655), (0.46, 0.655), (0.53, 0.690), (0.57, 0.88)], ["rear", "side", "top"], r=0.04)
    p.fill("rear", rounded(both_sides([(0.52, 0.545), (0.73, 0.345), (0.64, 0.16)]), 0.05), *GLOSS, views=["rear", "side"])
    p.fill("rear", rounded(both_sides([(0.40, 0.345), (0.60, 0.270), (0.64, 0.16)]), 0.03), *CLAD, views=["rear", "side"])
    p.line("rear", [(-0.52, 0.360), (0.52, 0.360)], 0.008, (0x4A, 0x50, 0x58), 0.8, blur=0.003, strength=0.7)
    plate(p, "rear", 0.445)
    p.fill("rear", rounded([(0.545, 0.312), (0.685, 0.318), (0.690, 0.348), (0.555, 0.342)], 0.008), *RED, views=["rear", "side"])
    p.fill("rear", rounded(both_sides([(0.125, 0.318), (0.085, 0.280)]), 0.012), *RED)
    # In front: one clear lamp, the fang below its outer end, a tall grille that narrows downwards, a dark smile under it.
    p.fill("front", rounded(both_sides([(0.58, 0.672), (0.52, 0.625), (0.43, 0.440), (0.35, 0.345), (0.26, 0.318)]), [0.01, 0.03, 0.1, 0.05, 0.05] +
                            [0.05, 0.05, 0.1, 0.03, 0.01]), *GLOSS)
    for i in range(10):  # The pattern in it: rows of short dashes.
        h = 0.635 - i * 0.034
        half = 0.50 if h > 0.6 else 0.50 - (0.6 - h) * 0.62
        for k in range(int(half / 0.052)):
            a = 0.012 + k * 0.052 + (0.026 if i % 2 else 0)
            if a + 0.028 < half:
                p.line("front", [(a, h), (a + 0.024, h + 0.002)], 0.007, (0xA6, 0xAE, 0xB8), 0.8, strength=0.75)
    plate(p, "front", 0.445)
    p.fill("front", rounded(both_sides([(0.38, 0.292), (0.58, 0.385), (0.76, 0.410), (0.60, 0.325), (0.42, 0.218)]), [0.03, 0.05, 0, 0.05, 0.04] +
                            [0.04, 0.05, 0, 0.05, 0.03]), *DARK, views=["front", "side"])
    p.line("front", [(-0.42, 0.256), (0.42, 0.256)], 0.007, (0x50, 0x56, 0x5E), 0.4, strength=0.7)
    headlight(p, [(31.0, 0.655), (34.5, 0.612), (46, 0.602), (57, 0.628), (65, 0.690), (72, 0.800), (62, 0.787), (50, 0.754), (40, 0.713), (32, 0.680)], 0.010)
    # Mirrors in it, bright above, and a dark lower inner edge.
    p.fill("front corner", rounded([(41, 0.648), (52, 0.652), (60, 0.688), (66, 0.762), (60, 0.772), (49, 0.742), (41, 0.708)], 0.008), (0x86, 0x92, 0xA0), 1.0)
    for bowl in ([(42.6, 0.638), (48.6, 0.638), (49.4, 0.724), (43.0, 0.700)], [(50.0, 0.640), (55.8, 0.656), (57.4, 0.750), (50.8, 0.730)]):
        p.fill("front corner", rounded(bowl, 0.012), (0x5C, 0x66, 0x72), 1.0)
        c = tuple(sum(q[k] for q in bowl) / 4 for k in range(2))
        p.fill("front corner", rounded([(c[0] + (a - c[0]) * 0.72, c[1] + (b - c[1]) * 0.72) for a, b in bowl], 0.010), (0xDC, 0xE4, 0xEC), 1.0, blur=0.004)
    p.line("front corner", [(58.2, 0.662), (60.0, 0.732), (66.0, 0.776)], 0.017, (0xF2, 0xF6, 0xFA), 1.0)
    p.fill("front corner", rounded([(35.5, 0.624), (41, 0.618), (41, 0.686), (35.5, 0.670)], 0.008), (0x3C, 0x44, 0x4E), 1.0, blur=0.003)
    fang = [(57.6, 0.606, 0.022), (55.0, 0.550, 0.028), (51.4, 0.465, 0.028), (47.2, 0.372, 0.020)]
    p.fill("front corner", ribbon(fang, 0.010), *GLOSS, views=["front", "side"])
    p.fill("front corner", ribbon(fang), *LIT, views=["front", "side"])


def paint_megane(shape, p):
    paint_shell(shape, p)
    p.fill("side", under_line(shape, 0.200), *CLAD, views=["side"])
    seam(p, "side", [(1.45, 0.93), (1.38, 0.70), (1.42, 0.25), (2.52, 0.25), (2.56, 0.60), (2.55, 0.96)])
    seam(p, "side", [(2.55, 0.96), (2.56, 0.60), (2.52, 0.25), (3.05, 0.25), (3.22, 0.48), (3.52, 0.78)])
    seam(p, "top", [(0.13, 0.0), (0.17, 0.42), (0.37, 0.665), (0.75, 0.750), (1.25, 0.745)], ["top"], r=0.1)
    crease(p, [(0.75, 0.80), (1.6, 0.835), (2.6, 0.855), (3.5, 0.885), (4.0, 0.905)], 0.4)
    crease(p, [(1.46, 0.385), (2.3, 0.355), (3.1, 0.395)], 0.4)
    handles(p, [(2.21, 0.850), (3.22, 0.875)])
    side_glass(p, [(1.50, 0.990), (2.06, 1.345), (2.55, 1.382), (3.15, 1.360), (3.62, 1.245), (3.74, 1.085), (3.35, 1.010)],
               [(2.51, 2.60, -0.02)], [0.03, 0.10, 0.2, 0.2, 0.08, 0.05, 0.08])
    # The rear window: wide and low, its dark surround runs out to a point at each side.
    screens(p, ((1.27, 0.68), (1.98, 0.555)),
            ([(0.50, 1.330), (0.585, 1.25), (0.655, 1.125), (0.56, 1.092), (0.30, 1.076)], [(0.44, 1.318), (0.50, 1.24), (0.565, 1.135), (0.50, 1.108), (0.28, 1.093)]))
    # Behind: each lamp is wide at the corner and steps up into a thin level arm that reaches for the badge.
    lamp = [(6.0, 0.966), (10.5, 0.920), (25, 0.912), (31, 0.884), (39, 0.832), (46, 0.822), (57, 0.826), (65, 0.850), (64, 0.930), (58, 0.962), (45, 0.969)]
    everywhere = ["rear", "side", "top"]
    p.fill("rear corner", rounded(lamp, [0, 0.4, 2, 2, 2, 1, 1, 1, 1, 1, 1]), (0x3C, 0x05, 0x0B), 0.95, views=everywhere)
    p.fill("rear corner", rounded([(47.2, 0.836), (57, 0.840), (63, 0.860), (62, 0.925), (57, 0.948), (47.2, 0.953)], 0.6), *RED, views=everywhere)
    p.fill("rear corner", rounded([(48.5, 0.872), (56, 0.875), (55, 0.930), (48.5, 0.934)], 0.6), (0x5A, 0x08, 0x10), 0.95, views=["rear", "side"], blur=0.004)
    p.fill("rear corner", rounded([(25, 0.945), (32.5, 0.908), (40, 0.862), (45.6, 0.856), (45.6, 0.950), (33, 0.951)], 0.5), *RED, views=everywhere)
    p.fill("rear corner", rounded([(30.5, 0.938), (34, 0.918), (40.5, 0.880), (45.2, 0.876), (45.2, 0.943), (34, 0.943)], 0.5), (0x86, 0x8A, 0x92), 1.0, views=everywhere)
    p.line("rear corner", [(35.5, 0.918), (44.4, 0.915)], 0.012, (0xE8, 0xEC, 0xF0), 1.0)
    p.line("rear corner", [(46.4, 0.826), (46.4, 0.966)], 0.006, (0x1A, 0x04, 0x07), 0.3)
    light = [(62.6, 0.905, 0.010), (62.4, 0.862, 0.012), (56, 0.843, 0.015), (46, 0.838, 0.016), (39.4, 0.848, 0.016), (32, 0.893, 0.016), (26.5, 0.923, 0.015),
             (21, 0.931, 0.014), (11.5, 0.932, 0.012)]
    p.fill("rear corner", ribbon(light), *RED_LIT, views=everywhere)
    seam(p, "rear", [(-0.755, 0.83), (-0.72, 0.725), (-0.64, 0.690), (0.64, 0.690), (0.72, 0.725), (0.755, 0.83)], everywhere, r=0.05)
    p.fill("rear", rounded(both_sides([(0.125, 0.690), (0.095, 0.668)]), 0.008), (0x3A, 0x3F, 0x47), 0.2)  # The handle.
    # The bumper is hollow around the plate.
    hollow = [(-0.84, 0.488), (-0.47, 0.488), (-0.36, 0.605), (-0.28, 0.628), (0.28, 0.628), (0.36, 0.605), (0.47, 0.488), (0.84, 0.488)]
    p.line("rear", rounded_open(hollow, 0.04), 0.030, (0x7E, 0x86, 0x92), 0.4, ["rear", "side"], blur=0.012, strength=0.65)
    p.line("rear", [(a, b - 0.024) for a, b in rounded_open(hollow, 0.04)], 0.020, (0xFF, 0xFF, 0xFF), 0.6, ["rear", "side"], blur=0.008, strength=0.6)
    plate(p, "rear", 0.545)
    # Below: a grey surround, a dark mesh in its upper part and the dark diffuser under it.
    p.fill("rear", rounded(both_sides([(0.44, 0.338), (0.610, 0.338), (0.735, 0.12)]), 0.03), *SILVER, views=["rear", "side"])
    p.fill("rear", rounded(both_sides([(0.455, 0.332), (0.375, 0.268)]), 0.012), (0x10, 0x12, 0x15), 0.15)
    p.fill("rear", rounded(both_sides([(0.375, 0.248), (0.445, 0.290), (0.560, 0.285), (0.655, 0.12)]), 0.025), *CLAD, views=["rear", "side"])
    for a in (0.12, 0.33):
        p.line("rear", [(a, 0.12), (a, 0.240)], 0.010, (0x3C, 0x41, 0x48), 0.3)
    p.fill("rear", rounded([(0.715, 0.322), (0.845, 0.334), (0.845, 0.262), (0.765, 0.236)], 0.012), *RED, views=["rear", "side"])
    # In front: the grille, slim at the lamps and deep in the middle, with chrome bars.
    face = both_sides([(0.56, 0.722), (0.56, 0.680), (0.42, 0.648), (0.29, 0.552), (0.20, 0.538)])
    p.fill("front", rounded(face, 0.03), *GLOSS, views=["front"])
    for h, half in ((0.692, 0.53), (0.660, 0.44), (0.628, 0.37), (0.596, 0.325), (0.566, 0.28)):
        p.line("front", [(-half, h), (half, h)], 0.009, *CHROME, strength=0.9)
    headlight(p, [(31.5, 0.690), (34.0, 0.650), (46, 0.638), (57, 0.652), (64.8, 0.706), (71.5, 0.788), (60, 0.777), (46, 0.753), (33, 0.717)], 0.010)
    p.line("front corner", curve([(37, 0.726), (47, 0.742), (60, 0.764), (65, 0.766), (60.5, 0.698), (54, 0.668), (47, 0.658)]), 0.009, (0xD2, 0xDA, 0xE3), 1.0)
    for a, h in ((52.6, 0.722), (46.0, 0.710), (39.6, 0.698)):
        p.fill("front corner", rounded([(a - 2.6, h - 0.030), (a + 1.8, h - 0.024), (a + 2.4, h + 0.020), (a - 2.4, h + 0.014)], 0.008), (0x9A, 0xA8, 0xB8), 1.0)
        p.fill("front corner", rounded([(a - 1.7, h - 0.021), (a + 1.2, h - 0.017), (a + 1.6, h + 0.013), (a - 1.6, h + 0.008)], 0.006), (0xEC, 0xF2, 0xF8), 1.0, blur=0.003)
    # The C of light: round the outer end of the lamp and back below it, to a point.
    light = [(73.0, 0.778, 0.012), (69.8, 0.700, 0.022), (65.0, 0.634, 0.026), (57.5, 0.596, 0.024), (50.0, 0.584, 0.015), (44.5, 0.580, 0.004)]
    p.fill("front corner", ribbon(light, 0.012), *GLOSS, views=["front", "side", "top"])
    p.fill("front corner", ribbon(light), *LIT, views=["front", "side", "top"])
    # A wide dark intake and a pocket with a fog lamp at each side.
    p.fill("front", rounded(both_sides([(0.40, 0.440), (0.57, 0.275), (0.50, 0.225)]), 0.03), *DARK)
    for h in (0.27, 0.31, 0.35, 0.39):
        p.line("front", [(-0.42, h), (0.42, h)], 0.007, (0x44, 0x4A, 0x52), 0.4, strength=0.7)
    pocket = rounded([(0.60, 0.432), (0.80, 0.420), (0.83, 0.330), (0.72, 0.285), (0.655, 0.300)], 0.02)
    p.line("front", pocket, 0.022, *CHROME, views=["front", "side"], closed=True)
    p.fill("front", pocket, *DARK, views=["front", "side"])
    for k, colour in ((0.034, (0x9A, 0xA4, 0xB0)), (0.022, (0xE6, 0xEC, 0xF2))):
        p.fill("front", [(0.725 + k * math.cos(t / 5), 0.355 + k * math.sin(t / 5)) for t in range(32)], colour, 1.0, views=["front", "side"])
    plate(p, "front", 0.360)


def paint_kuga(shape, p):
    paint_shell(shape, p)
    p.fill("side", under_line(shape, 0.320), *CLAD, views=["side"])
    arches(shape, p, 0.050, CLAD)
    seam(p, "side", [(1.56, 1.09), (1.47, 0.85), (1.50, 0.36), (2.60, 0.36), (2.66, 0.75), (2.66, 1.13)])
    seam(p, "side", [(2.66, 1.13), (2.66, 0.75), (2.60, 0.36), (3.10, 0.36), (3.30, 0.62), (3.62, 0.95), (3.68, 1.15)])
    seam(p, "top", [(0.13, 0.0), (0.17, 0.42), (0.34, 0.70), (0.80, 0.80), (1.36, 0.785)], ["top"], r=0.1)
    crease(p, [(0.8, 0.985), (1.7, 1.005), (2.8, 1.02), (3.7, 1.05), (4.2, 1.07)], 0.55)
    crease(p, [(1.55, 0.56), (2.4, 0.52), (3.2, 0.57)], 0.5)
    handles(p, [(2.32, 1.005), (3.34, 1.030)])
    side_glass(p, [(1.62, 1.150), (2.16, 1.560), (2.70, 1.605), (3.35, 1.580), (3.86, 1.470), (4.14, 1.285), (3.62, 1.185)],
               [(2.62, 2.71, -0.02), (3.55, 3.62, 0.05)], [0.03, 0.10, 0.2, 0.2, 0.12, 0.03, 0.08], chrome=True)
    screens(p, ((1.38, 0.72), (2.06, 0.595)),
            ([(0.565, 1.575), (0.685, 1.330), (0.665, 1.270), (0.40, 1.258)], [(0.50, 1.545), (0.625, 1.335), (0.615, 1.292), (0.38, 1.278)]))
    # Behind: lamps red outside and along the top, clear inside, tapering inwards.
    everywhere = ["rear", "side", "top"]
    lamp = [(24.0, 1.196), (27.0, 1.150), (35, 1.088), (43, 1.058), (52, 1.040), (62, 1.022), (69, 1.060), (68, 1.140), (62, 1.188), (46, 1.198)]
    p.fill("rear corner", rounded(lamp, 0.8), (0x6A, 0x08, 0x12), 0.95, views=everywhere)
    p.fill("rear corner", rounded([(26.0, 1.188), (28.5, 1.162), (44, 1.158), (50.5, 1.154), (52.5, 1.048), (62, 1.034), (67, 1.066), (66, 1.136), (61, 1.180), (46, 1.190)], 0.6),
           (0xD4, 0x12, 0x20), 0.8, views=everywhere)
    p.line("rear corner", [(29, 1.177), (46, 1.176), (59, 1.170), (62.0, 1.140), (61.4, 1.058)], 0.013, *RED_LIT, views=everywhere)
    p.fill("rear corner", rounded([(29.5, 1.152), (44, 1.148), (49.6, 1.143), (51.0, 1.056), (43.5, 1.070), (36, 1.096)], 0.6), (0xC2, 0xC8, 0xD0), 1.0, views=everywhere)
    p.fill("rear corner", rounded([(35, 1.135), (43.6, 1.133), (43.6, 1.090), (38, 1.103)], 0.4), (0xEE, 0xF1, 0xF4), 1.0, views=["rear"], blur=0.004)
    p.line("rear corner", [(44.4, 1.060), (44.4, 1.196)], 0.006, (0x20, 0x06, 0x0A), 0.3)
    seam(p, "rear", [(-0.745, 1.06), (-0.725, 0.690), (-0.68, 0.650), (0.68, 0.650), (0.725, 0.690), (0.745, 1.06)], everywhere, r=0.05)
    # The tailgate: hollow around the plate, a handle below it.
    p.fill("rear", rounded(both_sides([(0.31, 1.040), (0.52, 0.870), (0.52, 0.835)]), 0.03), (0x05, 0x06, 0x08), 0.5, blur=0.012, strength=0.75)
    p.line("rear", [(-0.70, 0.842), (-0.50, 0.848), (0.50, 0.848), (0.70, 0.842)], 0.034, (0x9A, 0xA8, 0xB8), 0.7, ["rear", "side"], blur=0.014, strength=0.75)
    plate(p, "rear", 0.930)
    p.fill("rear", rounded(both_sides([(0.120, 0.785), (0.150, 0.728)]), 0.015), (0x74, 0x7E, 0x8A), 0.8)
    p.fill("rear", rounded(both_sides([(0.108, 0.777), (0.134, 0.735)]), 0.012), *DARK)
    p.fill("rear corner", rounded([(45.6, 0.650), (55.0, 0.655), (55.0, 0.825), (46, 0.820)], 0.6), *DARK, views=["rear", "side"])
    p.fill("rear corner", rounded([(48.8, 0.662), (54.2, 0.664), (54.6, 0.812), (50.4, 0.810)], 0.4), *RED, views=["rear", "side"])
    p.line("rear corner", [(50.8, 0.674), (52.2, 0.800)], 0.018, (0xE8, 0x1C, 0x28), 0.8, blur=0.004)
    # The bumper is painted, dark only at the bottom.
    p.line("rear", [(-0.86, 0.612), (0.86, 0.612)], 0.050, (0x86, 0x94, 0xA4), 0.8, ["rear", "side"], blur=0.018, strength=0.7)
    p.line("rear", [(-0.80, 0.470), (-0.44, 0.470), (-0.38, 0.440), (0.38, 0.440), (0.44, 0.470), (0.80, 0.470)], 0.014, (0x7C, 0x88, 0x96), 0.8, blur=0.004, strength=0.7)
    p.fill("rear", rounded(both_sides([(0.44, 0.405), (0.90, 0.405), (0.90, 0.18)]), 0.04), *CLAD, views=["rear", "side"])
    # In front: a wide six-sided grille with bright bars.
    p.fill("front", rounded(both_sides([(0.44, 0.850), (0.575, 0.735), (0.400, 0.565)]), 0.05), *CHROME)
    p.fill("front", rounded(both_sides([(0.43, 0.838), (0.555, 0.735), (0.390, 0.578)]), 0.045), *DARK)
    for i, half in enumerate((0.425, 0.475, 0.535, 0.500, 0.455, 0.410)):
        h = 0.805 - i * 0.042
        p.line("front", [(-half, h), (half, h)], 0.011, *CHROME)
    headlight(p, [(32.0, 0.845), (34.5, 0.800), (47, 0.792), (58, 0.822), (66, 0.884), (73.5, 0.982), (60, 0.976), (46, 0.936), (35.5, 0.882)], 0.010)
    p.fill("front corner", rounded([(38, 0.830), (49, 0.830), (59, 0.866), (66.5, 0.945), (59, 0.960), (47, 0.926), (40, 0.894)], 0.010), (0x74, 0x80, 0x8E), 1.0)
    for a, h in ((43.6, 0.866), (50.0, 0.880), (56.8, 0.906)):
        p.fill("front corner", rounded([(a - 2.4, h - 0.032), (a + 2.0, h - 0.024), (a + 2.6, h + 0.026), (a - 2.0, h + 0.014)], 0.008), (0x38, 0x40, 0x4A), 1.0)
        p.fill("front corner", rounded([(a - 1.7, h - 0.024), (a + 1.4, h - 0.018), (a + 1.9, h + 0.017), (a - 1.4, h + 0.008)], 0.006), (0xEA, 0xF0, 0xF6), 1.0, blur=0.003)
    p.fill("front corner", ribbon([(34.5, 0.818, 0.012), (47, 0.808, 0.017), (57.5, 0.836, 0.017), (65.8, 0.898, 0.010)]), *LIT, views=["front", "side", "top"])
    # Small upright lamps low at the sides, a dark lower part with a silver bar.
    fog = [(50.5, 0.650), (55.0, 0.655), (56.6, 0.600), (55.2, 0.500), (53.0, 0.485), (51.8, 0.560)]
    p.fill("front corner", rounded(fog, 0.6), (0x9E, 0xA8, 0xB4), 1.0, views=["front", "side"])
    p.fill("front corner", inset(rounded(fog, 0.6), 0.010), (0xF0, 0xF4, 0xF8), 1.0, views=["front", "side"], blur=0.003)
    p.fill("front", rounded(both_sides([(0.44, 0.500), (0.62, 0.430), (0.80, 0.360), (0.80, 0.20)]), 0.04), *CLAD, views=["front", "side"])
    p.fill("front", rounded(both_sides([(0.42, 0.475), (0.52, 0.375)]), 0.03), *DARK)
    p.line("front", [(-0.56, 0.345), (-0.50, 0.325), (0.50, 0.325), (0.56, 0.345)], 0.022, *CHROME)
    plate(p, "front", 0.530)


def spokes(p, count, width, twin, back, metal=ALLOY):
    """An alloy wheel: a dark dish, bright spokes that widen to the rim, a hub."""
    p.disc(1.0, *TYRE)
    p.disc(0.80, *metal)
    p.disc(0.765, *back)
    for i in range(count):
        a = 90 + 360 * i / count
        for side in ((-1, 1) if twin else (0,)):
            m = a + side * twin
            pts = [(m - width * 1.9, 0.20), (m - width, 0.55), (m - width * 1.15, 0.79), (m + width * 1.15, 0.79), (m + width, 0.55), (m + width * 1.9, 0.20)]
            p.wheel_fill(pts, (0x30, 0x34, 0x3A), 0.2, blur=0.02, strength=0.6)
            p.wheel_fill(pts, *metal)
    p.disc(0.215, *metal)
    p.disc(0.115, (0x3A, 0x3F, 0x46), 0.5)
    for i in range(5):
        a = math.radians(54 + 72 * i)
        x, y = 0.158 * math.cos(a), 0.158 * math.sin(a)
        p.wheel_fill([(math.degrees(math.atan2(y + 0.016 * math.sin(t), x + 0.016 * math.cos(t))),
                       math.hypot(y + 0.016 * math.sin(t), x + 0.016 * math.cos(t))) for t in range(7)], (0x2A, 0x2D, 0x32), 0.2)


PAINTERS = {
    "car-peugeot-208-ii": (paint_208, dict(count=5, width=7.5, twin=11, back=((0x0A, 0x0B, 0x0D), 0.1), metal=((0x3C, 0x40, 0x47), 0.6))),
    "car-renault-megane-iv": (paint_megane, dict(count=5, width=5.5, twin=13, back=((0x15, 0x17, 0x1A), 0.15))),
    "car-ford-kuga-iii": (paint_kuga, dict(count=5, width=6.0, twin=14, back=((0x0E, 0x10, 0x13), 0.15))),
}


def best_view(normals):
    """Which flat view of the car a triangle takes its paint from: the one it faces most."""
    a, _, c = (sum(n[i] for n in normals) / 3 for i in range(3))
    b = sum(abs(n[1]) for n in normals) / 3
    scores = {"side": b * 1.05, "top": c * 1.0, "rear": a * 1.5, "front": -a * 1.5}
    return max(scores, key=scores.get)


def add_body(shape, p, mesh):
    car = shape.car
    pts, quads = body_grid(shape, 80, 12, 21)
    normals = [shape.normal(q) for q in pts]
    r = car["wheel_r"]
    big = r + car["arch"]
    inner = car["half"] - car["tyre_w"] - 0.10
    axles = (car["front_axle"], car["front_axle"] + car["wheelbase"])
    dark = p.swatch(*DARK)
    lip_colour = p.swatch(*(CLAD if car["paint"] is BLACK else car["paint"]))
    edges = {s: [] for s in axles}
    for a, b, c, d in quads:
        if math.dist(pts[a], pts[c]) < math.dist(pts[b], pts[d]):
            halves = ((a, b, c), (a, c, d))
        else:
            halves = ((a, b, d), (b, c, d))
        for tri in halves:
            corners = [(pts[i], normals[i]) for i in tri]
            if min(q[0][1] for q in corners) > inner:
                for s in axles:
                    corners, edge = outside_circle(corners, (s, r), big)
                    if len(edge) == 2:
                        edges[s].append(edge)
                    if len(corners) < 3:
                        break
            if len(corners) < 3:
                continue
            flat = sum(n[2] for _, n in corners) > 0.75 * len(corners)
            view = next((v for v in CORNERS if p.in_corner(v, [q[0] for q in corners], flat)), None)
            view = view or p.zone(corners) or best_view([q[1] for q in corners[:3]])
            mesh.polygon([(q, n, p.uv(view, q)) for q, n in corners])
    for s in axles:
        for edge in edges[s]:
            # A rounded lip, then the dark inside of the arch.
            def inwards(q):
                return unit((s - q[0], 0.0, r - q[2]))
            outer = [q for q, _ in edge]
            lip = [(q[0] + inwards(q)[0] * 0.014, q[1] - 0.014, q[2] + inwards(q)[2] * 0.014) for q in outer]
            deep = [(q[0], inner, q[2]) for q in lip]
            soft = [unit(tuple(u + v for u, v in zip(n, inwards(q)))) for q, n in edge]
            mesh.polygon([(outer[0], edge[0][1], lip_colour), (outer[1], edge[1][1], lip_colour), (lip[1], soft[1], lip_colour), (lip[0], soft[0], lip_colour)])
            mesh.polygon([(lip[0], inwards(lip[0]), dark), (lip[1], inwards(lip[1]), dark), (deep[1], inwards(lip[1]), dark), (deep[0], inwards(lip[0]), dark)])
        low = shape.floor(s) + 0.01
        disc = [(s + big * math.cos(i * math.pi / 8), inner, max(low, r + big * math.sin(i * math.pi / 8))) for i in range(16)]
        mesh.polygon([(q, (0.0, 1.0, 0.0), dark) for q in disc])


def add_wheels(shape, p, mesh):
    car = shape.car
    r, w = car["wheel_r"], car["tyre_w"]
    sides = 36
    tyre = p.swatch(*TYRE)
    # (radius as a part of r, depth from the outer face, from the inside out); the face takes the wheel picture.
    tread = [(0.90, w), (0.985, w * 0.93), (1.0, w * 0.75), (1.0, w * 0.22), (0.985, 0.022), (0.955, 0.006), (0.90, 0.0)]
    face = [(0.90, 0.0), (0.82, 0.004), (0.785, 0.010), (0.72, 0.030), (0.30, 0.024), (0.17, 0.016), (0.0, 0.016)]
    for s in (car["front_axle"], car["front_axle"] + car["wheelbase"]):
        x = shape.hit((s, 0.0, 2 * r + car["arch"] + 0.03), (s, 1.3, 2 * r + car["arch"] + 0.03))[1] - 0.022
        for profile, pictured in ((tread, False), (face, True)):
            bend = []
            for i, (q, d) in enumerate(profile):
                q0, d0 = profile[max(0, i - 1)]
                q1, d1 = profile[min(len(profile) - 1, i + 1)]
                n = math.hypot((q1 - q0) * r, d1 - d0) or 1.0
                bend.append((-(d1 - d0) / n * (1 if q1 <= q0 else -1), (q0 - q1) * r / n))  # radial, outward
            for i in range(sides):
                for (q0, d0), (q1, d1), n0, n1 in zip(profile, profile[1:], bend, bend[1:]):
                    ring = []
                    for (q, d), (nr, nx), k in (((q0, d0), n0, i), ((q0, d0), n0, i + 1), ((q1, d1), n1, i + 1), ((q1, d1), n1, i)):
                        a = 2 * math.pi * k / sides
                        c, t = math.cos(a), math.sin(a)
                        ring.append(((s + c * q * r, x - d, r + t * q * r), unit((c * nr, nx + 1e-6, t * nr)),
                                     p.wheel_uv(a, q) if pictured else tyre))
                    mesh.polygon(ring if q1 > 0 else ring[:3])


def blob(mesh, center, radii, power, colour_of, rows=9, cols=14, bend=None):
    """A rounded box, from a ball for power 1 to a box towards 0."""
    def rounded_power(v):
        return math.copysign(abs(v) ** power, v)

    def at(i, j):
        a, b = math.pi * (i / rows - 0.5), 2 * math.pi * j / cols
        q = (rounded_power(math.cos(a)) * rounded_power(math.cos(b)), rounded_power(math.cos(a)) * rounded_power(math.sin(b)),
             rounded_power(math.sin(a)))
        q = bend(q) if bend else q
        return tuple(c + e * t for c, e, t in zip(center, radii, q))

    grid = [[at(i, j) for j in range(cols)] for i in range(rows + 1)]

    def normal(i, j):
        if i in (0, rows):
            return (0.0, 0.0, -1.0 if i == 0 else 1.0)
        u = sub(grid[i][(j + 1) % cols], grid[i][j - 1])
        v = sub(grid[i + 1][j], grid[i - 1][j])
        n = unit((u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]))
        return n if sum(a * (b - c) for a, b, c in zip(n, grid[i][j], center)) > 0 else tuple(-a for a in n)

    normals = [[normal(i, j) for j in range(cols)] for i in range(rows + 1)]
    for i in range(rows):
        for j in range(cols):
            k = (j + 1) % cols
            cell = [(i, j), (i, k), (i + 1, k), (i + 1, j)]
            middle = tuple(sum(grid[a][b][c] for a, b in cell) / 4 for c in range(3))
            uv = colour_of(tuple((m - c) / e for m, c, e in zip(middle, center, radii)))
            mesh.polygon([(grid[a][b], normals[a][b], uv) for a, b in cell])


def add_lip(shape, p, mesh):
    """The spoiler over the rear window: a thin wing that carries on the line of the roof."""
    car = shape.car
    s0, s1, thick = car["spoiler"]
    paint, gloss = p.swatch(*car["paint"]), p.swatch(*GLOSS)
    # Its outer end is where the roof turns down.
    half = next(x / 100 for x in range(90, 0, -1) if shape.value(s0, x / 100, shape.roof(s0) - 0.055) < 0)
    columns = []
    count = 14
    for i in range(count + 1):
        u = i / count
        x = half * math.sin(u * math.pi / 2)
        fade = math.sqrt(max(0.0, 1.0 - u ** 6))  # Round ends.
        end = s0 + 0.03 + (s1 - 0.20 * x * x - s0 - 0.03) * (0.25 + 0.75 * fade)
        t = thick * (0.15 + 0.85 * fade)

        def top(s):
            q = shape.hit((s0, x, 1.0), (s0, x, 2.0))[2]
            return q + (shape.roof(s) - shape.roof(s0)) + 0.004
        line = [(s, top(s)) for s in (s0 + (end - t * 0.5 - s0) * k / 5 for k in range(6))]
        cs, ch = end - t * 0.5, top(end - t * 0.5) - t * 0.5
        line += [(cs + math.cos(a) * t * 0.5, ch + math.sin(a) * t * 0.5) for a in (math.radians(d) for d in (60, 30, 0, -30, -60, -90))]
        line.append((s0 + 0.02, ch - t * 0.35))
        columns.append([(s, x, h) for s, h in line])
    rows = len(columns[0])

    def normal(i, j):
        a, b = columns[max(0, i - 1)][j], columns[min(count, i + 1)][j]
        c, d = columns[i][max(0, j - 1)], columns[i][min(rows - 1, j + 1)]
        u, v = sub(b, a), sub(d, c)
        n = unit((u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]))
        n = tuple(-e for e in n)
        return unit((n[0], 0.0, n[2])) if i == 0 else n
    for i in range(count):
        for j in range(rows - 1):
            colour = paint if j < rows - 4 else gloss
            mesh.polygon([(columns[a][b], normal(a, b), colour) for a, b in ((i, j), (i, j + 1), (i + 1, j + 1), (i + 1, j))])


def add_extras(shape, p, mesh):
    car = shape.car
    paint, gloss, glass = p.swatch(*car["paint"]), p.swatch(*GLOSS), p.swatch(*GLASS)
    # Door mirrors: a rounded shell, flat behind where the glass is, on a dark foot.
    s, h = car["mirror"]
    x0 = shape.hit((s, 0.0, h), (s, 1.3, h))[1]

    def flat_back(q):
        return (q[0] * (0.42 if q[0] > 0 else 1.0), q[1], q[2] * (1.0 - 0.18 * q[1]))

    def shell(q):
        if q[0] > 0.34 and abs(q[1]) < 0.80 and abs(q[2]) < 0.74:
            return glass
        return gloss if q[2] < car["mirror_split"] else paint
    blob(mesh, (s, x0 + 0.150, h + 0.075), (0.095, 0.115, 0.075), 0.62, shell, 10, 16, flat_back)
    blob(mesh, (s + 0.005, x0 + 0.03, h + 0.018), (0.050, 0.09, 0.022), 0.8, lambda q: gloss, 4, 8)
    if "rails" in car:
        a, b, x = car["rails"]
        roof = [shape.hit((a + (b - a) * i / 10, x, 1.2), (a + (b - a) * i / 10, x, 2.0)) for i in range(11)]
        chrome = p.swatch((0x9E, 0xA5, 0xAE), 0.8)
        lift = [0.0, 0.026, 0.034] + [0.036] * 5 + [0.034, 0.026, 0.0]
        rings = []
        for q, up in zip(roof, lift):
            rings.append([((q[0], q[1] + 0.017 * math.cos(t * math.pi / 4), q[2] + up + 0.014 * math.sin(t * math.pi / 4)),
                           (0.0, math.cos(t * math.pi / 4), math.sin(t * math.pi / 4)), chrome) for t in range(8)])
        for u, v in zip(rings, rings[1:]):
            for t in range(8):
                mesh.polygon([u[t], v[t], v[(t + 1) % 8], u[(t + 1) % 8]])


def add_fin(shape, p, mesh):
    s = shape.car["fin"]
    top = shape.hit((s, 0.0, 1.0), (s, 0.0, 2.0))[2]
    colour = p.swatch(*(GLOSS if shape.car["paint"] is WHITE else BLACK))
    blob(mesh, (s, 0.0, top), (0.085, 0.020, 0.055), 1.0, lambda q: colour, 6, 10,
         lambda q: (q[0] + 0.5 * max(0.0, q[2]), q[1], q[2]))


def add_tail(shape, p, mesh):
    """What is not the same on both sides or lies on the middle line: exhaust pipes and the brake light of the spoiler."""
    car = shape.car
    bright, dark, red = p.swatch(*CHROME), p.swatch(*DARK), p.swatch(*RED_LIT)
    count = 20
    for x, h, a, b in car["exhausts"]:
        # As far out as the bumper reaches anywhere around the pipe, so that it hides nothing of the rim.
        s = max(shape.hit((shape.length - 1.0, abs(x) + i * a, h + k * b), (shape.length + 0.4, abs(x) + i * a, h + k * b))[0]
                for i in (-1, 0, 1) for k in (-1, 0, 1))
        # (how large, how far out, the normal to the side and backwards, colour) from the bumper over the rim into the pipe
        rings = [(1.0, -0.12, 1.0, 0.0), (1.0, 0.012, 1.0, 0.0), (0.94, 0.020, 0.3, 1.0), (0.80, 0.016, -0.6, 1.0), (0.78, 0.004, -1.0, 0.0)]

        def at(ring, i):
            k, out, side, back = ring
            t = 2 * math.pi * i / count
            c, d = (math.copysign(abs(math.cos(t)) ** 0.8, math.cos(t)), math.copysign(abs(math.sin(t)) ** 0.8, math.sin(t)))
            return (s + out, x + a * k * c, h + b * k * d), unit((back, side * c, side * d))
        for r0, r1 in zip(rings, rings[1:]):
            for i in range(count):
                mesh.polygon([(*at(r, k), bright) for r, k in ((r0, i), (r0, i + 1), (r1, i + 1), (r1, i))])
        inner = (*rings[-1][:2], 0.0, 1.0)
        mesh.polygon([(*at(inner, i), dark) for i in range(count)])
    s0, s1, thick = car["spoiler"]
    s = s1 - thick * 0.35
    top = shape.hit((s0, 0.0, 1.0), (s0, 0.0, 2.0))[2] + shape.roof(s) - shape.roof(s0) + 0.004
    blob(mesh, (s, 0.0, top - thick * 0.55), (thick * 0.42, 0.15, 0.010), 0.6, lambda q: red, 4, 12)


def to_marker(car, p):
    """Car space (s back from the nose, x right, h up, metres) to marker space."""
    s, x, h = p
    return (x * SCALE, (car["length"] * (1 - ORIGIN) - s) * SCALE, -h * SCALE)


def write_obj(path, car, mesh):
    lines = ["# Generated by tools/python/night3d/generate_cars.py - do not edit."]
    tables = ({}, {}, {})
    faces = []

    def number(kind, value):
        return tables[kind].setdefault(value, len(tables[kind]) + 1)
    for tri in mesh.tris:
        points = [tuple(round(v, 4) + 0.0 for v in to_marker(car, q)) for q, _, _ in tri]
        if len(set(points)) < 3:
            continue
        ids = [(number(0, q), number(1, (round(uv[0], 4), round(uv[1], 4))),
                number(2, tuple(round(c, 3) + 0.0 for c in unit((n[1], -n[0], -n[2]))))) for q, (_, n, uv) in zip(points, tri)]
        # Marker space is a mirror image of car space (s runs backwards), which turns the winding over.
        faces.append((ids[0], ids[2], ids[1]))
    lines += ["v %g %g %g" % v for v in tables[0]]
    lines += ["vt %g %g" % v for v in tables[1]]
    lines += ["vn %g %g %g" % v for v in tables[2]]
    lines += ["f " + " ".join("%d/%d/%d" % c for c in face) for face in faces]
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    return len(faces)


def footprint(shape, count=64):
    """The outline of the car from above, counter-clockwise from the right-hand side, in marker space."""
    out = []
    length = shape.length
    for i in range(count):
        a = 2 * math.pi * i / count
        core = (min(max(length / 2 - math.sin(a) * length, 0.75), length - 0.75), 0.0)
        best = None
        for h in (0.45, 0.6, 0.75):
            d = (-math.sin(a), abs(math.cos(a)))
            q = shape.hit((core[0], 0.0, h), (core[0] + d[0] * 1.5, d[1] * 1.5, h))
            if q and (best is None or math.dist(q[:2], core) > math.dist(best[:2], core)):
                best = q
        x, y, _ = to_marker(shape.car, (best[0], math.copysign(best[1], math.cos(a)), 0.0))
        out.append((x, y))
    return out


def write_shadow(path, shape):
    """The light around the car on the ground. The app draws its thin outline (where the intensity is over 0.7) and its
    halo (all of it) with this one mesh, enlarged by kOutlineScale of arrow3d.cpp."""
    enlarged = 1.2
    line = footprint(shape)
    n = len(line)

    def moved(i, by):
        (x0, y0), (x1, y1) = line[i - 1], line[(i + 1) % n]
        k = math.hypot(x1 - x0, y1 - y0)
        return ((line[i][0] + (y1 - y0) / k * by) / enlarged, (line[i][1] - (x1 - x0) / k * by) / enlarged)
    rings = [([moved(i, by) for i in range(n)], u)
             for by, u in ((0.0, 1.0), (0.035, 0.7), (0.13, 0.46), (0.25, 0.24), (0.37, 0.08), (0.50, 0.0))]
    center = (0.0, (max(y for _, y in line) + min(y for _, y in line)) / 2 / enlarged)
    tris = []
    for i in range(n):
        j = (i + 1) % n
        tris.append(((center, 1.0), (rings[0][0][j], 1.0), (rings[0][0][i], 1.0)))
        for (inner, u), (outer, v) in zip(rings, rings[1:]):
            tris.append(((inner[i], u), (inner[j], u), (outer[i], v)))
            tris.append(((inner[j], u), (outer[j], v), (outer[i], v)))
    points, levels = {}, {}
    faces = []
    for tri in tris:
        ids = [(points.setdefault("%.4f %.4f 0" % (p[0] + 0.0, p[1] + 0.0), len(points) + 1),
                levels.setdefault("%g 0" % u, len(levels) + 1)) for p, u in tri]
        faces.append("f " + " ".join("%d/%d/1" % c for c in ids))
    lines = ["# Generated by tools/python/night3d/generate_cars.py - do not edit."]
    lines += ["v " + v for v in points] + ["vt " + v for v in levels] + ["vn 0 0 -1"] + faces
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def build(name):
    shape = Shape(CARS[name])
    paint = Paint(shape)
    painter, wheel = PAINTERS[name]
    painter(shape, paint)
    spokes(paint, **wheel)
    mesh = Mesh()
    add_body(shape, paint, mesh)
    add_wheels(shape, paint, mesh)
    add_extras(shape, paint, mesh)
    add_lip(shape, paint, mesh)
    mesh.mirror()
    add_fin(shape, paint, mesh)
    add_tail(shape, paint, mesh)
    return shape, mesh, paint


def make(name, out=OUT):
    shape, mesh, paint = build(name)
    count = write_obj(os.path.join(out, name + ".obj"), shape.car, mesh)
    write_shadow(os.path.join(out, name + "-shadow.obj"), shape)
    paint.image.save(os.path.join(out, name + ".png"), optimize=True)
    print(f"{name}: {count} triangles")


def main():
    for name in sys.argv[1:] or CARS:
        make(name)


if __name__ == "__main__":
    main()

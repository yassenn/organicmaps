#!/usr/bin/env python3
"""The road signs of the app, drawn once and written everywhere they are needed.

Every sign is drawn here by us, after the shapes and colours that the sign rules prescribe: the Spanish
catalogue (Reglamento General de Circulacion, annex I) and the Moroccan order 2805-14. No picture is copied.
Letters come from Overpass, a road sign typeface under the SIL Open Font License.

  python3 tools/python/scar_road_signs.py --font Overpass[wght].ttf

writes
  data/styles/default/{light,dark}/symbols/scar-sign-*.svg      the map's symbols (generate_symbols.sh)
  android/libs/hazards/src/main/res/drawable/scar_sign_*.xml    cards, lists and the car screen
and, with --atlas, puts the map's symbols into data/symbols/*/*/symbols.{png,xml} without the Qt build.
Needs fonttools; --atlas also needs Pillow and resvg-py.
"""
import argparse
import io
import math
import re
from pathlib import Path

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parents[2]
RED, BLACK, WHITE = "#D8141C", "#1A1A1A", "#FFFFFF"
YELLOW, ORANGE, BLUE = "#FFC20E", "#F58220", "#0B4DA2"
FONT_WEIGHT = 800


# ---- Shapes: (path data, fill, stroke, stroke width) on a 100 x 100 grid.

def fill(d, colour):
    return d, colour, None, 0


def line(d, colour, width):
    return d, None, colour, width


def circle(x, y, r):
    return f"M{x - r:g},{y:g}a{r:g},{r:g} 0 1,0 {2 * r:g},0a{r:g},{r:g} 0 1,0 {-2 * r:g},0Z"


def box(x, y, w, h, r=0):
    if not r:
        return f"M{x:g},{y:g}h{w:g}v{h:g}h{-w:g}Z"
    return (f"M{x + r:g},{y:g}h{w - 2 * r:g}a{r:g},{r:g} 0 0,1 {r:g},{r:g}v{h - 2 * r:g}a{r:g},{r:g} 0 0,1 {-r:g},{r:g}"
            f"h{2 * r - w:g}a{r:g},{r:g} 0 0,1 {-r:g},{-r:g}v{2 * r - h:g}a{r:g},{r:g} 0 0,1 {r:g},{-r:g}Z")


def arc(x, y, r, a0, a1):
    p = [(x + r * math.cos(math.radians(a)), y + r * math.sin(math.radians(a))) for a in (a0, a1)]
    return f"M{p[0][0]:.2f},{p[0][1]:.2f}A{r:g},{r:g} 0 0,1 {p[1][0]:.2f},{p[1][1]:.2f}"


_TOKEN = re.compile(r"[A-Za-z]|-?\d*\.?\d+")
_ARGS = dict(M=2, L=2, H=1, V=1, C=6, Q=4, A=7, Z=0)


def moved(shapes, scale, dx, dy):
    """The shapes at another place and size."""
    out = []
    for d, f, s, w in shapes:
        tokens, path, i, cmd = _TOKEN.findall(d), "", 0, ""
        while i < len(tokens):
            if tokens[i].isalpha():
                cmd = tokens[i]
                i += 1
            elif cmd in "Mm":  # Further points of a move are lines.
                cmd = "L" if cmd == "M" else "l"
            n = _ARGS[cmd.upper()]
            v = [float(t) for t in tokens[i:i + n]]
            i += n
            ox, oy = (dx, dy) if cmd.isupper() else (0, 0)
            if cmd.upper() == "H":
                v = [v[0] * scale + ox]
            elif cmd.upper() == "V":
                v = [v[0] * scale + oy]
            elif cmd.upper() == "A":
                v = [v[0] * scale, v[1] * scale, v[2], v[3], v[4], v[5] * scale + ox, v[6] * scale + oy]
            else:
                v = [t * scale + (oy if k % 2 else ox) for k, t in enumerate(v)]
            path += cmd + " ".join(f"{t:.2f}".rstrip("0").rstrip(".") for t in v)
        out.append((path, f, s, w * scale))
    return out


class Letters:
    def __init__(self, path):
        font = TTFont(path)
        self.font = instantiateVariableFont(font, {"wght": FONT_WEIGHT}) if "fvar" in font else font
        self.glyphs, self.cmap = self.font.getGlyphSet(), self.font.getBestCmap()
        self.cap = self.font["OS/2"].sCapHeight

    def text(self, s, cx, base, height, colour):
        """[s] centred on [cx], standing on [base], its capitals [height] tall."""
        k = height / self.cap
        width = sum(self.glyphs[self.cmap[ord(c)]].width for c in s) * k
        x, pen = cx - width / 2, SVGPathPen(self.glyphs, ntos=lambda v: f"{v:.2f}".rstrip("0").rstrip("."))
        for c in s:
            glyph = self.glyphs[self.cmap[ord(c)]]
            glyph.draw(TransformPen(pen, (k, 0, 0, -k, x, base)))
            x += glyph.width * k
        return fill(pen.getCommands(), colour)


# ---- Plates.

def round_sign():
    return [fill(circle(50, 50, 49), WHITE), fill(circle(50, 50, 47), RED), fill(circle(50, 50, 35), WHITE)]


def _triangle(m, r):
    """Point-up triangle, [m] inside the outer one, with corners of radius [r]."""
    pts = [(50, 5 + 2 * m), (98 - 1.732 * m, 92 - m), (2 + 1.732 * m, 92 - m)]
    d = ""
    for i, p in enumerate(pts):
        a, b = pts[i - 1], pts[(i + 1) % 3]
        for q in (a, b):
            n = math.dist(p, q)
            t = 1.732 * r / n
            x, y = p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t
            d += (f"{'L' if d else 'M'}{x:.2f},{y:.2f}" if q is a else f"A{r:g},{r:g} 0 0,1 {x:.2f},{y:.2f}")
    return d + "Z"


def triangle(ground=WHITE):
    return [fill(_triangle(0, 7), WHITE), fill(_triangle(1.8, 6), RED), fill(_triangle(10.5, 2), ground)]


def board(x, y, w, h, ground=WHITE, edge=BLACK, rim=WHITE):
    return [fill(box(x, y, w, h, 6), rim), fill(box(x + 1.5, y + 1.5, w - 3, h - 3, 5), edge),
            fill(box(x + 4, y + 4, w - 8, h - 8, 3), ground)]


def stretch_plate(y):
    """Under a sign: it holds for a stretch of road."""
    return [fill(box(26, y, 48, 17, 3), WHITE), fill(box(27.2, y + 1.2, 45.6, 14.6, 2.4), BLACK),
            fill(box(29, y + 3, 42, 11, 1.4), WHITE),
            line(f"M38,{y + 8.5}H62", BLACK, 2.8),
            fill(f"M31.5,{y + 8.5}L39,{y + 4.2}V{y + 12.8}ZM68.5,{y + 8.5}L61,{y + 4.2}V{y + 12.8}Z", BLACK)]


# ---- Pictures, each drawn at a size of its own and put in place with moved().

def car_front(c, light=WHITE):
    """40 wide, 34 tall."""
    return [fill("M8,2C9,0.7 10,0 12,0H28C30,0 31,0.7 32,2L36.5,12C39,13 40,15 40,18V28H0V18C0,15 1,13 3.5,12Z", c),
            fill("M11.5,4H28.5L32,12H8Z", light), fill(box(2, 27, 8, 7, 1.5) + box(30, 27, 8, 7, 1.5), c),
            fill(circle(7, 19, 2.8) + circle(33, 19, 2.8), light), fill(box(14, 18, 12, 2.4), light)]


def truck_side(c, light=WHITE):
    """Drives to the left; 60 wide, 28 tall."""
    return [fill("M17,0H60V22H17ZM15,5V22H1C0.4,22 0,21.6 0,21V14L4.5,6.2C5,5.4 5.6,5 6.6,5Z", c),
            fill("M6.8,7.2H12.5V13H3.6Z", light),
            fill(circle(9, 22.5, 6.6) + circle(49, 22.5, 6.6), light), fill(circle(9, 22.5, 5) + circle(49, 22.5, 5), c)]


def motorbike(c, light=WHITE):
    """Seen from the front with its rider; 16 wide, 34 tall."""
    return [fill(circle(8, 4.2, 4.2), c), fill("M4,9H12L16,18L13.6,19.4L11.5,16V24H4.5V16L2.4,19.4L0,18Z", c),
            fill(box(5.6, 22, 4.8, 12, 2.4), c), fill(circle(8, 19, 2.3), light)]


def car_side(c, light=WHITE):
    """Drives to the left; 44 wide, 17 tall."""
    return [fill("M12,1.5C13,0.5 14,0 15.5,0H31C33,0 34,0.5 35,2L38.5,6.5L42.5,7.5C43.5,7.8 44,8.5 44,9.5V13.5H0V10"
                 "C0,8.5 0.8,7.6 2.2,7.3L7.5,6.3Z", c),
            fill("M14.2,2H20.5V6.3H9.8ZM22.5,2H31C32,2 32.6,2.4 33,3L35.3,6.3H22.5Z", light),
            fill(circle(9.5, 13, 5) + circle(34.5, 13, 5), light), fill(circle(9.5, 13, 3.8) + circle(34.5, 13, 3.8), c)]


def cyclist(c, light=WHITE):
    """Drives to the left; 30 wide, 21 tall."""
    return [line(circle(6, 15, 5), c, 1.9), line(circle(24, 15, 5), c, 1.9), fill(circle(11.5, 2.7, 2.7), c),
            line("M12,6.5L19,7L22,10.5", c, 3.4), line("M12.5,7.5L10,11.5L7,11", c, 1.8),
            line("M21.5,10.5L16,12.5L17,17.5", c, 2.4)]


def watched_traffic(c, ground=WHITE):
    """What the Spanish boards show to the right of the waves: a car, a truck and a cyclist, one above the other."""
    return moved(car_side(c, ground), 0.82, 53, 22.5) + moved(truck_side(c, ground), 0.76, 45, 39) + \
        moved(cyclist(c, ground), 0.85, 57, 61.5)


def waves(c, x, y, scale=1.0):
    """A radar's waves, going to the right."""
    r = [fill(circle(0, 0, 3.6), c)]
    r += [line(arc(0, 0, k, -42, 42), c, 3.4) for k in (10, 17.5, 25)]
    return moved(r, scale, x, y)


def worker():
    return [fill(circle(46, 33.5, 5.6), BLACK),
            line("M42.5,43L35.5,58", BLACK, 10.5),                       # back
            line("M36.5,60L43.5,69L41,82", BLACK, 6.2),                 # front leg
            line("M34.5,60L31,71L24.5,82", BLACK, 6.2),                 # back leg
            line("M44,44L52,54.5L46.5,61", BLACK, 4.8),                 # arms
            line("M41,53L63.5,72", BLACK, 3),                           # shovel
            fill("M60.6,68.6L69,72.4L64.5,77.5Z", BLACK),
            fill("M58,83C60,77 64,73.5 69,71.5C74,70.6 79,77 82,83Z", BLACK)]


def rocks():
    return [fill("M36,40L41,52L38,58L45,66L43,73L52,83H22V79C27,62 30,50 36,40Z", BLACK),
            fill("M49,46L55,44L58,49L54,54L49,52Z", BLACK), fill("M55,59L62,57L66,63L61,69L55,66Z", BLACK),
            fill("M63,75L72,73L77,79L74,83H62L60,79Z", BLACK), fill("M46.5,57.5L50.5,56.5L52,60L48.5,62Z", BLACK)]


def cctv(c):
    """A watching camera on its arm, 60 wide."""
    return [fill("M10.4,6.2L50,17.6L45.6,33L6,21.6C4.6,21.2 3.8,19.8 4.2,18.4L7.2,8C7.6,6.6 9,5.8 10.4,6.2Z", c),
            fill("M52.5,20.5L60,22.7L57.2,32.5L49.7,30.3Z", c),
            line("M26,28L22,42H6", c, 5), line("M4,32V52", c, 6)]


def motorway():
    """Two carriageways running to the horizon under a bridge, white on blue (S-1)."""
    return [fill(box(12, 2, 76, 96, 6), WHITE), fill(box(14, 4, 72, 92, 5), "#0B4DA2"),
            fill("M40,16H47.5L44.5,84H25ZM52.5,16H60L75,84H55.5Z", WHITE),
            fill(box(20, 36, 60, 11), "#0B4DA2"), fill(box(20, 38.5, 60, 5.5), WHITE)]


def town():
    """A town begins: its outline in black on white."""
    return board(3, 18, 94, 64) + [fill(
        "M12,72V52L19,45L26,52V58H30V42H42V50L48,26L54,50V46L62,38L70,46V56H74V49L81,43L88,49V72Z", BLACK)]


# ---- Signs. name: (width, height, shapes); the map draws 100 units as MAP_DP.

def signs(letters):
    s = {}
    s["closure"] = [fill(circle(50, 50, 49), WHITE), fill(circle(50, 50, 47), RED), fill(box(16, 40.5, 68, 19), WHITE)]
    s["roadworks"] = triangle(YELLOW) + moved(worker(), 0.78, 10.5, 16.5)
    s["hazard"] = triangle() + [fill("M44.6,41a5.4,5.4 0 0,1 10.8,0L53,64a3,3 0 0,1 -6,0Z", BLACK),
                                fill(circle(50, 74.6, 5), BLACK)]
    s["danger_zone"] = moved(s["hazard"], 0.84, 8, -4) + stretch_plate(77)
    s["traffic_jam"] = triangle() + moved(car_front(BLACK), 0.5, 40, 35) + _over(car_front(BLACK), 0.62, 34, 48) + \
        _over(car_front(BLACK), 0.78, 40, 58)
    s["accident"] = triangle() + _overturned()
    s["obstacle"] = triangle() + rocks()
    s["weather"] = triangle() + moved(car_front(BLACK), 0.86, 32.8, 54) + [
        fill("".join(circle(x, y, 1.9) for x, y in
                     ((50, 28), (44, 36), (55, 37), (39, 46), (50, 46), (61, 46), (45, 41), (56, 29.5 + 22))), BLACK)]
    s["police"] = round_sign() + [fill(box(17, 45.5, 66, 9), BLACK), letters.text("POLICE", 50, 40.5, 11, BLACK),
                                  letters.text("STOP", 50, 71, 11.5, BLACK)]
    s["truck_limit"] = round_sign() + moved(truck_side(BLACK), 0.95, 21.5, 37)
    # Truck limits on the map, which can't draw the number; the cards draw these signs with it (RoadSignDrawable).
    up, left = "M41,16.5H59L50,29.5ZM41,83.5H59L50,70.5Z", "M16.5,41V59L28.5,50ZM83.5,41V59L71.5,50Z"
    s["max_height"] = round_sign() + [fill(up, BLACK), letters.text("m", 50, 60, 26, BLACK)]
    s["max_width"] = round_sign() + [fill(left, BLACK), letters.text("m", 50, 60, 26, BLACK)]
    s["max_length"] = round_sign() + moved(truck_side(BLACK), 0.8, 26, 26) + [
        fill("M19,68L29,61.5V74.5ZM81,68L71,61.5V74.5ZM28,66.2H72V69.8H28Z", BLACK)]
    s["max_weight"] = round_sign() + [letters.text("t", 50, 67, 38, BLACK)]
    s["max_axle_weight"] = round_sign() + [letters.text("t", 50, 47, 24, BLACK), fill(
        "M32,55H40V64H44A6.5,6.5 0 0,1 56,64H60V55H68V78H60V69H56A6.5,6.5 0 0,1 44,69H40V78H32Z", BLACK)]
    s["surveillance"] = [fill(box(8, 2, 84, 96, 6), WHITE), fill(box(9.8, 3.8, 80.4, 92.4, 5), BLACK),
                         fill(box(12.6, 6.6, 74.8, 86.8, 3), "#FFD400")] + moved(cctv(BLACK), 1.05, 16, 22)

    # Speed checks: Spain S-991a, white with black (motorways have it in blue, S-991b); Morocco's panel 482,
    # white between two blue bands.
    plain, blue = board(3, 16, 94, 68), board(3, 16, 94, 68, BLUE, WHITE, BLUE)
    s["radar_es"] = plain + waves(BLACK, 14, 50, 1.05) + watched_traffic(BLACK)
    s["radar_es_motorway"] = blue + waves(WHITE, 14, 50, 1.05) + watched_traffic(WHITE, BLUE)
    moroccan = [fill(box(3, 5, 94, 90, 6), WHITE), fill(box(4.6, 6.6, 90.8, 86.8, 5), BLUE),
                fill(box(4.6, 29, 90.8, 42), WHITE)] + arabic_radar(50, 12) + \
        [letters.text("RADAR", 50, 88.5, 13, WHITE)] + waves(BLUE, 15, 50, 0.92) + moved(car_front(BLUE), 0.98, 46, 33.5)
    s["radar_ma"] = moroccan
    # Checks are likely on this stretch: the orange Spanish board for watched stretches; Morocco's panel with the plate.
    s["possible_radar_es"] = board(3, 14, 94, 72, ORANGE) + waves(BLACK, 14, 50, 0.95) + \
        moved(car_front(BLACK, ORANGE), 0.62, 44, 52) + moved(truck_side(BLACK, ORANGE), 0.62, 47, 26) + \
        moved(motorbike(BLACK, ORANGE), 0.72, 76, 48)
    s["possible_radar_ma"] = moved(moroccan, 0.8, 10, -3) + stretch_plate(77)
    s["red_light_camera"] = plain + [fill(box(8, 21, 19, 58, 6), BLACK), fill(box(10, 23, 15, 54, 4.5), WHITE),
        fill(circle(17.5, 32.5, 6.3), RED)] + [line(circle(17.5, y, 5.6), BLACK, 1.8) for y in (50, 67.5)] + \
        moved(waves(BLACK, 0, 0)[1:], 0.72, 25, 50) + watched_traffic(BLACK)
    s["motorway"], s["town"] = motorway(), town()
    return s


def _over(shapes, k, x, y):
    """In front of what is there already: with a thin white edge."""
    return [(d, None, WHITE, 3.2) for d, f, _, _ in moved(shapes[:1], k, x, y)] + moved(shapes, k, x, y)


def _overturned():
    """A car lying on its nose, as on P-32."""
    c, n = math.cos(math.radians(62)), math.sin(math.radians(62))

    def turned(points):
        return [(50 + x * c - y * n, 60 + x * n + y * c) for x, y in points]

    def poly(points):
        return "M" + "L".join(f"{x:.2f},{y:.2f}" for x, y in turned(points)) + "Z"

    wheels = turned([(-11, 7.5), (11.5, 7.5)])
    return [line(poly([(-19, 6), (-19, -1.5), (-13, -3.5), (-7.5, -10.5), (6, -10.5), (11.5, -3.5), (19, -1), (19.5, 6)]),
                 BLACK, 2.4),
            fill(poly([(-19, 6), (-19, -1.5), (-13, -3.5), (-7.5, -10.5), (6, -10.5), (11.5, -3.5), (19, -1), (19.5, 6)]),
                 BLACK),
            fill(poly([(-9.5, -3.6), (-5.8, -8), (-1.6, -8), (-1.6, -3.6)]), WHITE),
            fill(poly([(0.8, -3.6), (0.8, -8), (4.8, -8), (8.2, -3.6)]), WHITE),
            fill("".join(circle(round(x, 2), round(y, 2), 6) for x, y in wheels), WHITE),
            fill("".join(circle(round(x, 2), round(y, 2), 4.6) for x, y in wheels), BLACK)]


def arabic_radar(cx, y):
    """The word radar in Arabic, right to left: ra, alif, dal, alif, ra. None of these letters joins the next."""
    c, w = WHITE, 3.2
    ra = "M{0},{1}C{2},{3} {4},{5} {6},{7}"

    def _ra(x):
        return line(ra.format(x, y + 6, x + 1.2, y + 10.5, x - 2.4, y + 13.2, x - 7, y + 13.2), c, w)

    def _alif(x):
        return line(f"M{x},{y - 2}V{y + 9.5}", c, w)

    dal = line(f"M{cx - 1},{y + 1.5}C{cx + 4.5},{y + 5} {cx + 4},{y + 9.5} {cx - 0.5},{y + 9.5}H{cx - 5}", c, w)
    return [_ra(cx + 19), _alif(cx + 9.6), dal, _alif(cx - 10.4), _ra(cx - 14)]


# ---- Output.

MAP_DP = 36
MAP_NAME = "scar-sign-"
NOT_ON_MAP = {"motorway", "town"}
ONLY_ON_MAP = ("truck_limit", "max_height", "max_width", "max_length", "max_weight", "max_axle_weight")


def svg(shapes, dp):
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{dp}" height="{dp}" viewBox="0 0 100 100">']
    for d, f, s, w in shapes:
        paint = f'fill="{f}"' if f else (f'fill="none" stroke="{s}" stroke-width="{w:.2f}" '
                                         'stroke-linecap="round" stroke-linejoin="round"')
        out.append(f'<path {paint} d="{d}"/>')
    return "\n".join(out) + "\n</svg>\n"


def vector(shapes, name):
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           f"<!-- Road sign {name}, written by tools/python/scar_road_signs.py: change it there. -->",
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"', '  android:width="40dp"',
           '  android:height="40dp"', '  android:viewportWidth="100"', '  android:viewportHeight="100">']
    for d, f, s, w in shapes:
        out.append("  <path")
        if f:
            out.append(f'    android:fillColor="{f}"')
        else:
            out += [f'    android:strokeColor="{s}"', f'    android:strokeWidth="{w:.2f}"',
                    '    android:strokeLineCap="round"', '    android:strokeLineJoin="round"']
        out.append(f'    android:pathData="{d}" />')
    return "\n".join(out) + "\n</vector>\n"


SYMBOL = re.compile(r'<symbol minX="(\d+)" maxY="(\d+)" name="([^"]+)" minY="(\d+)" maxX="(\d+)"/>')
# Pixels per dp of each atlas, as in tools/unix/generate_symbols.sh.
DENSITY = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "6plus": 43 / 18, "xxhdpi": 3.0, "xxxhdpi": 64 / 18}


def free_spot(used, cell):
    for y in range(0, used.height - cell + 1, 2):
        x = 0
        while x <= used.width - cell:
            taken = used.crop((x, y, x + cell, y + cell)).getbbox()
            if taken is None:
                return x + 1, y + 1
            x += taken[2]  # Nothing fits before the last taken pixel.
    return None


def patch_atlas(folder, all_shapes):
    import resvg_py
    from PIL import Image, ImageDraw
    xml_path, png_path = folder / "symbols.xml", folder / "symbols.png"
    size = round(MAP_DP * DENSITY[folder.parent.name])
    atlas = Image.open(png_path).convert("RGBA")
    xml = xml_path.read_text()
    kept = []
    for m in SYMBOL.finditer(xml):
        rect = (int(m[1]), int(m[4]), int(m[5]), int(m[2]))
        if m[3].startswith(MAP_NAME) or (m[3].startswith("scar-hazard-") and m[3] != "scar-hazard-bridge_height"):
            atlas.paste((0, 0, 0, 0), rect)
            xml = xml.replace(m[0], "", 1)
        else:
            kept.append(rect)
    xml = re.sub(r"\n +(?=\n)", "", xml)

    def taken():
        mask = atlas.split()[-1].point(lambda v: 255 if v else 0)
        for x0, y0, x1, y1 in kept:
            ImageDraw.Draw(mask).rectangle((x0 - 1, y0 - 1, x1, y1), fill=255)
        return mask

    used, added = taken(), []
    for name, shapes in sorted(all_shapes.items()):
        spot = free_spot(used, size + 2)
        if spot is None:
            grown = Image.new("RGBA", (atlas.width, atlas.height * 2), (0, 0, 0, 0))
            grown.paste(atlas, (0, 0))
            xml = re.sub(rf'(<file [^>]*height="){atlas.height}"', rf'\g<1>{grown.height}"', xml)
            atlas = grown
            used = taken()
            spot = free_spot(used, size + 2)
        x, y = spot
        atlas.paste(Image.open(io.BytesIO(bytes(resvg_py.svg_to_bytes(svg_string=svg(shapes, size))))).convert("RGBA"), spot)
        kept.append((x, y, x + size, y + size))
        ImageDraw.Draw(used).rectangle((x - 1, y - 1, x + size, y + size), fill=255)
        added.append(f'  <symbol minX="{x}" maxY="{y + size}" name="{MAP_NAME}{name}" minY="{y}" maxX="{x + size}"/>\n')
    atlas.save(png_path, optimize=True)
    xml_path.write_text(xml.replace(" </file>", "".join(added) + " </file>", 1))
    print(folder.relative_to(ROOT), atlas.size, size, "px,", len(added), "signs")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--font", required=True, help="Overpass, variable or static")
    parser.add_argument("--atlas", action="store_true")
    args = parser.parse_args()
    drawn = signs(Letters(args.font))
    for name, shapes in drawn.items():
        for theme in ("light", "dark") if name not in NOT_ON_MAP else ():
            (ROOT / f"data/styles/default/{theme}/symbols/{MAP_NAME}{name}.svg").write_text(svg(shapes, MAP_DP))
        if name not in ONLY_ON_MAP:
            (ROOT / f"android/libs/hazards/src/main/res/drawable/scar_sign_{name}.xml").write_text(vector(shapes, name))
    if args.atlas:
        for folder in sorted((ROOT / "data/symbols").glob("*/*")):
            if (folder / "symbols.xml").exists():
                patch_atlas(folder, {k: v for k, v in drawn.items() if k not in NOT_ON_MAP})


if __name__ == "__main__":
    main()

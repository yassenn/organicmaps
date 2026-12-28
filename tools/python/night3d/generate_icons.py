#!/usr/bin/env python3
"""Draws a few icons into their own small skin: the traffic light of the "3D night driving look" and
the marks of ferries and of unknown vehicles on public transport routes.

Writes data/symbols/<density>/{dark,light}/night3d-symbols.{png,xml}. The main atlases (made by the
Qt skin generator) are not touched. Both themes get the same file because a skin is loaded for every
style; only the night3d styles refer to the traffic light. Needs Pillow.
"""

import os

from PIL import Image, ImageDraw

SYMBOLS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../data/symbols")
NAME = "night3d-traffic-light"
# Same scales as tools/unix/generate_symbols.sh.
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "6plus": 2.4, "xxhdpi": 3.0, "xxxhdpi": 3.5}
WIDTH, HEIGHT = 14, 26  # At mdpi.
PAD = 2  # Transparent pixels around, as in the main atlases.
SS = 8  # Supersampling.

OUTLINE = "#F2F7FF"
HOUSING = "#0B1428"
LAMPS = (("#FF3B3B", 6.0), ("#FFC21A", 13.0), ("#2BE37A", 20.0))


# White marks on the circle of the line's color, see kTransitSymbols. Same sizes as transit_bus-s and -m.
TRANSIT_SIZES = {"s": 9, "m": 11}
TRANSIT_BOX = 24  # The coordinates below are those of ic_20px_route_planning_{ferry,transit_other}.xml.
FERRY = (((6, 5), (11, 5), (11, 7.5), (6, 7.5)), ((3.5, 11.5), (3.5, 9), (14, 9), (16, 11.5)),
         ((1.5, 13), (22.5, 13), (20.3, 19.5), (3.7, 19.5)))


def draw_transit(kind, scale, size):
    side = round(size * scale)
    k = side * SS / TRANSIT_BOX
    mask = Image.new("L", (side * SS, side * SS), 0)
    d = ImageDraw.Draw(mask)
    if kind == "ferry":
        for polygon in FERRY:
            d.polygon([(x * k, y * k) for x, y in polygon], fill=255)
    else:
        for r, fill in ((9, 255), (6, 0), (3, 255)):
            d.ellipse([c * k for c in (12 - r, 12 - r, 12 + r, 12 + r)], fill=fill)
    img = Image.new("RGBA", (side, side), (255, 255, 255, 0))
    img.putalpha(mask.resize((side, side), Image.LANCZOS))
    return img


def draw(scale):
    w, h = round(WIDTH * scale), round(HEIGHT * scale)
    k = scale * SS
    img = Image.new("RGBA", (w * SS, h * SS), (242, 247, 255, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((0, 0, w * SS - 1, h * SS - 1), radius=4.6 * k, fill=OUTLINE)
    b = 1.3 * k
    d.rounded_rectangle((b, b, w * SS - 1 - b, h * SS - 1 - b), radius=3.4 * k, fill=HOUSING)
    for color, cy in LAMPS:
        r = 2.9
        d.ellipse([c * k for c in (WIDTH / 2 - r, cy - r, WIDTH / 2 + r, cy + r)], fill=color)
    return img.resize((w, h), Image.LANCZOS)


def main():
    for density, scale in DENSITIES.items():
        icons = [(NAME, draw(scale))]
        for kind in ("ferry", "other"):
            for suffix, size in TRANSIT_SIZES.items():
                icons.append((f"transit_{kind}-{suffix}", draw_transit(kind, scale, size)))
        # One row is enough for so few icons.
        width = sum(icon.width + 2 * PAD for _, icon in icons)
        height = max(icon.height + 2 * PAD for _, icon in icons)
        side = 32
        while side < max(width, height):
            side *= 2
        skin = Image.new("RGBA", (side, side), (0, 0, 0, 0))
        symbols, x = "", 0
        for name, icon in icons:
            w, h = icon.width + 2 * PAD, icon.height + 2 * PAD
            skin.paste(icon, (x + PAD, PAD))
            symbols += f'  <symbol minX="{x}" maxY="{h}" name="{name}" minY="0" maxX="{x + w}"/>\n'
            x += w
        xml = f'<!DOCTYPE skin>\n<root>\n <file width="{side}" height="{side}">\n{symbols} </file>\n</root>\n'
        for theme in ("dark", "light"):
            base = os.path.join(SYMBOLS, density, theme, "night3d-symbols")
            skin.save(base + ".png", optimize=True)
            with open(base + ".xml", "w", encoding="utf-8") as f:
                f.write(xml)


if __name__ == "__main__":
    main()

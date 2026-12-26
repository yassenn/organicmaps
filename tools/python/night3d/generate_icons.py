#!/usr/bin/env python3
"""Draws the traffic light icon of the "3D night driving look" into its own small skin.

Writes data/symbols/<density>/{dark,light}/night3d-symbols.{png,xml}. The main atlases (made by the
Qt skin generator) are not touched. Both themes get the same file because a skin is loaded for every
style; only the night3d styles refer to the icon. Needs Pillow.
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
        icon = draw(scale)
        w, h = icon.width + 2 * PAD, icon.height + 2 * PAD
        side = 32
        while side < max(w, h):
            side *= 2
        skin = Image.new("RGBA", (side, side), (0, 0, 0, 0))
        skin.paste(icon, (PAD, PAD))
        xml = (f'<!DOCTYPE skin>\n<root>\n <file width="{side}" height="{side}">\n'
               f'  <symbol minX="0" maxY="{h}" name="{NAME}" minY="0" maxX="{w}"/>\n </file>\n</root>\n')
        for theme in ("dark", "light"):
            base = os.path.join(SYMBOLS, density, theme, "night3d-symbols")
            skin.save(base + ".png", optimize=True)
            with open(base + ".xml", "w", encoding="utf-8") as f:
                f.write(xml)


if __name__ == "__main__":
    main()

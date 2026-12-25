#!/usr/bin/env python3
"""Pack the Scar hazard glyphs that are newer than the last full atlas run into the
prebuilt symbol atlases (data/symbols/<density>/<light|dark>/symbols.png + .xml).

The regular path is tools/unix/generate_symbols.sh (skin_generator_tool, needs a Qt
desktop build). Until that runs again, this script draws each glyph here (the same
geometry as its SVG in data/styles/default/*/symbols/), sizes it like the existing
scar-hazard-* glyphs of that density, and drops it into free atlas space without
moving any existing symbol. Re-running is a no-op for glyphs already packed.

  python3 tools/python/scar_hazard_glyphs.py            # patch every atlas
  python3 tools/python/scar_hazard_glyphs.py --svg      # also (re)write the SVG sources
"""
import argparse
import math
import os
import re

from PIL import Image, ImageChops, ImageDraw

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
REFERENCE = "scar-hazard-police"  # size template per density
SS = 16  # supersampling factor


def _danger_zone(d, s):
    """Zone ring with an exclamation mark: 'danger zone', not a device position."""
    c, r, w = 12 * s, 9 * s, 2.2 * s
    d.ellipse((c - r, c - r, c + r, c + r), outline=255, width=round(w))
    d.rounded_rectangle((11 * s, 6.5 * s, 13 * s, 13.5 * s), radius=s, fill=255)
    d.ellipse((12 * s - 1.3 * s, 16.5 * s - 1.3 * s, 12 * s + 1.3 * s, 16.5 * s + 1.3 * s), fill=255)


def _surveillance(d, s):
    """Eye: watched road (CCTV / number-plate readers), unlike the speed-camera glyph."""
    n = 64
    top = [(2 + 20 * i / n, 12 - 6.5 * math.sin(math.pi * i / n)) for i in range(n + 1)]
    bottom = [(2 + 20 * i / n, 12 + 6.5 * math.sin(math.pi * i / n)) for i in range(n, -1, -1)]
    d.line([(x * s, y * s) for x, y in top + bottom + top[:1]], fill=255, width=round(2 * s), joint="curve")
    d.ellipse((12 * s - 3.4 * s, 12 * s - 3.4 * s, 12 * s + 3.4 * s, 12 * s + 3.4 * s), fill=255)


def _possible_radar(d, s):
    """Question mark between two radar waves: radar checks are possible on this stretch."""
    c, r, w = 12 * s, 10 * s, round(2.2 * s)
    for a in (-40, 140):
        d.arc((c - r - w / 2, c - r - w / 2, c + r + w / 2, c + r + w / 2), a, a + 80, fill=255, width=w)
    q = 3.2 * s
    d.arc((c - q - w / 2, 8.5 * s - q - w / 2, c + q + w / 2, 8.5 * s + q + w / 2), 180, 450, fill=255, width=w)
    d.rectangle((c - w / 2, 10.6 * s, c + w / 2, 14 * s), fill=255)
    d.ellipse((c - 1.4 * s, 17.3 * s - 1.4 * s, c + 1.4 * s, 17.3 * s + 1.4 * s), fill=255)


GLYPHS = {
    "scar-hazard-danger_zone": _danger_zone,
    "scar-hazard-surveillance": _surveillance,
    "scar-hazard-possible_radar": _possible_radar,
}

SVGS = {
    "scar-hazard-danger_zone": (
        '<circle cx="12" cy="12" r="9" fill="none" stroke="#FFFFFF" stroke-width="2.2"/>'
        '<rect x="11" y="6.5" width="2" height="7" rx="1" fill="#FFFFFF"/>'
        '<circle cx="12" cy="16.5" r="1.3" fill="#FFFFFF"/>'),
    "scar-hazard-surveillance": (
        '<path d="M2 12Q12 -1 22 12Q12 25 2 12z" fill="none" stroke="#FFFFFF" stroke-width="2"/>'
        '<circle cx="12" cy="12" r="3.4" fill="#FFFFFF"/>'),
    "scar-hazard-possible_radar": (
        '<path d="M4.34 5.57a10 10 0 0 0 0 12.86M19.66 5.57a10 10 0 0 1 0 12.86'
        'M8.8 8.5a3.2 3.2 0 1 1 3.2 3.2V14" fill="none" stroke="#FFFFFF" stroke-width="2.2"/>'
        '<circle cx="12" cy="17.3" r="1.4" fill="#FFFFFF"/>'),
}


def render(name, size):
    """White glyph on transparent, `size` px square, 24-unit design grid."""
    big = size * SS
    scale = big / 24.0
    mask = Image.new("L", (big, big), 0)
    GLYPHS[name](ImageDraw.Draw(mask), scale)
    mask = mask.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (255, 255, 255, 0))
    out.putalpha(mask)
    return out


_SYM = re.compile(r'<symbol minX="(\d+)" maxY="(\d+)" name="([^"]+)" minY="(\d+)" maxX="(\d+)"/>')


def patch_atlas(folder):
    xml_path, png_path = os.path.join(folder, "symbols.xml"), os.path.join(folder, "symbols.png")
    xml = open(xml_path, encoding="utf-8").read()
    rects = {m[3]: (int(m[1]), int(m[2]), int(m[4]), int(m[5]))
             for m in _SYM.finditer(xml)}
    # rects[name] = (minX, maxY, minY, maxX)
    ref = rects[REFERENCE]
    size = ref[3] - ref[0]
    todo = [n for n in GLYPHS if n not in rects]
    if not todo:
        return 0
    atlas = Image.open(png_path).convert("RGBA")
    W, H = atlas.size
    used = Image.new("L", (W, H), 0)
    ud = ImageDraw.Draw(used)
    for minx, maxy, miny, maxx in rects.values():
        ud.rectangle((minx - 2, miny - 2, maxx + 1, maxy + 1), fill=255)
    used = ImageChops.lighter(used, atlas.split()[-1])
    ud = ImageDraw.Draw(used)  # later reservations must mark the merged mask
    added = []
    for name in todo:
        spot = None
        need = size + 4
        for y in range(H - need, -1, -2):
            for x in range(0, W - need + 1, 2):
                if used.crop((x, y, x + need, y + need)).getbbox() is None:
                    spot = (x + 2, y + 2)
                    break
            if spot:
                break
        if spot is None:
            raise SystemExit(f"{folder}: no free {need}px square left for {name}")
        atlas.paste(render(name, size), spot)
        ud.rectangle((spot[0] - 2, spot[1] - 2, spot[0] + size + 1, spot[1] + size + 1), fill=255)
        added.append(f'  <symbol minX="{spot[0]}" maxY="{spot[1] + size}" name="{name}" '
                     f'minY="{spot[1]}" maxX="{spot[0] + size}"/>\n')
    atlas.save(png_path, optimize=True)
    xml = xml.replace(" </file>", "".join(added) + " </file>", 1)
    with open(xml_path, "w", encoding="utf-8") as f:
        f.write(xml)
    return len(added)


def write_svgs():
    for style in ("light", "dark"):
        for name, body in SVGS.items():
            path = os.path.join(ROOT, "data", "styles", "default", style, "symbols", name + ".svg")
            with open(path, "w", encoding="utf-8") as f:
                f.write('<?xml version="1.0" encoding="UTF-8"?>\n<svg xmlns="http://www.w3.org/2000/svg" '
                        f'width="20" height="20" viewBox="0 0 24 24">\n <title>{name}</title>\n {body}\n</svg>\n')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--svg", action="store_true")
    a = ap.parse_args()
    if a.svg:
        write_svgs()
    base = os.path.join(ROOT, "data", "symbols")
    for density in sorted(os.listdir(base)):
        for style in ("light", "dark"):
            folder = os.path.join(base, density, style)
            if os.path.exists(os.path.join(folder, "symbols.xml")):
                print(density, style, "added", patch_atlas(folder))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Adds the Scar closure and roadworks glyphs to the prebuilt symbol atlases.

The usual path is tools/unix/generate_symbols.sh, which needs Qt 6 and optipng.
This draws the same two shapes as data/styles/default/*/symbols/scar-hazard-
{closure,roadworks}.svg straight into every data/symbols/<density>/<theme>
atlas, in a free spot, sized like the other scar-hazard glyphs. Running it
twice is a no-op. A later full regeneration replaces it with the same shapes.

Usage: python3 tools/python/scar_add_atlas_glyphs.py [repo root]
"""
import re
import sys
from pathlib import Path

from PIL import Image, ImageDraw

SUPERSAMPLE = 8
# Shapes in the 24x24 viewBox of the SVGs: white fill, holes cut out (even-odd).
GLYPHS = {
    'scar-hazard-closure': {
        'fill': [('ellipse', (2, 2, 22, 22))],
        'holes': [('polygon', [(6, 10.5), (18, 10.5), (18, 13.5), (6, 13.5)])],
    },
    'scar-hazard-roadworks': {
        'fill': [('polygon', [(10.5, 3), (13.5, 3), (18.3, 19), (21, 19), (21, 21), (3, 21), (3, 19), (5.7, 19)])],
        'holes': [('polygon', [(9.4, 8), (14.6, 8), (15.2, 10), (8.8, 10)]),
                  ('polygon', [(7.9, 13), (16.1, 13), (16.7, 15), (7.3, 15)])],
    },
}
REFERENCE = 'scar-hazard-police'
SYMBOL_RE = re.compile(r'<symbol minX="(\d+)" maxY="(\d+)" name="([^"]+)" minY="(\d+)" maxX="(\d+)"/>')


def render(glyph, size):
    """The glyph centred in a size x size cell, 2 px margin each side like the SVG export."""
    big = size * SUPERSAMPLE
    margin = 2 * SUPERSAMPLE
    scale = (big - 2 * margin) / 24.0
    def tr(p):
        return (margin + p[0] * scale, margin + p[1] * scale)
    img = Image.new('RGBA', (big, big), (255, 255, 255, 0))
    draw = ImageDraw.Draw(img)
    for colour, shapes in (((255, 255, 255, 255), glyph['fill']), ((255, 255, 255, 0), glyph['holes'])):
        for kind, data in shapes:
            if kind == 'ellipse':
                x0, y0 = tr(data[:2])
                x1, y1 = tr(data[2:])
                draw.ellipse((x0, y0, x1, y1), fill=colour)
            else:
                draw.polygon([tr(p) for p in data], fill=colour)
    return img.resize((size, size), Image.LANCZOS)


def free_spot(rects, alpha, size):
    """Top-left of the first size x size cell clear of every listed symbol and every drawn pixel."""
    mask = alpha.point(lambda v: 255 if v else 0)
    draw = ImageDraw.Draw(mask)
    for a, b, c, e in rects:
        draw.rectangle((a - 1, c - 1, e + 1, b + 1), fill=255)
    for y in range(0, mask.height - size, 4):
        for x in range(0, mask.width - size, 4):
            if mask.crop((x, y, x + size, y + size)).getbbox() is None:
                return x, y
    raise SystemExit('no free spot of %d px' % size)


def patch(folder):
    xml_path = folder / 'symbols.xml'
    png_path = folder / 'symbols.png'
    xml = xml_path.read_text()
    symbols = {m.group(3): (int(m.group(1)), int(m.group(2)), int(m.group(4)), int(m.group(5)))
               for m in SYMBOL_RE.finditer(xml)}
    ref = symbols[REFERENCE]
    size = ref[3] - ref[0]
    atlas = Image.open(png_path).convert('RGBA')
    changed = False
    for name, glyph in GLYPHS.items():
        if name in symbols:
            continue
        rects = [(a, b, c, e) for a, b, c, e in symbols.values()]
        x, y = free_spot(rects, atlas.getchannel('A'), size)
        atlas.alpha_composite(render(glyph, size), (x, y))
        line = '  <symbol minX="%d" maxY="%d" name="%s" minY="%d" maxX="%d"/>\n' % (x, y + size, name, y, x + size)
        xml = xml.replace(' </file>', line + ' </file>', 1)
        symbols[name] = (x, y + size, y, x + size)
        changed = True
    if changed:
        atlas.save(png_path, optimize=True)
        xml_path.write_text(xml)
    return changed


def main():
    root = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).resolve().parents[2])
    for folder in sorted((root / 'data' / 'symbols').glob('*/*')):
        if (folder / 'symbols.xml').exists():
            print(folder.relative_to(root), 'patched' if patch(folder) else 'already has the glyphs')


if __name__ == '__main__':
    main()

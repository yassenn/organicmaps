#!/usr/bin/env python3
"""Contrast check for the "3D driving look".

Reads the shared palette and the packed vehicle/default styles and prints the WCAG contrast
ratio (1..21) and, for colours that must not be mixed up, the CIE76 colour difference (dE).
Exits with 1 when any pair is below its minimum.
"""

import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../..")
VAR = re.compile(r"^@([\w-]+):\s*(#[0-9A-Fa-f]{6});", re.M)
NAMED = re.compile(r"^\s+([\w-]+)-color:\s*(#[0-9A-Fa-f]{6});", re.M)


def read(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as f:
        return f.read()


def rgb(color):
    return [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]


def linear(color):
    return [c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in rgb(color)]


def contrast(a, b):
    lum = sorted(sum(k * c for k, c in zip((0.2126, 0.7152, 0.0722), linear(x))) for x in (a, b))
    return (lum[1] + 0.05) / (lum[0] + 0.05)


def lab(color):
    r, g, b = linear(color)
    xyz = ((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047, 0.2126 * r + 0.7152 * g + 0.0722 * b,
           (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883)
    x, y, z = (v ** (1 / 3) if v > 0.008856 else 7.787 * v + 16 / 116 for v in xyz)
    return 116 * y - 16, 500 * (x - y), 200 * (y - z)


def delta_e(a, b):
    return sum((p - q) ** 2 for p, q in zip(lab(a), lab(b))) ** 0.5


def main():
    v = dict(VAR.findall(read("data/styles/night3d/palette.mapcss")))
    n = dict(NAMED.findall(read("data/styles/vehicle/night3d/style.mapcss")))
    ground, building = v["background"], v["building0"]
    route, red, yellow = n["Route"], n["RouteTrafficG1"], n["RouteTrafficG3"]
    # Raw colours of map/route_highlights.cpp, the same in every style: roadworks and "Possible radar" zones.
    orange, purple = "#FF7A00", "#AB47FF"

    checks = []  # (kind, name, a, b, minimum)
    checks.append(("contrast", "building / ground", building, ground, 2.0))
    for road in ("trunk0", "primary0", "secondary0", "residential"):
        checks.append(("contrast", f"{road} / ground", v[road], ground, 3.0))
        checks.append(("contrast", f"{road} / building", v[road], building, 1.5))
        checks.append(("contrast", f"route / {road}", route, v[road], 1.5))
    checks.append(("contrast", "route / its outline", route, n["RouteOutline"], 3.0))
    for name, color in (("red band", red), ("orange roadworks", orange), ("yellow jam", yellow),
                        ("purple possible radar", purple)):
        checks.append(("contrast", f"{name} / ground", color, ground, 3.0))
    for label in ("label_dark", "label_medium", "label_light", "city_label", "poi_label", "housenumber",
                  "water_label", "park_label"):
        checks.append(("contrast", f"{label} / halo", v[label], v["label_halo_medium"], 4.5))
    checks.append(("contrast", "shield text / shield", v["shield_text"], v["shield"], 4.5))
    checks.append(("contrast", "water label / water", v["water_label"], v["water"], 4.5))
    checks.append(("contrast", "park label / park", v["park_label"], v["green5"], 4.5))
    hazards = {k: c for k, c in n.items() if k.startswith("ScarHazard")}
    assert hazards
    for name, color in hazards.items():
        checks.append(("contrast", f"{name} / ground", color, ground, 3.0))
        checks.append(("contrast", f"{name} / building", color, building, 2.0))

    # Day: 3D buildings are put on the light ground at 70%, see FrontendRenderer::Render3dLayer.
    d = dict(VAR.findall(read("data/styles/vehicle/light/colors.mapcss")))
    d.update(VAR.findall(read("data/styles/day3d/buildings.mapcss")))
    seen = "#" + "".join(f"{round((0.7 * b + 0.3 * g) * 255):02X}"
                         for b, g in zip(rgb(d["day_building"]), rgb(d["background"])))
    checks.append(("contrast", "day: building / ground", seen, d["background"], 1.8))
    checks.append(("contrast", "day: building edge / building", d["day_building_border"], d["day_building"], 1.8))
    checks.append(("contrast", "day: building label / building", d["building_label"], seen, 3.0))

    lines = {"route": route, "red band": red, "orange roadworks": orange, "yellow jam": yellow,
             "purple possible radar": purple}
    names = list(lines)
    for i, a in enumerate(names):
        for b in names[i + 1:]:
            checks.append(("dE", f"{a} vs {b}", lines[a], lines[b], 30.0))
    for name, color in hazards.items():
        checks.append(("dE", f"{name} vs route", color, route, 20.0))

    failed, lowest = 0, {}
    for kind, name, a, b, minimum in checks:
        value = contrast(a, b) if kind == "contrast" else delta_e(a, b)
        ok = value >= minimum
        failed += not ok
        lowest[kind] = min(lowest.get(kind, (value, name)), (value, name))
        print(f"{'ok  ' if ok else 'FAIL'} {kind:8} {value:6.2f} (min {minimum:g})  {name}  {a} {b}")
    for kind, (value, name) in lowest.items():
        print(f"Lowest {kind}: {value:.2f} ({name})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

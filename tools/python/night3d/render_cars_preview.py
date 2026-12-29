#!/usr/bin/env python3
"""Pictures of the marker cars for the app's settings, from the meshes and textures of generate_cars.py.

    python3 tools/python/night3d/render_cars_preview.py

Writes car_preview_*.webp (the car on a transparent ground, seen from behind and above as while navigating) and
car_preview_*_halo.webp (how strong the halo is, in the alpha channel) to the app's drawable-nodpi. The place and the
scale of the car in them are known to CarPreview.kt. The shading is that of libs/shaders/GL/arrow3d_textured.fsh.glsl.
Takes about a minute. Needs Pillow.
"""

import math
import os

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SYMBOLS = os.path.join(HERE, "../../../data/symbols/default")
OUT = os.path.join(HERE, "../../../android/app/src/main/res/drawable-nodpi")
CARS = {"car-peugeot-208-ii": "car_preview_208", "car-renault-megane-iv": "car_preview_megane",
        "car-ford-kuga-iii": "car_preview_kuga"}

SCALE = 180  # Pixels a unit of the mesh.
WIDTH, HEIGHT = 2.7, 3.8  # Of the picture, in units of the mesh.
ORIGIN = (1.35, 2.35)  # The GPS position in it, from its left top corner.
ELEVATION = math.radians(50)
FINER = 2

LIGHT = (-0.349, -0.299, -0.888)
SKY = (0.90, 0.96, 1.04)
# See arrow3d.cpp.
OUTLINE_SCALE, HALO_LIFTS, HALO_OPACITY = 1.2, (0.0, 0.25, 0.51), 0.62


def read_obj(path):
    v, vt, vn, faces = [], [], [], []
    with open(path, encoding="utf-8") as f:
        for line in f:
            kind, *rest = line.split()
            if kind == "f":
                faces.append([tuple(int(i) - 1 for i in c.split("/")) for c in rest])
            elif kind in ("v", "vt", "vn"):
                {"v": v, "vt": vt, "vn": vn}[kind].append(tuple(map(float, rest)))
    return v, vt, vn, faces


def project(p, k):
    """To pixels and the distance from the eye."""
    x, y, z = p
    c, s = math.cos(ELEVATION), math.sin(ELEVATION)
    return (ORIGIN[0] + x) * k, (ORIGIN[1] - (y * s - z * c)) * k, y * c + z * s


def step(a, b, x):
    t = min(max((x - a) / (b - a), 0.0), 1.0)
    return t * t * (3 - 2 * t)


def covered(corners, width, height):
    """Pixels of a triangle and their weights."""
    (x0, y0, _), (x1, y1, _), (x2, y2, _) = corners
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return
    for py in range(max(0, int(min(y0, y1, y2))), min(height - 1, int(max(y0, y1, y2))) + 1):
        for px in range(max(0, int(min(x0, x1, x2))), min(width - 1, int(max(x0, x1, x2))) + 1):
            x, y = px + 0.5, py + 0.5
            b = ((x - x0) * (y2 - y0) - (x2 - x0) * (y - y0)) / area
            c = ((x1 - x0) * (y - y0) - (x - x0) * (y1 - y0)) / area
            if b >= 0 and c >= 0 and b + c <= 1:
                yield py * width + px, 1 - b - c, b, c


def shade(texel, n):
    size = math.sqrt(sum(c * c for c in n)) or 1.0
    n = [c / size for c in n]
    view = (0.0, -math.cos(ELEVATION), -math.sin(ELEVATION))
    facing = sum(a * b for a, b in zip(n, view))
    mirrored = [2 * facing * a - b for a, b in zip(n, view)]
    light = 0.48 + 0.14 * (0.5 - 0.5 * n[2]) + 0.40 * max(sum(a * b for a, b in zip(n, LIGHT)) * 0.75 + 0.25, 0.0)
    sky = 0.22 + 0.40 * step(-0.45, 0.10, -mirrored[2]) + 0.38 * step(0.2, 1.0, -mirrored[2])
    alpha = min(texel[3] / 255 / 0.9, 1.0)
    light += (1.0 - light) * max(texel[3] / 255 - 0.9, 0.0) / 0.1
    gloss = alpha * (0.10 + 0.80 * (1 - max(facing, 0.0)) ** 4)
    sun = 0.6 * alpha * max(sum(a * b for a, b in zip(mirrored, LIGHT)), 0.0) ** 70
    return tuple(min(255, round(255 * (t / 255 * light * (1 - gloss) + s * sky * gloss + sun)))
                 for t, s in zip(texel, SKY)) + (255,)


def draw_car(name):
    v, vt, vn, faces = read_obj(os.path.join(SYMBOLS, name + ".obj"))
    texture = Image.open(os.path.join(SYMBOLS, name + ".png"))
    size, texels = texture.size, texture.load()
    k = SCALE * FINER
    width, height = round(WIDTH * k), round(HEIGHT * k)
    depth, found = [1e9] * (width * height), [None] * (width * height)
    points = [project(p, k) for p in v]
    for face in faces:
        corners = [points[c[0]] for c in face]
        for i, *w in covered(corners, width, height):
            z = sum(a * p[2] for a, p in zip(w, corners))
            if z < depth[i]:
                depth[i], found[i] = z, (face, w)
    pixels = []
    for hit in found:
        if hit is None:
            pixels.append((0, 0, 0, 0))
            continue
        face, w = hit
        u, t = (sum(a * vt[c[1]][i] for a, c in zip(w, face)) for i in (0, 1))
        texel = texels[tuple(min(n - 1, max(0, int(c * n))) for c, n in zip((u, 1 - t), size))]
        pixels.append(shade(texel, [sum(a * vn[c[2]][i] for a, c in zip(w, face)) for i in range(3)]))
    image = Image.new("RGBA", (width, height))
    image.putdata(pixels)
    return image.resize((width // FINER, height // FINER), Image.LANCZOS), max(-p[2] for p in v)


def draw_halo(name, car_height):
    v, vt, _, faces = read_obj(os.path.join(SYMBOLS, name + "-shadow.obj"))
    k = SCALE / 3
    width, height = round(WIDTH * k), round(HEIGHT * k)
    clear = [1.0] * (width * height)
    for lift in HALO_LIFTS:
        points = [project((x * OUTLINE_SCALE, y * OUTLINE_SCALE, -lift * car_height), k) for x, y, _ in v]
        level = {}  # A pixel on the edge of two triangles counts once.
        for face in faces:
            for i, *w in covered([points[c[0]] for c in face], width, height):
                level[i] = sum(a * vt[c[1]][0] for a, c in zip(w, face))
        for i, u in level.items():
            clear[i] *= 1 - HALO_OPACITY * u
    image = Image.new("RGBA", (width, height))
    image.putdata([(255, 255, 255, round(255 * (1 - c))) for c in clear])
    return image


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, resource in CARS.items():
        car, car_height = draw_car(name)
        car.save(os.path.join(OUT, resource + ".webp"), quality=88, method=6)
        draw_halo(name, car_height).save(os.path.join(OUT, resource + "_halo.webp"), quality=90, method=6)
        print(resource)


if __name__ == "__main__":
    main()

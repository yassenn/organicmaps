#!/usr/bin/env python3
"""Draws review pictures of the marker cars made by generate_cars.py: for each car one sheet with the
driving view on the night navy, the driving view on the light map colour and a side view.
A small software renderer on the standard library only; it is for looking at the models, the app does not use it.

  render_cars_preview.py <output folder>
"""

import math
import os
import struct
import sys
import zlib

import generate_cars as g

W, H, SS = 640, 480, 2
NAVY, LIGHT = (0x10, 0x1B, 0x2D), (0xF2, 0xEF, 0xE9)


def load(path):
    vs, vts, vns, faces = [], [], [], []
    with open(path, encoding="utf-8") as f:
        for line in f:
            p = line.split()
            if not p:
                continue
            if p[0] == "v":
                vs.append((float(p[1]), float(p[2]), -float(p[3])))  # Marker -z is up.
            elif p[0] == "vt":
                vts.append(float(p[1]))
            elif p[0] == "vn":
                vns.append((float(p[1]), float(p[2]), -float(p[3])))
            elif p[0] == "f":
                faces.append([tuple(int(i) - 1 for i in c.split("/")) for c in p[1:]])
    return vs, vts, vns, faces


class Canvas:
    def __init__(self, background):
        self.w, self.h = W * SS, H * SS
        self.px = [background] * (self.w * self.h)
        self.z = [1e9] * (self.w * self.h)

    def camera(self, eye, target, fov):
        self.eye = eye
        self.f = g.unit(g.sub(target, eye))
        self.r = g.unit(g.cross(self.f, (0, 0, 1)))
        self.u = g.cross(self.r, self.f)
        self.focal = self.h / 2 / math.tan(math.radians(fov) / 2)

    def project(self, p):
        d = g.sub(p, self.eye)
        z = g.dot(d, self.f)
        return (self.w / 2 + self.focal * g.dot(d, self.r) / z, self.h / 2 - self.focal * g.dot(d, self.u) / z, z)

    def triangle(self, pts, values, shade):
        """values: one number per corner, interpolated; shade(value, old pixel) gives the new pixel or None."""
        (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = (self.project(p) for p in pts)
        area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(area) < 1e-9:
            return
        for y in range(max(0, int(min(y0, y1, y2))), min(self.h - 1, int(max(y0, y1, y2)) + 1) + 1):
            py = y + 0.5
            for x in range(max(0, int(min(x0, x1, x2))), min(self.w - 1, int(max(x0, x1, x2)) + 1) + 1):
                px = x + 0.5
                a = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
                b = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
                c = 1 - a - b
                if a < 0 or b < 0 or c < 0:
                    continue
                i = y * self.w + x
                z = a * z0 + b * z1 + c * z2
                if z >= self.z[i]:
                    continue
                colour = shade(a * values[0] + b * values[1] + c * values[2], self.px[i])
                if colour is not None:
                    self.px[i] = colour
                    if shade is not shadow:
                        self.z[i] = z

    def small(self):
        rows = []
        for y in range(H):
            row = []
            for x in range(W):
                acc = [0, 0, 0]
                for dy in range(SS):
                    for dx in range(SS):
                        p = self.px[(y * SS + dy) * self.w + x * SS + dx]
                        acc[0] += p[0]; acc[1] += p[1]; acc[2] += p[2]
                row.append(tuple(v // (SS * SS) for v in acc))
            rows.append(row)
        return rows


def shadow(value, old):
    k = 1 - 0.45 * max(0.0, min(1.0, value))
    return (int(old[0] * k), int(old[1] * k), int(old[2] * k))


def render(name, background, eye, target, fov, light):
    light = g.unit(light)
    car = g.CARS[name]
    colours = g.palette(car)
    canvas = Canvas(background)
    canvas.camera(eye, target, fov)
    vs, vts, _, faces = load(os.path.join(g.OUT, name + "-shadow.obj"))
    for face in faces:
        canvas.triangle([vs[c[0]] for c in face], [vts[c[1]] for c in face], shadow)
    vs, vts, vns, faces = load(os.path.join(g.OUT, name + ".obj"))
    for face in faces:
        index = face[0][1]  # The vt list is written in palette order.
        base = colours[index]
        lit = [0.42 + 0.58 * max(0.0, g.dot(vns[c[2]], light)) for c in face]
        canvas.triangle([vs[c[0]] for c in face], lit,
                        lambda v, old, base=base: (min(255, int(base[0] * v)), min(255, int(base[1] * v)), min(255, int(base[2] * v))))
    return canvas.small()


def write_png(path, rows):
    raw = b"".join(b"\0" + bytes(v for p in row for v in p) for row in rows)

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", len(rows[0]), len(rows), 8, 2, 0, 0, 0)) +
                chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    drive = ((0.0, -4.7, 2.8), (0.0, 0.45, 0.45), 30, (-0.45, -0.55, 0.75))
    side = ((5.6, -1.6, 1.0), (0.0, 0.4, 0.5), 30, (0.55, -0.45, 0.7))
    for name in g.CARS:
        panels = [render(name, NAVY, *drive), render(name, LIGHT, *drive), render(name, NAVY, *side)]
        write_png(os.path.join(out, name + "-preview.png"), [sum((p[y] for p in panels), []) for y in range(H)])
        print(name)


if __name__ == "__main__":
    main()

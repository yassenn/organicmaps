#!/usr/bin/env python3
"""Makes the car of the "3D night driving look": our own generic low-poly shape, no real model.

Writes to data/symbols/default:
  night3d-car.obj         the car
  night3d-car-shadow.obj  flat shape on the ground for the soft shadow and the outline (u is the intensity)
  night3d-car.png         4x4 swatches of flat colours the car's texture coordinates point at

Axes are those of Arrow3dCustomDecl and arrow.obj: x right, y forward (heading), -z up, ground at z = 0.
The origin is the GPS position. The default arrow is 2.4 wide and 3 long, the car is a bit longer.
Uses only the standard library, so the output is the same everywhere.
"""

import math
import os
import struct
import zlib

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../data/symbols/default")

COLORS = {
    "body": (0xF4, 0xF7, 0xFC), "shade": (0xC3, 0xCF, 0xE2), "glass": (0x14, 0x26, 0x45), "tyre": (0x12, 0x16, 0x20),
    "rim": (0x9F, 0xAE, 0xC6), "trim": (0x00, 0x99, 0xFF), "lamp": (0xFF, 0xF6, 0xD6), "tail": (0xFF, 0x2A, 0x2A),
}
GRID, CELL = 4, 16

# Half sections of the lower body from tail to nose: y, half width at the sill, half width at the waist, waist height.
BODY = [(-1.30, 0.54, 0.56, 0.52), (-1.16, 0.64, 0.68, 0.60), (-0.55, 0.68, 0.72, 0.63), (0.75, 0.68, 0.72, 0.61),
        (1.45, 0.65, 0.68, 0.51), (1.78, 0.56, 0.58, 0.42), (1.90, 0.42, 0.44, 0.36)]
SILL = 0.14
# Cabin: base (at the waist) and roof, as y back, y front, half width back, half width front, height.
CABIN_BASE = (-1.02, 0.92, 0.60, 0.62, 0.58)
CABIN_ROOF = (-0.62, 0.30, 0.47, 0.49, 1.02)
WHEELS = [(-0.78, 0.27), (1.12, 0.27)]


class Mesh:
    def __init__(self):
        self.faces = []  # (color, [three points], normal)

    def polygon(self, color, points, outward):
        """Convex polygon; the winding is fixed so that the normal looks along |outward|."""
        for i in range(1, len(points) - 1):
            tri = [points[0], points[i], points[i + 1]]
            u = [tri[1][k] - tri[0][k] for k in range(3)]
            w = [tri[2][k] - tri[0][k] for k in range(3)]
            n = [u[1] * w[2] - u[2] * w[1], u[2] * w[0] - u[0] * w[2], u[0] * w[1] - u[1] * w[0]]
            length = math.sqrt(sum(c * c for c in n))
            if length < 1e-9:
                continue
            n = [c / length for c in n]
            if sum(a * b for a, b in zip(n, outward)) < 0:
                tri = [tri[0], tri[2], tri[1]]
                n = [-c for c in n]
            self.faces.append((color, tri, n))


def up(x, y, h):
    return (x, y, -h)


def lerp(a, b, t):
    return tuple(p + (q - p) * t for p, q in zip(a, b))


def patch(quad, u0, u1, v0, v1, lift):
    """Part of a quad (corners in order), moved out by |lift| so it does not fight with the face below."""
    a, b, c, d = quad
    at = lambda u, v: lerp(lerp(a, b, u), lerp(d, c, u), v)
    return [tuple(p + q for p, q in zip(at(u, v), lift)) for u, v in ((u0, v0), (u1, v0), (u1, v1), (u0, v1))]


def make_car():
    m = Mesh()
    for (y0, s0, w0, h0), (y1, s1, w1, h1) in zip(BODY, BODY[1:]):
        for x in (-1, 1):
            m.polygon("body", [up(x * s0, y0, SILL), up(x * s1, y1, SILL), up(x * w1, y1, h1), up(x * w0, y0, h0)],
                      (x, 0, 0))
            side = [up(x * s0, y0, SILL), up(x * s1, y1, SILL), up(x * w1, y1, h1), up(x * w0, y0, h0)]
            m.polygon("trim", patch(side, 0, 1, 0.06, 0.2, (x * 0.012, 0, 0)), (x, 0, 0))
        m.polygon("body", [up(-w0, y0, h0), up(w0, y0, h0), up(w1, y1, h1), up(-w1, y1, h1)], (0, 0, -1))
    for (y, s, w, h), direction, lamp in ((BODY[0], -1, "tail"), (BODY[-1], 1, "lamp")):
        end = [up(-s, y, SILL), up(s, y, SILL), up(w, y, h), up(-w, y, h)]
        m.polygon("shade", end, (0, direction, 0))
        lift = (0, direction * 0.012, 0)
        for u0, u1 in ((0.0, 0.32), (0.68, 1.0)):
            m.polygon(lamp, patch(end, u0, u1, 0.5, 0.95, lift), (0, direction, 0))
    # Lamps also wrap onto the deck and the bonnet: that is what is seen from the tilted camera behind the car.
    for (y0, _, w0, h0), (y1, _, w1, h1), direction, lamp in ((BODY[0], BODY[1], -1, "tail"),
                                                              (BODY[-1], BODY[-2], 1, "lamp")):
        deck = [up(-w0, y0, h0), up(w0, y0, h0), up(w1, y1, h1), up(-w1, y1, h1)]
        for u0, u1 in ((0.02, 0.32), (0.68, 0.98)):
            m.polygon(lamp, patch(deck, u0, u1, 0.05, 0.85, (0, direction * 0.004, -0.014)), (0, 0, -1))

    yb, yf, xb, xf, h = CABIN_BASE
    rb, rf, qb, qf, top = CABIN_ROOF
    back_l, back_r, front_r, front_l = up(-xb, yb, h), up(xb, yb, h), up(xf, yf, h), up(-xf, yf, h)
    roof_bl, roof_br, roof_fr, roof_fl = up(-qb, rb, top), up(qb, rb, top), up(qf, rf, top), up(-qf, rf, top)
    m.polygon("body", [roof_bl, roof_br, roof_fr, roof_fl], (0, 0, -1))
    for quad, outward in (([back_l, back_r, roof_br, roof_bl], (0, -1, -0.5)),
                          ([front_l, front_r, roof_fr, roof_fl], (0, 1, -0.5)),
                          ([back_l, front_l, roof_fl, roof_bl], (-1, 0, -0.2)),
                          ([back_r, front_r, roof_fr, roof_br], (1, 0, -0.2))):
        m.polygon("shade", quad, outward)
        length = math.sqrt(sum(c * c for c in outward))
        lift = tuple(0.014 * c / length for c in outward)
        if outward[0]:
            m.polygon("glass", patch(quad, 0.12, 0.49, 0.14, 0.9, lift), outward)
            m.polygon("glass", patch(quad, 0.53, 0.88, 0.14, 0.9, lift), outward)
        else:
            m.polygon("glass", patch(quad, 0.06, 0.94, 0.1, 0.92, lift), outward)

    sides = 10
    for y, r in WHEELS:
        for x in (-1, 1):
            inner, outer = x * 0.5, x * 0.745
            ring = [(y + r * math.cos(2 * math.pi * i / sides), r + r * math.sin(2 * math.pi * i / sides))
                    for i in range(sides)]
            m.polygon("tyre", [up(outer, a, b) for a, b in ring], (x, 0, 0))
            hub = [(y + (a - y) * 0.55, r + (b - r) * 0.55) for a, b in ring]
            m.polygon("rim", [up(outer + x * 0.012, a, b) for a, b in hub], (x, 0, 0))
            for (a0, b0), (a1, b1) in zip(ring, ring[1:] + ring[:1]):
                m.polygon("tyre", [up(inner, a0, b0), up(outer, a0, b0), up(outer, a1, b1), up(inner, a1, b1)],
                          (0, (a0 + a1) / 2 - y, -((b0 + b1) / 2 - r)))
    return m


def write_car(path, mesh):
    names = list(COLORS)
    lines = ["# Generated by tools/python/night3d/generate_car.py - do not edit."]
    for _, tri, _ in mesh.faces:
        lines += ["v %.4f %.4f %.4f" % tuple(c + 0.0 for c in p) for p in tri]
    for name in names:
        col, row = names.index(name) % GRID, names.index(name) // GRID
        lines.append("vt %.4f %.4f" % ((col + 0.5) / GRID, 1 - (row + 0.5) / GRID))  # v goes up in OBJ.
    for _, _, n in mesh.faces:
        lines.append("vn %.5f %.5f %.5f" % tuple(c + 0.0 for c in n))
    for i, (color, _, _) in enumerate(mesh.faces):
        t = names.index(color) + 1
        lines.append("f " + " ".join(f"{3 * i + k}/{t}/{i + 1}" for k in (1, 2, 3)))
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def rounded(half_width, back, front, radius, steps=5):
    points = []
    for cx, cy, start in ((half_width - radius, front - radius, 0), (-half_width + radius, front - radius, 90),
                          (-half_width + radius, back + radius, 180), (half_width - radius, back + radius, 270)):
        for i in range(steps + 1):
            a = math.radians(start + 90 * i / steps)
            points.append((cx + radius * math.cos(a), cy + radius * math.sin(a)))
    return points


def write_shadow(path):
    # Drawn 1.2 times larger while navigating, so the full-intensity part is a bit smaller than the car.
    inner = rounded(0.62, -1.12, 1.62, 0.30)
    outer = rounded(0.88, -1.38, 1.88, 0.56)
    center = (0.0, 0.3)
    tris = []
    n = len(inner)
    for i in range(n):
        j = (i + 1) % n
        tris.append(((center, 1), (inner[j], 1), (inner[i], 1)))
        tris.append(((inner[i], 1), (inner[j], 1), (outer[i], 0)))
        tris.append(((inner[j], 1), (outer[j], 0), (outer[i], 0)))
    lines = ["# Generated by tools/python/night3d/generate_car.py - do not edit."]
    lines += ["v %.4f %.4f 0.0" % (p[0] + 0.0, p[1] + 0.0) for tri in tris for p, _ in tri]
    lines += ["vt 0.0 0.0", "vt 1.0 0.0", "vn 0.0 0.0 -1.0", "vn 0.0 0.0 -1.0"]
    for i, tri in enumerate(tris):
        lines.append("f " + " ".join(f"{3 * i + k + 1}/{tri[k][1] + 1}/1" for k in range(3)))
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def write_palette(path):
    colors = list(COLORS.values())
    side = GRID * CELL
    raw = b""
    for y in range(side):
        raw += b"\0"
        for x in range(side):
            i = y // CELL * GRID + x // CELL
            raw += bytes(colors[i] if i < len(colors) else (255, 255, 255)) + b"\xff"

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 6, 0, 0, 0)) +
                chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def main():
    mesh = make_car()
    write_car(os.path.join(OUT, "night3d-car.obj"), mesh)
    write_shadow(os.path.join(OUT, "night3d-car-shadow.obj"))
    write_palette(os.path.join(OUT, "night3d-car.png"))
    print(f"{len(mesh.faces)} triangles")


if __name__ == "__main__":
    main()

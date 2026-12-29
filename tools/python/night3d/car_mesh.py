"""Smooth car bodies for generate_cars.py.

A body is the zero level of one function of (s, x, h): s metres back from the nose, x metres to the side, h metres up.
It is a lower body and a cabin, each cut out by a few gently curved surfaces with rounded edges between them, and
joined with a soft shoulder. A regular grid is pulled onto that surface and evened out, and the normals come from the
function itself, so the shading has no facets whatever the number of triangles.
"""

import math


def table(points, steps=400):
    """A smooth curve through (position, value) points that does not overshoot, as a fast lookup."""
    xs, ys = [p[0] for p in points], [p[1] for p in points]
    n = len(xs)
    if n == 1:
        return lambda t: ys[0]
    d = [(ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]) for i in range(n - 1)]
    m = [d[0]] + [0.0] * (n - 2) + [d[-1]]
    for i in range(1, n - 1):
        if d[i - 1] * d[i] > 0:
            a, b = xs[i] - xs[i - 1], xs[i + 1] - xs[i]
            m[i] = 3 * (a + b) / ((2 * b + a) / d[i - 1] + (b + 2 * a) / d[i])

    def exact(t):
        i = 0
        while i < n - 2 and t > xs[i + 1]:
            i += 1
        w = xs[i + 1] - xs[i]
        u = (t - xs[i]) / w
        return ((1 + 2 * u) * (1 - u) ** 2 * ys[i] + u * (1 - u) ** 2 * w * m[i] + u * u * (3 - 2 * u) * ys[i + 1] +
                u * u * (u - 1) * w * m[i + 1])

    lo, hi = xs[0], xs[-1]
    values = [exact(lo + (hi - lo) * i / steps) for i in range(steps + 1)]
    k = steps / (hi - lo)

    def look(t):
        u = (t - lo) * k
        if u <= 0:
            return values[0]
        if u >= steps:
            return values[-1]
        i = int(u)
        return values[i] + (values[i + 1] - values[i]) * (u - i)

    return look


def both(a, b, r):
    """Inside both, with an edge of radius r."""
    if a <= -r or b <= -r:
        return a if a > b else b
    return math.hypot(a + r, b + r) - r


def either(a, b, k):
    """Inside one of them, with the corner between them filled softly over about k."""
    t = k - abs(a - b)
    low = a if a < b else b
    return low - t * t / (4 * k) if t > 0 else low


def unit(v):
    n = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    return (v[0] / n, v[1] / n, v[2] / n) if n > 1e-12 else (0.0, 0.0, 1.0)


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(u, w):
    return (u[1] * w[2] - u[2] * w[1], u[2] * w[0] - u[0] * w[2], u[0] * w[1] - u[1] * w[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


class Shape:
    def __init__(self, car):
        self.car = car
        self.length = car["length"]
        for key in ("width", "section", "nose", "tail", "deck", "floor", "cabin_width", "roof"):
            setattr(self, key, table(car[key]))
        self.screens = []
        for (s0, h0), (s1, h1), bend in (car["windscreen"], car["rear_window"]):
            n = math.hypot(s1 - s0, h1 - h0)
            self.screens.append((s0, h0, -(h1 - h0) / n, (s1 - s0) / n, bend))
        self.belt = car["belt"]
        self.lean, self.lean2 = car["lean"]

    def value(self, s, x, h):
        """Below zero inside the car, about the distance to its surface in metres."""
        car = self.car
        x = abs(x)
        x2 = x * x
        side = x - self.width(s) + self.section(h)
        for s0, h0, ls, lh, deep in car["dents"]:
            u, v = (s - s0) / ls, (h - h0) / lh
            q = u * u * u * u + v * v
            if q < 6:
                side += deep * math.exp(-q)
        n2, n4 = car["nose_bend"]
        t2, t4 = car["tail_bend"]
        front = self.nose(h) + n2 * x2 + n4 * x2 * x2 - s
        rear = s - self.tail(h) + t2 * x2 + t4 * x2 * x2
        low = both(both(side, front, car["nose_radius"]), rear, car["tail_radius"])
        top = h - self.deck(s) + car["deck_crown"] * x2
        for s0, wide, x0, half, deep in car["bonnet_dents"]:
            u, v = (s - s0) / wide, (x - x0) / half
            q = u * u * u * u + v * v
            if q < 6:
                top += deep * math.exp(-q)
        low = both(low, top * 0.96, car["shoulder_radius"])
        low = both(low, self.floor(s) - h, 0.05)

        up = max(h - self.belt, 0.0)
        lean = x - self.cabin_width(s) + self.lean * up + self.lean2 * up * up
        cabin = both(lean * 0.90, h - self.roof(s) + car["roof_crown"] * x2, car["roof_radius"])
        for s0, h0, a, b, bend in self.screens:
            cabin = both(cabin, (s - s0) * a + (h - h0) * b + bend * x2, car["screen_radius"])
        cabin = max(cabin, self.belt - 0.07 - h)
        return either(low, cabin, car["shoulder_fill"])

    def normal(self, p, e=0.004):
        s, x, h = p
        f = self.value
        return unit((f(s + e, x, h) - f(s - e, x, h), f(s, x + e, h) - f(s, x - e, h), f(s, x, h + e) - f(s, x, h - e)))

    def hit(self, inside, outside):
        """The outermost point of the surface between a point outside and one inside."""
        def at(t):
            return tuple(a + (b - a) * t for a, b in zip(outside, inside))
        n = 40
        lo = 0.0
        for i in range(1, n + 1):
            if self.value(*at(i / n)) < 0:
                hi = i / n
                break
            lo = i / n
        else:
            return None
        for _ in range(16):
            mid = (lo + hi) / 2
            if self.value(*at(mid)) < 0:
                hi = mid
            else:
                lo = mid
        return at((lo + hi) / 2)

    def onto(self, p):
        for _ in range(3):
            f = self.value(*p)
            if abs(f) < 1e-4:
                break
            n = self.normal(p)
            f = max(-0.04, min(0.04, f))
            p = (p[0] - n[0] * f, p[1] - n[1] * f, p[2] - n[2] * f)
        return p


def body_grid(shape, ns, nx, nh):
    """The right-hand half of the body: points, and quads as point indices. No underside."""
    length = shape.length
    half, height = shape.car["half"], shape.car["height"]
    index, box = {}, []

    def point(i, j, k):  # i along the car, j to the side, k up; on the surface of a box of cells.
        key = (i, j, k)
        if key not in index:
            index[key] = len(box)
            box.append(key)
        return index[key]

    quads = []
    for i in range(ns):
        for k in range(nh):
            quads.append((point(i, nx, k), point(i + 1, nx, k), point(i + 1, nx, k + 1), point(i, nx, k + 1)))
        for j in range(nx):
            quads.append((point(i, j, nh), point(i, j + 1, nh), point(i + 1, j + 1, nh), point(i + 1, j, nh)))
    for i in (0, ns):
        for j in range(nx):
            for k in range(nh):
                quads.append((point(i, j, k), point(i, j + 1, k), point(i, j + 1, k + 1), point(i, j, k + 1)))

    pts = []
    for i, j, k in box:
        out = (length * i / ns, half * 1.05 * j / nx, 0.12 + (height * 1.03 - 0.12) * k / nh)
        core = (min(max(out[0], 1.0), length - 0.85), 0.0, 0.62)
        d = sub(out, core)
        far = tuple(c + e * 1.6 for c, e in zip(core, d))
        p = shape.hit(core, far)
        pts.append((p[0], 0.0 if j == 0 else max(p[1], 0.0), p[2]))
    near = [set() for _ in pts]
    for q in quads:
        for a, b in zip(q, q[1:] + q[:1]):
            near[a].add(b)
            near[b].add(a)
    low = {index[key] for key in index if key[2] == 0}
    for _ in range(24):  # Evens the grid out along the surface.
        new = []
        for a, p in enumerate(pts):
            if a in low:
                new.append(p)
                continue
            c = [sum(pts[b][i] for b in near[a]) / len(near[a]) for i in range(3)]
            q = tuple(u + (v - u) * 0.6 for u, v in zip(p, c))
            q = shape.onto(q)
            new.append((q[0], 0.0 if box[a][1] == 0 else q[1], q[2]))
        pts = new
    return pts, quads


class Mesh:
    """Triangles in car space with a point, a normal and a texture coordinate a corner."""

    def __init__(self):
        self.tris = []

    def add(self, corners, outward):
        n = cross(sub(corners[1][0], corners[0][0]), sub(corners[2][0], corners[0][0]))
        if dot(n, n) < 1e-14:
            return
        if dot(n, outward) < 0:
            corners = [corners[0], corners[2], corners[1]]
        self.tris.append(corners)

    def polygon(self, corners):
        for i in range(1, len(corners) - 1):
            three = [corners[0], corners[i], corners[i + 1]]
            self.add(three, tuple(sum(c[1][k] for c in three) for k in range(3)))

    def mirror(self):
        self.tris += [[((s, -x, h), (a, -b, c), uv) for (s, x, h), (a, b, c), uv in reversed(t)] for t in self.tris]


def outside_circle(corners, center, radius):
    """The part of a polygon of (point, normal) outside a circle in the side view, and the new edge on the circle."""
    def d(c):
        return math.hypot(c[0][0] - center[0], c[0][2] - center[1]) - radius
    out, edge = [], []
    for c, e in zip(corners, corners[1:] + corners[:1]):
        dc, de = d(c), d(e)
        if dc >= 0:
            out.append(c)
        if (dc >= 0) != (de >= 0):
            a, b = (c, e) if c[0] < e[0] else (e, c)  # The same point from both triangles of an edge.
            lo, hi = 0.0, 1.0
            sign = d(a) >= 0
            for _ in range(24):
                t = (lo + hi) / 2
                p = tuple(u + (v - u) * t for u, v in zip(a[0], b[0]))
                if (d((p,)) >= 0) == sign:
                    lo = t
                else:
                    hi = t
            n = unit(tuple(u + (v - u) * lo for u, v in zip(a[1], b[1])))
            out.append((p, n))
            edge.append((p, n))
    return out, edge

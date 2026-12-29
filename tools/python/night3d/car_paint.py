"""The picture that covers a marker car: flat views of the car (side, top, rear, front), its corners unrolled at twice
that size for the lamps, and its wheel in one image.

Lamps, glass, panel lines and trim are shapes with smooth edges in this picture, not triangles. The alpha channel is
not opacity but gloss: how much of the sky the surface reflects, and above 0.9 it shines by itself, see
arrow3d_textured.fsh.glsl.
"""

import math

from PIL import Image, ImageDraw, ImageFilter

from car_mesh import table

WIDTH, HEIGHT = 1024, 2048  # Powers of two, debug builds of the app insist on it. The lowest third is empty.
FULL_GLOSS = 0.9  # What alpha is for a gloss of 1.
GLOW = 1 / FULL_GLOSS  # The gloss of a lamp that is on.
SS = 4
TALL = 1.72  # The highest point a view shows, metres.
VIEWS = {  # name: (left, top, width, height, pixels per metre)
    "side": (8, 8, 1008, 344, 208),
    "top": (8, 360, 1008, 206, 208),
    "rear": (8, 574, 262, 440, 262),
    "front": (278, 574, 262, 440, 262),
    "wheel": (548, 574, 300, 300, 0),
    "front corner": (8, 1028, 500, 324, 0),
    "rear corner": (516, 1028, 500, 324, 0),
}
CORNERS = ("front corner", "rear corner")
SWATCH = (548, 884, 28)  # left, top, step


def rounded(points, r):
    """A closed outline with its corners rounded; r is a number or one a corner."""
    n = len(points)
    out = []
    for i, p in enumerate(points):
        a, b = points[i - 1], points[(i + 1) % n]
        rad = r[i] if isinstance(r, (list, tuple)) else r
        la, lb = math.dist(a, p), math.dist(b, p)
        if rad <= 0 or la < 1e-9 or lb < 1e-9:
            out.append(p)
            continue
        ta, tb = min(rad, la * 0.5) / la, min(rad, lb * 0.5) / lb
        q0 = tuple(u + (v - u) * ta for u, v in zip(p, a))
        q1 = tuple(u + (v - u) * tb for u, v in zip(p, b))
        for k in range(7):
            t = k / 6
            out.append(tuple((1 - t) ** 2 * u + 2 * t * (1 - t) * v + t * t * w for u, v, w in zip(q0, p, q1)))
    return out


def curve(points, n=10):
    """A smooth line through the points."""
    out = []
    for i in range(len(points) - 1):
        p0, p1, p2, p3 = points[max(i - 1, 0)], points[i], points[i + 1], points[min(i + 2, len(points) - 1)]
        for k in range(n):
            t = k / n
            out.append(tuple(0.5 * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t ** 3)
                             for a, b, c, d in zip(p0, p1, p2, p3)))
    return out + [points[-1]]


def ribbon(points, grow=0.0, degree=0.0165):
    """A smooth band along (degrees, height, width) points around a corner; a degree is about that many metres."""
    line = [(a * degree, h, w) for a, h, w in curve(points)]
    left, right = [], []
    for i, (x, y, w) in enumerate(line):
        (x0, y0, _), (x1, y1, _) = line[max(i - 1, 0)], line[min(i + 1, len(line) - 1)]
        n = math.hypot(x1 - x0, y1 - y0) or 1.0
        ox, oy = -(y1 - y0) / n * (w / 2 + grow), (x1 - x0) / n * (w / 2 + grow)
        end = grow if i == len(line) - 1 else -grow if i == 0 else 0.0
        x, y = x + (x1 - x0) / n * end, y + (y1 - y0) / n * end
        left.append(((x + ox) / degree, y + oy))
        right.append(((x - ox) / degree, y - oy))
    return left + right[::-1]


def inset(points, by, degree=0.0165):
    """A (degrees, height) outline made smaller by so many metres all around."""
    pts = [(a * degree, h) for a, h in points]
    turn = 1 if sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(pts, pts[1:] + pts[:1])) > 0 else -1
    out = []
    for i, (x, y) in enumerate(pts):
        (x0, y0), (x1, y1) = pts[i - 1], pts[(i + 1) % len(pts)]
        n = math.hypot(x1 - x0, y1 - y0) or 1.0
        out.append(((x - (y1 - y0) / n * by * turn) / degree, y + (x1 - x0) / n * by * turn))
    return out


def dense(points, step, closed=True):
    out = []
    pairs = list(zip(points, points[1:] + points[:1])) if closed else list(zip(points, points[1:]))
    for p, q in pairs:
        n = max(1, math.ceil(math.dist(p, q) / step))
        out += [tuple(u + (v - u) * i / n for u, v in zip(p, q)) for i in range(n)]
    return out if closed else out + [points[-1]]


def alpha(gloss):
    return min(255, round(gloss * FULL_GLOSS * 255))


class Paint:
    def __init__(self, shape):
        self.shape = shape
        self.image = Image.new("RGBA", (WIDTH, HEIGHT), (0, 0, 0, 0))
        self.swatches = {}
        self.zones = {}  # view: (from, to, lowest, highest); the glass there is all painted in that view.
        self.lamp_tops = {view: table(points) for view, points in shape.car["lamp_tops"].items()}

    # Where a point of the surface is in the picture.
    def pixel(self, view, p):
        left, top, _, _, k = VIEWS[view]
        s, x, h = p
        if view in CORNERS:
            return self.corner_pixel(view, self.corner(view, p))
        if view == "side":
            return left + 24 + s * k, top + (TALL - h) * k
        if view == "top":
            return left + 24 + s * k, top + abs(x) * k
        return left + abs(x) * k, top + (TALL - h) * k

    def corner(self, view, p):
        """Degrees around the corner from the middle line, and the height."""
        s, x, h = p
        return math.degrees(math.atan2(abs(x), 0.9 - s if view == "front corner" else s - self.shape.length + 0.9)), h

    def corner_pixel(self, view, q):
        left, top, w, height, _ = VIEWS[view]
        a0, a1, h0, h1 = self.shape.car[view]
        return left + (q[0] - a0) / (a1 - a0) * w, top + (h1 - q[1]) / (h1 - h0) * height

    def in_corner(self, view, points, flat):
        """Whether a triangle takes its paint from there; not if it is flat, seen from above, and over the lamp."""
        a0, a1, h0, h1 = self.shape.car[view]
        spots = [self.corner(view, p) for p in points]
        if flat and all(h > self.lamp_tops[view](min(max(a, a0), a1)) + 0.004 for a, h in spots):
            return False
        return all(a0 <= a <= a1 and h0 <= h <= h1 for a, h in spots)

    def zone(self, corners):
        """The view that shows the glass this triangle of (point, normal) is on, so that no edge of a pane changes views."""
        turned = {"rear": sum(n[0] for _, n in corners) / len(corners), "side": sum(n[1] for _, n in corners) / len(corners)}
        for view, least in (("rear", 0.28), ("side", 0.36)):
            a0, a1, h0, h1 = self.zones[view]
            if turned[view] > least and all(a0 <= q[1 if view == "rear" else 0] <= a1 and h0 <= q[2] <= h1 for q, _ in corners):
                return view
        return None

    def scale(self, view):
        """Pixels per metre."""
        if view in CORNERS:
            _, _, h0, h1 = self.shape.car[view]
            return VIEWS[view][3] / (h1 - h0)
        return VIEWS[view][4]

    def uv(self, view, p):
        u, v = self.pixel(view, p)
        return u / WIDTH, 1 - v / HEIGHT

    def swatch(self, colour, gloss):
        key = (colour, gloss)
        if key not in self.swatches:
            i = len(self.swatches)
            left, top, step = SWATCH
            x, y = left + i % 16 * step, top + i // 16 * step
            self.image.paste(colour + (alpha(gloss),), (x, y, x + step, y + step))
            self.swatches[key] = ((x + step / 2) / WIDTH, 1 - (y + step / 2) / HEIGHT)
        return self.swatches[key]

    def surface(self, kind, q):
        """The point of the car that a pair of coordinates means."""
        shape, (a, b) = self.shape, q
        length = shape.length
        if kind == "side":
            return shape.hit((a, 0.0, b), (a, 1.2, b)) if shape.value(a, 0, b) < 0 else None
        if kind == "top":
            return shape.hit((a, b, 0.55), (a, b, 1.95)) if shape.value(a, b, 0.55) < 0 else None
        if kind == "rear":
            return shape.hit((length - 1.4, b * 0 + a, b), (length + 0.5, a, b))
        if kind == "front":
            return shape.hit((1.6, a, b), (-0.5, a, b))
        # Around a corner: degrees from the middle line, height.
        c, d = math.cos(math.radians(a)), math.sin(math.radians(a))
        if kind == "rear corner":
            return shape.hit((length - 0.9, 0.0, b), (length - 0.9 + 1.7 * c, 1.7 * d, b))
        return shape.hit((0.9, 0.0, b), (0.9 - 1.7 * c, 1.7 * d, b))

    def outline(self, kind, points, view, closed=True):
        # A step in metres; degrees around a corner are about as fine.
        pts = dense(points, 2.0 if "corner" in kind else 0.04, closed)
        if kind == view and kind in CORNERS:
            return [self.corner_pixel(view, q) for q in pts]
        if kind == view:
            m = {"side": lambda q: (q[0], 0, q[1]), "top": lambda q: (q[0], q[1], 0)}.get(kind, lambda q: (0, q[0], q[1]))
            # Shapes that go over the middle line go on on the other side: keep their sign.
            left, top, _, _, k = VIEWS[view]
            out = []
            for q in pts:
                u, v = self.pixel(view, m(q))
                if view in ("rear", "front") and q[0] < 0:
                    u = left + q[0] * k
                if view == "top" and q[1] < 0:
                    v = top + q[1] * k
                out.append((u, v))
            return out
        # Only the right-hand half of the car is in the pictures; what goes over the middle line goes on beyond their edge.
        out = []
        left, top = VIEWS[view][:2]
        for q in pts:
            over = kind in ("rear", "front") and q[0] < 0
            p = self.surface(kind, (abs(q[0]) if over and view in ("top", "rear", "front") else 0.0, q[1]) if over else q)
            if p:
                u, v = self.pixel(view, p)
                out.append((u, 2 * top - v) if over and view == "top" else (2 * left - u, v) if over and view in ("rear", "front") else (u, v))
        return out

    def views(self, kind, views):
        """The corners show what every other view shows there, but for what lies flat."""
        views = list(views or ([] if kind in CORNERS else [kind]))
        return views + [v for v in CORNERS if views != ["top"] and (kind not in CORNERS or v == kind)]

    def _mask(self, view, pixels, blur, width=None, closed=True, strength=1.0):
        left, top, w, h, _ = VIEWS[view]
        pad = 3 + blur * 3 + (width or 0)
        x0 = max(left - 4, math.floor(min(p[0] for p in pixels) - pad))
        y0 = max(top - 4, math.floor(min(p[1] for p in pixels) - pad))
        x1 = min(left + w + 4, math.ceil(max(p[0] for p in pixels) + pad))
        y1 = min(top + h + 4, math.ceil(max(p[1] for p in pixels) + pad))
        x0, y0, x1, y1 = int(x0), int(y0), int(x1), int(y1)
        if x1 <= x0 or y1 <= y0:
            return None, None
        big = Image.new("L", ((x1 - x0) * SS, (y1 - y0) * SS), 0)
        draw = ImageDraw.Draw(big)
        pts = [((u - x0) * SS, (v - y0) * SS) for u, v in pixels]
        if width is None:
            if len(pts) > 2:
                draw.polygon(pts, fill=255)
        else:
            w4 = max(1, round(width * SS))
            draw.line(pts + (pts[:1] if closed else []), fill=255, width=w4, joint="curve")
            if not closed:
                for u, v in (pts[0], pts[-1]):
                    draw.ellipse((u - w4 / 2, v - w4 / 2, u + w4 / 2, v + w4 / 2), fill=255)
        if blur:
            big = big.filter(ImageFilter.GaussianBlur(blur * SS))
        small = big.resize((x1 - x0, y1 - y0), Image.BOX)
        if strength < 1.0:
            small = small.point(lambda a: round(a * strength))
        return small, (x0, y0)

    def _put(self, colour, gloss, mask, at):
        if mask:
            self.image.paste(Image.new("RGBA", mask.size, colour + (alpha(gloss),)), at, mask)

    def fill(self, kind, points, colour, gloss, views=None, blur=0.0, strength=1.0):
        """blur is in metres."""
        for view in self.views(kind, views):
            px = self.outline(kind, points, view)
            if len(px) > 2:
                self._put(colour, gloss, *self._mask(view, px, blur * self.scale(view), strength=strength))

    def line(self, kind, points, width, colour, gloss, views=None, closed=False, blur=0.0, strength=1.0):
        for view in self.views(kind, views):
            px = self.outline(kind, points, view, closed)
            if len(px) > 1:
                k = self.scale(view)
                self._put(colour, gloss, *self._mask(view, px, blur * k, width * k, closed, strength))

    def everywhere(self, colour, gloss):
        for name, (left, top, w, h, _) in VIEWS.items():
            if name != "wheel":
                self.image.paste(colour + (alpha(gloss),), (left - 4, top - 4, left + w + 4, top + h + 4))

    # The wheel, seen from outside. Radii are parts of the picture's half width, angles are in degrees.
    def wheel_uv(self, a, r):
        left, top, w, _, _ = VIEWS["wheel"]
        return ((left + w / 2 + math.cos(a) * r * (w / 2 - 4)) / WIDTH, 1 - (top + w / 2 - math.sin(a) * r * (w / 2 - 4)) / HEIGHT)

    def wheel_fill(self, polar, colour, gloss, blur=0.0, strength=1.0):
        left, top, w, _, _ = VIEWS["wheel"]
        c, k = left + w / 2, w / 2 - 4
        c2 = top + w / 2
        px = [(c + r * k * math.cos(math.radians(a)), c2 - r * k * math.sin(math.radians(a))) for a, r in polar]
        self._put(colour, gloss, *self._mask("wheel", px, blur * k, strength=strength))

    def disc(self, r, colour, gloss, blur=0.0, strength=1.0):
        self.wheel_fill([(a, r) for a in range(0, 360, 3)], colour, gloss, blur, strength)

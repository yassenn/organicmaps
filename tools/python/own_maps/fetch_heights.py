#!/usr/bin/env python3
"""Downloads the open AWS Terrain Tiles heights (hgt) that cover the given border files."""
import array, concurrent.futures as cf, glob, gzip, math, os, sys, urllib.error, urllib.request, zipfile

borders, out, *names = sys.argv[1:]
os.makedirs(out, exist_ok=True)
tiles = set()
for n in names:
    files = glob.glob(os.path.join(glob.escape(borders), n + ".poly"))
    if not files:
        sys.exit(f"No border file for {n}")
    for f in files:
        ring = []
        for line in open(f):
            p = line.split()
            if len(p) == 2:
                try:
                    ring.append((float(p[0]), float(p[1])))
                except ValueError:
                    pass
            elif p == ["END"] and ring:
                # Bounding boxes of slices are enough: extra sea tiles are tiny.
                x = [a for a, _ in ring]; y = [b for _, b in ring]
                for lo in range(math.floor(min(x)), math.floor(max(x)) + 1):
                    for la in range(math.floor(min(y)), math.floor(max(y)) + 1):
                        tiles.add((la, lo))
                ring = []


def flatten_sea(data):
    """These tiles hold sea depths, the generator expects 0 there (else it draws depth lines and
    logs every pixel deeper than 435 m). Land below sea level becomes 0 too."""
    heights = array.array("h", data)
    heights.byteswap()  # hgt is big-endian.
    heights = array.array("h", [0 if -32768 < h < 0 else h for h in heights])
    heights.byteswap()
    return heights.tobytes()


def get(t):
    la, lo = t
    b = f"{'N' if la >= 0 else 'S'}{abs(la):02}{'E' if lo >= 0 else 'W'}{abs(lo):03}"
    z = os.path.join(out, b + ".SRTMGL1.hgt.zip")
    if os.path.exists(z):
        return 0
    try:
        d = gzip.decompress(urllib.request.urlopen(f"https://elevation-tiles-prod.s3.amazonaws.com/skadi/{b[:3]}/{b}.hgt.gz", timeout=120).read())
    except urllib.error.HTTPError as e:
        if e.code in (403, 404):
            return 1
        raise
    with zipfile.ZipFile(z + ".tmp", "w", zipfile.ZIP_DEFLATED, compresslevel=1) as f:
        f.writestr(b + ".hgt", flatten_sea(d))
    os.rename(z + ".tmp", z)
    return 0


with cf.ThreadPoolExecutor(6) as ex:
    missing = sum(ex.map(get, sorted(tiles)))
print(len(tiles), "tiles")
if missing:
    sys.exit(f"{missing} tiles are not on the server")

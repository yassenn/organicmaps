#!/usr/bin/env python3
"""Writes the OpenStreetMap planet file (AWS open data mirror), or one part of it, to stdout.

Parts: all, nodes, ways, relations. A part starts with the file header, so osmium can read it.
"""
import argparse, collections, concurrent.futures as cf, http.client, re, sys, time, urllib.request

HOST = "https://osm-planet-eu-central-1.s3.dualstack.eu-central-1.amazonaws.com/"
CHUNK = 32 << 20


def get(url, a, b):
    for i in range(8):
        try:
            r = urllib.request.Request(url, headers={"Range": f"bytes={a}-{b - 1}"})
            d = urllib.request.urlopen(r, timeout=120).read()
            if len(d) == b - a:
                return d
            print(f"retry {a}: got {len(d)} bytes", file=sys.stderr)
        except (OSError, http.client.HTTPException) as e:
            print(f"retry {a}: {e}", file=sys.stderr)
        time.sleep(2 ** i)
    raise SystemExit(f"failed at {a}")


def first_block(data):
    """Offset of the first data blob: 4 bytes length, then BlobHeader with type 'OSMData'."""
    m = re.search(rb"\x00\x00\x00.\x0a\x07OSMData", data, re.S)
    return m.start() if m else -1


def block_kind(url, size, pos):
    """(offset of the first blob at or after pos, 'nodes'|'ways'|'relations')."""
    import tempfile, subprocess
    head = get(url, 0, 1 << 16)
    h = head[:first_block(head)]
    data = get(url, pos, min(size, pos + (16 << 20)))
    s = first_block(data)
    e = [m.start() for m in re.finditer(rb"\x00\x00\x00.\x0a\x07OSMData", data, re.S)]
    blob = data[e[0]:e[1]] if len(e) > 1 else data[e[0]:]
    with tempfile.NamedTemporaryFile(suffix=".osm.pbf") as f:
        f.write(h + blob); f.flush()
        o = subprocess.run(["osmium", "cat", f.name, "-f", "opl"], capture_output=True, check=True).stdout
    return pos + s, {"n": "nodes", "w": "ways", "r": "relations"}[chr(o.lstrip()[0])]


def boundary(url, size, before):
    """First blob whose kind is not in `before`; blobs of mixed kind go with the earlier part."""
    lo, hi = 0, size - (16 << 20)
    while hi - lo > (1 << 20):
        mid = (lo + hi) // 2
        if block_kind(url, size, mid)[1] in before:
            lo = mid
        else:
            hi = mid
    return block_kind(url, size, lo)[0]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--date", required=True, help="yymmdd of the weekly file")
    p.add_argument("--part", default="all", choices=["all", "nodes", "ways", "relations"])
    p.add_argument("--workers", type=int, default=8)
    p.add_argument("--print-ranges", action="store_true")
    a = p.parse_args()
    url = f"{HOST}planet/pbf/20{a.date[:2]}/planet-{a.date}.osm.pbf"
    size = int(urllib.request.urlopen(urllib.request.Request(url, method="HEAD")).headers["Content-Length"])
    start, end = 0, size
    if a.part != "all" or a.print_ranges:
        w = boundary(url, size, ("nodes",))
        r = boundary(url, size, ("nodes", "ways"))
        # One blob either side may be mixed, so neighbouring parts overlap by a few blobs.
        pad = 8 << 20

        def blob_at(pos):
            return pos + first_block(get(url, pos, min(size, pos + (32 << 20))))

        start, end = {
            "nodes": lambda: (0, blob_at(w + pad)),
            "ways": lambda: (blob_at(w - pad), blob_at(r + pad)),
            "relations": lambda: (blob_at(r - pad), size),
            "all": lambda: (0, size),
        }[a.part]()
        if a.print_ranges:
            print(f"size {size} ways {w} relations {r}")
            return
    out = sys.stdout.buffer
    header = b""
    if start:
        head = get(url, 0, 1 << 16)
        header = head[:first_block(head)]
    t0 = time.time(); done = 0
    with cf.ThreadPoolExecutor(a.workers) as ex:
        q = collections.deque(); pos = start
        while pos < end or q:
            while pos < end and len(q) < a.workers * 2:
                q.append(ex.submit(get, url, pos, min(end, pos + CHUNK))); pos += CHUNK
            d = q.popleft().result(); done += len(d)
            # A header alone is a valid empty file, so write it only when there is data.
            out.write(header + d); header = b""
            if done % (CHUNK * 100) < CHUNK:
                print(f"{done / 1e9:.1f} of {(end - start) / 1e9:.1f} GB, {done / 1e6 / (time.time() - t0):.0f} MB/s", file=sys.stderr, flush=True)
    out.flush()


main()

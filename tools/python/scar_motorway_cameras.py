#!/usr/bin/env python3
"""Lists the fixed cameras that stand on a Spanish motorway, where the official radar sign is blue (S-991b).

Reads the radar lists of the app, asks an Overpass server for the roads around every fixed camera in Spain, and writes
hazards/motorway-cameras.txt beside each pack. A camera belongs to the road its own source names when a road with
that number is near, otherwise to the nearest road; an average-speed section to the roads at its two ends. Run it again after
every new pack:

  python3 tools/python/scar_motorway_cameras.py --cache /tmp/roads
"""

import argparse
import concurrent.futures
import gzip
import hashlib
import json
import math
import pathlib
import re
import time
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
PACKS = [ROOT / f"android/app/src/{s}/assets/hazards/trip-es-ma.hazards" for s in ("radarsOwn", "radarsSellable")]
# Older list that is in every app beside its pack.
FIRST_LIST = ROOT / "android/app/src/main/assets/hazards/spain.hazards"
SERVERS = ("https://overpass.private.coffee/api/interpreter", "https://overpass-api.de/api/interpreter")
AROUND_M = 80
# Further from every road than this, the camera's place says nothing.
NEAREST_M = 40
BATCH = 50
ROADS = "motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street"


def is_moroccan(lat, lon):
    """The borders of HazardSigns.isMoroccan."""
    if lat < 20.7 or lat > 35.93 or lon < -17.2 or lon > (-1.7 if lat > 33 else -1.0):
        return False
    return not ((lat > 35.86 and -5.39 < lon < -5.27) or (35.26 < lat < 35.33 and -2.98 < lon < -2.92) or
                (lat > 27.55 and lon < -13.35))


def cameras(pack):
    with gzip.open(pack, "rt") as f:
        rows = [json.loads(line) for line in f]
    return {r["id"]: r for r in rows if r.get("type") == "fixed_camera" and not is_moroccan(r["lat"], r["lon"])}


def places(camera):
    """Where to look for its road: a section's own point is between its ends and may be far from the road."""
    line = camera.get("line")
    return [tuple(line[0]), tuple(line[-1])] if line else [(camera["lat"], camera["lon"])]


def roads_around(batch, cache):
    """The roads near the places of [batch], kept in [cache] so that a broken run goes on where it stopped."""
    asked = "".join(f'way(around:{AROUND_M},{lat},{lon})[highway~"^({ROADS})$"];' for lat, lon in batch)
    kept = cache / f"{hashlib.sha256(asked.encode()).hexdigest()[:24]}.json"
    if kept.exists():
        return json.loads(kept.read_text())
    body = urllib.parse.urlencode({"data": f"[out:json][timeout:60];({asked});out tags geom;"}).encode()
    for attempt in range(40):
        try:
            request = urllib.request.Request(SERVERS[attempt % 3 // 2], body, {"User-Agent": "generic-client/1.0"})
            answer = json.load(urllib.request.urlopen(request, timeout=70))
            if "remark" not in answer:  # A remark means that the answer is cut off.
                kept.write_text(json.dumps(answer["elements"]))
                return answer["elements"]
        except (OSError, ValueError):
            pass
        time.sleep(4)
    raise SystemExit("The map servers do not answer: run it again later, what is read already is kept.")


def distance(lat, lon, geometry):
    kx, ky = 111_320 * math.cos(math.radians(lat)), 111_132
    points = [((p["lon"] - lon) * kx, (p["lat"] - lat) * ky) for p in geometry]
    best = math.inf
    for (ax, ay), (bx, by) in zip(points, points[1:]):
        dx, dy = bx - ax, by - ay
        t = max(0, min(1, -(ax * dx + ay * dy) / ((dx * dx + dy * dy) or 1)))
        best = min(best, math.hypot(ax + t * dx, ay + t * dy))
    return best


def numbers(text):
    return {re.sub(r"[\s-]", "", n).upper() for n in re.split(r"[;,/]", text or "") if n.strip()}


def is_motorway(tags):
    """Some autovías are mapped as trunk roads for motor traffic only."""
    return tags["highway"] == "motorway" or (
        tags["highway"] == "trunk" and tags.get("motorroad") == "yes" and
        re.match(r"(autov[ií]a|autopista)\b", tags.get("name", ""), re.IGNORECASE) is not None)


def is_on_motorway(place, road, roads):
    near = sorted((distance(*place, w["geometry"]), w["id"], w["tags"]) for w in roads)
    near = [(d, tags) for d, _, tags in near if d <= AROUND_M]
    own = [n for n in near if numbers(road) & numbers(n[1].get("ref"))]
    if not own:
        own = [n for n in near if n[0] <= NEAREST_M]
    return bool(own) and is_motorway(own[0][1])


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--cache", required=True, type=pathlib.Path, help="folder for the servers' answers")
    cache = parser.parse_args().cache
    cache.mkdir(parents=True, exist_ok=True)
    packs = {pack: {**cameras(FIRST_LIST), **cameras(pack)} for pack in PACKS}
    every = sorted({p for rows in packs.values() for r in rows.values() for p in places(r)},
                   key=lambda p: (round(p[0]), p[1], p[0]))
    batches = [every[i:i + BATCH] for i in range(0, len(every), BATCH)]
    with concurrent.futures.ThreadPoolExecutor(3) as pool:
        near = {p: roads for batch, roads in zip(batches, pool.map(lambda b: roads_around(b, cache), batches)) for p in batch}
    for pack, rows in packs.items():
        listed = [f'{r["id"]} {r["lat"]:.5f} {r["lon"]:.5f}' for r in sorted(rows.values(), key=lambda r: r["id"])
                  if any(is_on_motorway(p, r.get("road"), near[p]) for p in places(r))]
        (pack.parent / "motorway-cameras.txt").write_text(
            "# Fixed cameras on a Spanish motorway: their sign is blue. id lat lon.\n"
            "# Made from OpenStreetMap (ODbL) by tools/python/scar_motorway_cameras.py.\n" + "\n".join(listed) + "\n")
        print(pack.parent.parent.parent.name, len(listed), "of", len(rows))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Generate the DEBUG-only multi-type hazard snapshot used for on-device QA (SCA-93 / D3).

The bundled production snapshot (`android/app/src/main/assets/hazards/spain.hazards`)
is produced from real open data (`hazard-service/export_snapshot.py`) and currently
contains only `fixed_camera` rows, so the other five marker types (mobile_camera,
police, accident, hazard, traffic_jam) cannot be verified on a device.

This script writes a *debug-source-set* override
(`android/app/src/debug/assets/hazards/spain.hazards`) that keeps every real
fixed_camera row and adds synthetic rows for the five user-report types as tight
clusters over Madrid and Barcelona, so a QA build shows all six plate colours and
glyphs at one zoom. Release builds keep the production asset untouched.

Format matches `hazard-service/export_snapshot.py`:
  gzip + UTF-8 JSON Lines; line 1 header, lines 2..n hazard objects.

Usage (from the repo root):
  python3 android/libs/hazards/qa/make_debug_snapshot.py
"""
import gzip
import json
import os
import sys
from datetime import datetime, timedelta, timezone

def _repo_root():
    # .../<repo>/android/libs/hazards/qa/make_debug_snapshot.py
    here = os.path.abspath(__file__)
    for _ in range(5):
        here = os.path.dirname(here)
    return here


REPO = _repo_root()
PROD = os.path.join(REPO, "android", "app", "src", "main", "assets", "hazards", "spain.hazards")
OUT = os.path.join(REPO, "android", "app", "src", "debug", "assets", "hazards", "spain.hazards")

# Clusters the QA pass pans to (Madrid, Barcelona). One of each user-report type
# per cluster, plus real fixed cameras already present around both cities.
CLUSTERS = {
    "madrid": (40.4168, -3.7038),
    "barcelona": (41.3874, 2.1686),
}
# The five non-fixed types; each gets a distinct cardinal offset so the markers do
# not overlap on screen.
USER_TYPES = [
    ("mobile_camera", 0.004, 0.000),
    ("police", 0.000, 0.004),
    ("accident", -0.004, 0.000),
    ("hazard", 0.000, -0.004),
    ("traffic_jam", 0.003, 0.003),
]


def read_prod(path):
    header = None
    rows = []
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            if header is None:
                header = obj
                continue
            rows.append(obj)
    if header is None:
        sys.exit("production snapshot has no header")
    return header, rows


def main():
    header, rows = read_prod(PROD)
    now = datetime.now(timezone.utc).replace(microsecond=0)
    now_s = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    # User reports expire server-side; keep the synthetic rows active for a week
    # so a QA build does not silently drop them.
    expires_s = (now + timedelta(days=7)).strftime("%Y-%m-%dT%H:%M:%SZ")

    synthetic = []
    for cluster, (lat, lon) in CLUSTERS.items():
        for wire, dlat, dlon in USER_TYPES:
            synthetic.append(
                {
                    "id": "qa-%s-%s" % (cluster, wire),
                    "type": wire,
                    "lat": round(lat + dlat, 5),
                    "lon": round(lon + dlon, 5),
                    "created_at": now_s,
                    "expires_at": expires_s,
                    "confirms": 0,
                    "dismisses": 0,
                }
            )

    out_header = dict(header)
    out_header["server_time"] = now_s
    out_header["count"] = len(rows) + len(synthetic)
    out_header["qa_synthetic"] = {t: 2 for t, _, _ in USER_TYPES}

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as gz:
            gz.write((json.dumps(out_header, ensure_ascii=False) + "\n").encode("utf-8"))
            for row in rows + synthetic:
                gz.write((json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))

    by_type = {}
    for row in rows + synthetic:
        by_type[row["type"]] = by_type.get(row["type"], 0) + 1
    print("wrote", OUT)
    print("rows:", out_header["count"], "by type:", by_type)
    print("size:", os.path.getsize(OUT), "bytes")


if __name__ == "__main__":
    main()

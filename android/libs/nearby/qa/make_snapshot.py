#!/usr/bin/env python3
"""Generate the bundled offline PLACES seed for Scar Hazard Maps (SCA-149 wave 4).

The production `*.places` snapshot is produced from real open data by the backend
(`hazard-service/export_places.py`, owned by the Backend Engineer) and served by
`GET /places/region`. Until that dataset is imported, this script writes a small
*seed* so the client is never blocked and on-device QA has fuel/SOS rows to show
offline.

Format is byte-compatible with `export_places.py` / `android/libs/nearby`
`NearbySnapshotLoader` (contract v1):
  gzip + UTF-8 JSON Lines; line 1 header {format_version:1, kind:"place_snapshot"},
  lines 2..n place rows (kind,id,name,lat,lon, optional brand/address/prices/...).

Every row is derived from OpenStreetMap-style tags (amenity=fuel, emergency=*);
no Waze feed, no scraping. Prices, where present, are the shape of the MITERD
open fuel-price dataset (euros per litre) and are clearly synthetic here.

Usage (from the repo root):
  python3 android/libs/nearby/qa/make_snapshot.py
"""
import gzip
import json
import os
from datetime import datetime, timezone


def _repo_root():
    here = os.path.abspath(__file__)
    for _ in range(5):  # .../<repo>/android/libs/nearby/qa/make_snapshot.py
        here = os.path.dirname(here)
    return here


REPO = _repo_root()
OUT = os.path.join(REPO, "android", "app", "src", "main", "assets", "nearby", "spain.places")
BBOX = [27.5, -18.5, 44.5, 4.5]  # Spain + Balearics + Canaries (matches HazardRegions.SPAIN)

# (cluster) -> centre; rows are offset so they spread across a city, not stack.
CENTRES = {
    "madrid": (40.4168, -3.7038),
    "barcelona": (41.3874, 2.1686),
    "zaragoza": (41.6488, -0.8891),
}

# amenity=fuel stations. Prices (EUR/litre) are present for some rows only, so the
# "No price" path is exercised on device.
FUEL = [
    ("Repsol", "diesel", 1.539, "euro95", 1.649),
    ("Cepsa", "diesel", 1.529, "euro95", 1.635, "lpg", 0.999),
    ("BP", "diesel", 1.559, "euro95", 1.669, "euro98", 1.799),
    ("Galp", None, None),  # open data has the station but no price feed for it
    ("Shell", "euro95", 1.612),
]

# emergency=*/amenity=* SOS providers.
SOS = [
    ("emergency_phone", "SOS point", None),
    ("defibrillator", "AED", None),
    ("fire_station", "Bomberos", "+34 900 100 000"),
    ("police", "Policía Nacional", "+34 091"),
    ("hospital", "Hospital", "+34 900 200 000"),
    ("doctor", "Centro de salud", None),
    ("other", "Protección Civil", None),
]


def main():
    now = datetime.now(timezone.utc).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
    rows = []
    for cluster, (clat, clon) in CENTRES.items():
        for i, spec in enumerate(FUEL):
            brand = spec[0]
            prices = {}
            for k in range(1, len(spec), 2):
                grade, value = spec[k], spec[k + 1]
                if grade is not None:
                    prices[grade] = value
            row = {
                "kind": "fuel",
                "id": "osm-%s-fuel-%d" % (cluster, i),
                "name": "%s %s" % (brand, cluster.title()),
                "lat": round(clat + 0.003 * (i - 2), 5),
                "lon": round(clon + 0.004 * (i - 2), 5),
                "brand": brand,
                "address": "Calle Ejemplo %d" % (10 + i),
                "opening_hours": "Mo-Su 00:00-24:00",
                "osm_id": "node/%d" % (900000000 + i),
            }
            if prices:
                row["prices"] = prices
                row["currency"] = "EUR"
                row["price_updated_at"] = now
            rows.append(row)
        for i, (category, name, phone) in enumerate(SOS):
            row = {
                "kind": "sos",
                "id": "osm-%s-sos-%d" % (cluster, i),
                "name": "%s %s" % (name, cluster.title()),
                "lat": round(clat - 0.002 * (i - 3), 5),
                "lon": round(clon - 0.003 * (i - 3), 5),
                "category": category,
                "osm_id": "node/%d" % (950000000 + i),
            }
            if phone:
                row["phone"] = phone
            rows.append(row)

    header = {
        "format_version": 1,
        "kind": "place_snapshot",
        "server_time": now,
        "bbox": BBOX,
        "count": len(rows),
        "seed": True,  # marks this as the bundled stub, not the backend export
    }

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as gz:
            gz.write((json.dumps(header, ensure_ascii=False) + "\n").encode("utf-8"))
            for row in rows:
                gz.write((json.dumps(row, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) + b"\n")

    by_kind = {}
    for row in rows:
        by_kind[row["kind"]] = by_kind.get(row["kind"], 0) + 1
    print("wrote", OUT)
    print("rows:", len(rows), "by kind:", by_kind, "size:", os.path.getsize(OUT), "bytes")


if __name__ == "__main__":
    main()

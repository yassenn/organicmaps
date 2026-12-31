#!/usr/bin/env python3
"""Makes countries.json for the maps in a folder: sizes, hashes and version are set, regions without a map are left out.

Usage: make_countries.py <data/countries.json> <folder with .mwm files> <yymmdd> <out.json>
"""
import json, os, sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "post_generation"))
from hierarchy_to_countries import HASH_KEY, file_hash_base64  # noqa: E402

src, maps, version, out = sys.argv[1:]
left = {f[:-4] for f in os.listdir(maps) if f.endswith(".mwm")}


def keep(node):
    if "g" in node:
        node["g"] = [c for c in node["g"] if keep(c)]
        return bool(node["g"])
    path = os.path.join(maps, node["id"] + ".mwm")
    if not os.path.exists(path):
        return False
    left.discard(node["id"])
    node["s"] = os.path.getsize(path)
    node[HASH_KEY] = file_hash_base64(path)
    return True


root = json.load(open(src, encoding="utf-8"))
root["v"] = int(version)
keep(root)
if left:
    sys.exit(f"Not in {src}: {sorted(left)}")
with open(out, "w", encoding="utf-8") as f:
    json.dump(root, f, ensure_ascii=False, indent=1)

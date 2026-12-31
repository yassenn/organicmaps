#!/usr/bin/env python3
"""Picks the areas and city outlines that World.mwm needs, by size instead of by tags.

World.mwm keeps areas from 0.0025 square degrees (about 5 by 5 km), so there is no need to load the points of
millions of ponds. The size is estimated from a few points of every way:

  pick_world_areas.py samples <rel.opl> <ways.opl> <sample node ids>
  pick_world_areas.py pick <rel.opl> <ways.opl> <sample nodes.opl> <places.opl> <relation ids> <way ids>

Files are in osmium's OPL format; "-" isn't supported, use a pipe like <(osmium cat ... -f opl).
"""
import array, math, sys
import numpy as np

SAMPLES = 8
LONG_WAY = 50
# There are too many ponds to look at all of them. A lake of 5 km has more points than that.
MIN_WATER_NODES = 12
# In mercator degrees. An area of 0.0025 is at least 0.05 wide or high; its points may show only a part of it.
MIN_SIZE = 0.025
AREA_TAGS = {"natural": {"water", "lake", "glacier", "desert"}, "landuse": {"reservoir", "salt_pond"},
             "waterway": {"riverbank"}, "leisure": {"nature_reserve"},
             "boundary": {"national_park", "aboriginal_lands"}}
ISLANDS = {"island", "islet", "archipelago"}


def fields(path):
    """(id, tags, members or nodes) of every line."""
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split(" ")
            tags = refs = ""
            for p in parts[1:]:
                if p[:1] == "T":
                    tags = p[1:]
                elif p[:1] in "MN":
                    refs = p[1:]
            yield int(parts[0][1:]), dict(t.split("=", 1) for t in tags.split(",") if t), refs


def is_area(tags):
    if tags.get("boundary") == "protected_area" and tags.get("protect_class") in ("1", "1a", "1b"):
        return True
    if tags.get("natural") == "sand" and "desert" in tags:
        return True
    return tags.get("place") in ISLANDS or any(tags.get(k) in v for k, v in AREA_TAGS.items())


def sample(refs):
    ids = refs.split(",")
    count = SAMPLES if len(ids) >= LONG_WAY else SAMPLES // 2
    return [int(ids[i % count * len(ids) // count][1:].split("x")[0]) for i in range(SAMPLES)]


def read_ways(rel_path, ways_path):
    """Area relations with their ways, boundary relations, and the ways of areas with some of their points."""
    rels, boundaries = {}, []
    for i, tags, refs in fields(rel_path):
        if is_area(tags):
            rels[i] = [int(m[1:].split("@")[0]) for m in refs.split(",") if m[:1] == "w"]
        if tags.get("boundary") == "administrative" and tags.get("admin_level", "") in map(str, range(4, 13)):
            linked = {int(m[1:].split("@")[0]) for m in refs.split(",")
                      if m[:1] == "n" and m.split("@")[1] in ("admin_centre", "label")}
            boundaries.append((i, tags.get("name"), linked))
    members = {w for ways in rels.values() for w in ways}
    way_ids, own, points = array.array("q"), array.array("b"), array.array("q")
    for i, tags, refs in fields(ways_path):
        area = is_area(tags) and refs.count(",") >= (MIN_WATER_NODES if tags.get("natural") == "water" else 3)
        if refs and (area or i in members):
            way_ids.append(i)
            own.append(area)
            points.extend(sample(refs))
    return rels, boundaries, np.array(way_ids), np.array(own, bool), np.array(points).reshape(-1, SAMPLES)


def samples(rel_path, ways_path, out):
    points = read_ways(rel_path, ways_path)[-1]
    with open(out, "w") as f:
        f.writelines(f"{i}\n" for i in np.unique(points))


def pick(rel_path, ways_path, nodes_path, places_path, out_rels, out_ways):
    ids, xs, ys = array.array("q"), array.array("d"), array.array("d")
    with open(nodes_path) as f:
        for line in f:
            head, _, xy = line.rpartition(" x")
            x, _, y = xy.partition(" y")
            if x and y:
                ids.append(int(head.partition(" ")[0][1:]))
                xs.append(float(x))
                ys.append(float(y))
    order = np.argsort(np.array(ids))
    ids, xs, ys = np.array(ids)[order], np.array(xs)[order], np.array(ys)[order]
    ys = np.degrees(np.log(np.tan(math.pi / 4 + np.radians(np.clip(ys, -85, 85)) / 2)))
    del order

    rels, boundaries, way_ids, own, points = read_ways(rel_path, ways_path)
    at = np.minimum(np.searchsorted(ids, points), len(ids) - 1)
    known = ids[at] == points
    x, y = np.where(known, xs[at], np.nan), np.where(known, ys[at], np.nan)
    ok = known.any(axis=1)
    way_ids, own, x, y = way_ids[ok], own[ok], x[ok], y[ok]
    boxes = np.stack([np.nanmin(x, 1), np.nanmin(y, 1), np.nanmax(x, 1), np.nanmax(y, 1)], 1)

    del at, known, x, y, points, xs, ys

    size = np.maximum(boxes[:, 2] - boxes[:, 0], boxes[:, 3] - boxes[:, 1])
    ways = way_ids[own & (size >= MIN_SIZE)].tolist()
    order = np.argsort(way_ids)
    way_ids, boxes = way_ids[order], boxes[order]
    picked = set()
    for r, members in rels.items():
        rows = np.searchsorted(way_ids, members)
        rows = [k for k, w in zip(rows, members) if k < len(way_ids) and way_ids[k] == w]
        if rows:
            b = boxes[rows]
            if max(b[:, 2].max() - b[:, 0].min(), b[:, 3].max() - b[:, 1].min()) >= MIN_SIZE:
                picked.add(r)

    # City outlines, see RoutingCityBoundariesCollector: boundaries with a city or town as a member or as a name.
    towns = {i: tags.get("name") for i, tags, _ in fields(places_path) if tags.get("place") in ("city", "town")}
    names = set(towns.values()) - {None}
    picked.update(i for i, name, linked in boundaries if linked & towns.keys() or (not linked and name in names))

    if not ways or not picked:
        sys.exit("No areas found, the input is broken")
    with open(out_rels, "w") as f:
        f.writelines(f"r{i}\n" for i in sorted(picked))
    with open(out_ways, "w") as f:
        f.writelines(f"w{i}\n" for i in sorted(ways))
    print(f"{len(ways)} ways, {len(picked)} relations")


if __name__ == "__main__":
    {"samples": samples, "pick": pick}[sys.argv[1]](*sys.argv[2:])

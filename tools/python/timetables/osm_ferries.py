"""Ferry lines of OpenStreetMap, for crossings whose operators publish no timetable.

OpenStreetMap knows the ports, the operators and often the duration, but not when a ferry leaves. Such a line gets a
sailing for every hour of the day, marked with NO_CLOCK, only so that the search can find the way across. The app never
shows those hours: it says that the times are not known.
"""

import collections
import json
import math
import re
import unicodedata

import fetch
import ttformat as tf

NO_CLOCK_STARTS = range(6 * 60, 23 * 60, 60)
SPEED_KMH = 30  # Without a duration.
SAME_PORT_M = 1000  # Melilla and the port of Nador are 1.7 km apart.
MIN_LENGTH_M = 1500  # Shorter ones are on the map as a part of the road.
MAX_LENGTH_M = 2200000
PLACE_RANKS = {"city": 0, "town": 1, "island": 2, "village": 2, "islet": 3, "suburb": 3, "neighbourhood": 4,
               "hamlet": 4}


def meters(a, b):
    dy, dx = (a[0] - b[0]) * 111195, (a[1] - b[1]) * 111195 * math.cos(math.radians((a[0] + b[0]) / 2))
    return math.hypot(dx, dy)


def plain(text):
    text = unicodedata.normalize("NFKD", text.lower())
    return re.sub(r"[^a-z0-9]+", " ", "".join(c for c in text if not unicodedata.combining(c))).strip()


def minutes(text):
    """01:30, 90 or PT1H30M."""
    text = (text or "").strip()
    if match := re.fullmatch(r"(\d{1,3}):(\d{2})(?::\d{2})?", text):
        return int(match[1]) * 60 + int(match[2])
    if match := re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?", text):
        return int(match[1] or 0) * 60 + int(match[2] or 0) or None
    return int(text) if re.fullmatch(r"\d{1,4}", text) and int(text) > 0 else None


def ends_of_name(name):
    """"Tanger - Tarifa / طنجة - طريفة" -> ["Tanger", "Tarifa"]"""
    for part in re.split(r"\s*[/;|]\s*", name or ""):
        ends = [re.sub(r"[^\x00-\u024f\u2010-\u2015’]+|\([^)]*\)", "", e).strip(" :,") for e in
                re.split(r"\s*(?:[–—↔⇄⇔>]|\s-\s|-(?=[A-ZÁÉÍÓÚ])|<)\s*", part)]
        ends = [e for e in ends if e]
        if len(ends) == 2:
            return ends
    return None


def join(lines):
    """Puts the parts of a route end to end. None when they do not make one line."""
    lines = [list(line) for line in lines if len(line) > 1]
    if not lines:
        return None
    path = lines.pop(0)
    while lines:
        for i, line in enumerate(lines):
            for candidate in (line, line[::-1]):
                if meters(path[-1], candidate[0]) < 50:
                    path += candidate[1:]
                elif meters(path[0], candidate[-1]) < 50:
                    path[:0] = candidate[:-1]
                else:
                    continue
                break
            else:
                continue
            del lines[i]
            break
        else:
            return None
    return path


def read_lines(elements):
    """(tags, path) for each ferry line, those that are only parts of a route left out."""
    parts = set()
    for item in elements:
        members = [m for m in item.get("members", []) if m.get("type") == "way"]
        if item["type"] == "relation" and len(members) > 1:
            parts.update(m["ref"] for m in members)
    for item in elements:
        tags = item.get("tags", {})
        if tags.get("access") in ("no", "private") or tags.get("foot") == "no":
            continue
        if item["type"] == "way" and item["id"] not in parts:
            yield tags, [(p["lat"], p["lon"]) for p in item.get("geometry", []) if p]
        elif item["type"] == "relation":
            path = join([[(p["lat"], p["lon"]) for p in m.get("geometry", []) if p]
                         for m in item.get("members", []) if m.get("type") == "way"])
            if path:
                yield tags, path


def name_port(port, places, wanted):
    """The spelling of the line's name when a place of that name is near, otherwise the most important near place."""
    near = [(name, rank, meters(port, at)) for name, rank, at in places if abs(at[0] - port[0]) < 0.12 and
            meters(port, at) < 9000]
    for end in wanted or []:
        for name, _, _ in near:
            a, b = plain(name), plain(end)
            if a and b and (a in b or b in a):
                return end, True
    near = [n for n in near if n[1] <= 2] or near
    return (min(near, key=lambda n: n[1] * 3000 + n[2])[0], False) if near else ("", False)


class OsmFerries:
    """Looks like build_timetable.Feed to the region."""

    def __init__(self, config, path, first_day, days, elements, places):
        self.config, self.dropped = config, collections.Counter()
        self.tables = None
        self.valid = (first_day, first_day + days - 1)
        self.agencies, self.routes, self.stops, self.trips, self.lines = {}, {}, {}, [], {}
        always = frozenset(range(days))
        places = [(p["tags"].get("name:es") or p["tags"]["name"], PLACE_RANKS.get(p["tags"].get("place"), 5),
                   (p.get("center") or p)["lat"] and ((p.get("center") or p)["lat"], (p.get("center") or p)["lon"]))
                  for p in places if p.get("tags", {}).get("name") and (p.get("center") or p).get("lat")]
        ports, crossings = [], {}
        for tags, line in read_lines(elements):
            if len(line) < 2:
                continue
            length = sum(meters(a, b) for a, b in zip(line, line[1:]))
            if meters(line[0], line[-1]) < 500 or not MIN_LENGTH_M <= length <= MAX_LENGTH_M:
                self.dropped["round trips, short and very long lines"] += 1
                continue
            wanted = [tags["from"], tags["to"]] if tags.get("from") and tags.get("to") and "/" not in tags["from"] \
                else ends_of_name(tags.get("name:es") or tags.get("name"))
            ends = []
            names = [name_port(p, places, wanted) for p in (line[0], line[-1])]
            if wanted and names[0][1] != names[1][1]:  # One end is known, so the other one is the rest of the name.
                known = 0 if names[0][1] else 1
                other = wanted[1] if names[known][0] == wanted[0] else wanted[0]
                names[1 - known] = (other, True)
            for (name, _), point in zip(names, (line[0], line[-1])):
                for i, (at, _) in enumerate(ports):
                    if meters(at, point) < SAME_PORT_M:
                        ends.append(i)
                        break
                else:
                    ends.append(len(ports))
                    ports.append((point, name))
            if ends[0] == ends[1] or not all(ports[e][1] for e in ends) or \
                    plain(ports[ends[0]][1]) == plain(ports[ends[1]][1]):
                self.dropped["lines without two named ports"] += 1
                continue
            key = tuple(sorted(ends))
            duration = minutes(tags.get("duration"))
            operators = [o.strip() for o in re.split(r"[/;,]", tags.get("operator", "")) if o.strip()]
            found = crossings.setdefault(key, {"line": line if ends[0] == key[0] else line[::-1], "operators": [],
                                               "duration": None, "length": length})
            found["operators"] += [o for o in operators if plain(o) not in map(plain, found["operators"])]
            found["duration"] = min(filter(None, (found["duration"], duration)), default=None)

        for i, (at, name) in enumerate(ports):
            key = "p%d" % i
            self.stops[key] = (round(at[0] * 1e6), round(at[1] * 1e6), name, "", key, self.zone_of(at, name))
        for number, ((a, b), found) in enumerate(crossings.items()):
            duration = found["duration"] or round(found["length"] / 1000 / SPEED_KMH * 60) + 10
            operator = " / ".join(found["operators"][:6])
            agency = operator or "?"
            self.agencies[agency] = (operator, "", config["zone"])
            for way, (x, y) in enumerate(((a, b), (b, a))):
                key = "%d-%d" % (number, way)
                self.routes[key] = (agency, "", "%s - %s" % (ports[x][1], ports[y][1]), 4, None, None)
                self.lines[key] = found["line"] if way == 0 else found["line"][::-1]
                for start in NO_CLOCK_STARTS:
                    self.trips.append((key, always, "", "", key, start, tf.NO_CLOCK,
                                       (("p%d" % x, 0), ("p%d" % y, 0)), (0, 0, duration, duration)))
        if not self.trips:
            raise fetch.FeedError("no ferry line")
        self.agency = next(iter(self.agencies))
        self.valid_of = dict.fromkeys(self.agencies, self.valid)

    def zone_of(self, at, name):
        if name in self.config.get("zone_names", {}):
            return self.config["zone_names"][name]
        for zone, (south, west, north, east) in self.config.get("zone_boxes", {}).items():
            if south <= at[0] <= north and west <= at[1] <= east:
                return zone
        return ""

    def signatures(self):
        return set()

    def shapes(self, wanted):
        return {key: line for key, line in self.lines.items() if key in wanted}


def load(config, paths, first_day, days):
    try:
        data = []
        for path in paths:
            with open(path, encoding="utf-8") as source:
                data.append(json.load(source)["elements"])
        return OsmFerries(config, paths[0], first_day, days, *data)
    except (OSError, ValueError, KeyError, TypeError) as error:
        raise fetch.FeedError("the ferry lines cannot be read: %r" % error) from error

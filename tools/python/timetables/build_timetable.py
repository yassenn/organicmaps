#!/usr/bin/env python3
"""Turns the public transport feeds of a region into one compact timetable file for the phone.

  python3 -I build_timetable.py feeds/es.json --work ~/timetables --out ~/timetables/es.sctt

Feeds are downloaded once to <work>/feeds and read from there. Neither they nor the result belong in the repository.
"""

import argparse
import array
import collections
import datetime
import json
import math
import os
import statistics
import sys
import time
import zoneinfo

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch  # noqa: E402
import osm_ferries  # noqa: E402
import ttformat as tf  # noqa: E402

EPOCH = datetime.date(1970, 1, 1)
MAX_MISSING = 0.1  # Of the feeds. With more failed downloads the timetable from before is better than a new one.
UTC = datetime.timezone.utc
# pickup_type and drop_off_type: not at all, or only for those who phone the operator before.
NOT_FOR_ALL = ("1", "2")
MAX_START = 0xFFFF
SHAPE_TOLERANCE_M = 12
WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")


def day_number(text):
    try:
        return (datetime.datetime.strptime(text, "%Y%m%d").date() - EPOCH).days
    except ValueError:
        return None


def seconds(text):
    """Seconds after noon minus 12 hours; hours go past 24 on the night of the service day."""
    parts = text.split(":")
    if len(parts) < 2 or not all(p.strip().isdigit() for p in parts):
        return None
    h, m, s = (int(p) for p in (parts + ["0"])[:3])
    return h * 3600 + m * 60 + s if m < 60 and s < 60 and h < 240 else None


def number(text, default=0):
    try:
        return int(text)
    except ValueError:
        return default


def color(text):
    try:
        return int(text, 16) if len(text) == 6 else None
    except ValueError:
        return None


def zone_or_none(name):
    try:
        return zoneinfo.ZoneInfo(name)
    except (zoneinfo.ZoneInfoNotFoundError, ValueError, OSError):
        return None


def day_origin(zone, day):
    """The utc second from which the times of a service day count: noon minus 12 hours, also when clocks change."""
    noon = datetime.datetime.combine(EPOCH + datetime.timedelta(day), datetime.time(12), zone)
    return int(noon.timestamp()) - 12 * 3600


def zone_changes(zone, first_day, days):
    """(utc second, offset) for each change of the clock, found hour by hour."""
    start = first_day * 86400 - 2 * 86400
    changes = [(0, int(datetime.datetime.fromtimestamp(start, zone).utcoffset().total_seconds()))]
    for second in range(start, (first_day + days + 4) * 86400, 1800):
        offset = int(datetime.datetime.fromtimestamp(second, zone).utcoffset().total_seconds())
        if offset != changes[-1][1]:
            changes.append((second, offset))
    return changes


def simplify(points, tolerance=SHAPE_TOLERANCE_M):
    """Douglas-Peucker on (lat, lon) in degrees."""
    if len(points) < 3:
        return points
    kx = 111320 * math.cos(math.radians(points[0][0]))
    flat = [(lon * kx, lat * 110540) for lat, lon in points]
    keep, stack = {0, len(points) - 1}, [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        (ax, ay), (bx, by) = flat[a], flat[b]
        dx, dy = bx - ax, by - ay
        norm, worst, at = dx * dx + dy * dy, tolerance * tolerance, -1
        for i in range(a + 1, b):
            x, y = flat[i][0] - ax, flat[i][1] - ay
            t = max(0.0, min(1.0, (x * dx + y * dy) / norm)) if norm else 0.0
            d = (x - t * dx) ** 2 + (y - t * dy) ** 2
            if d > worst:
                worst, at = d, i
        if at >= 0:
            keep.add(at)
            stack += [(a, at), (at, b)]
    return [points[i] for i in sorted(keep)]


def fill_times(calls):
    """Stops without a time get one in proportion between the neighbours that have one. None if that cannot work."""
    timed = [i for i, c in enumerate(calls) if c[0] is not None]
    if len(timed) < 2 or timed[0] != 0 or timed[-1] != len(calls) - 1:
        return None
    for a, b in zip(timed, timed[1:]):
        start, end = calls[a][1], calls[b][0]
        for i in range(a + 1, b):
            calls[i][0] = calls[i][1] = start + (end - start) * (i - a) // (b - a)
    last = 0
    for c in calls:
        if c[0] < last or c[1] < c[0]:
            return None  # Travels back in time.
        last = c[1]
    return calls


class Feed:
    """One feed, reduced to the trips that run within the days of the file."""

    def __init__(self, config, path, first_day, days):
        self.config, self.first_day, self.days = config, first_day, days
        self.tables = fetch.Tables(path)
        self.dropped = collections.Counter()
        for table in ("stops", "routes", "trips", "stop_times"):
            if table not in self.tables:
                raise fetch.FeedError("%s.txt is missing" % table)
        self.read_agencies()
        self.read_services()
        self.read_stops()
        self.read_trips()

    def read_agencies(self):
        self.agencies = {}
        columns = ("agency_id", "agency_name", "agency_url", "agency_timezone")
        for key, name, url, zone in self.tables.rows("agency", *columns):
            zone = zone if zone_or_none(zone) else self.config.get("zone")
            if zone:
                self.agencies[key] = (name or self.config["name"], url if url.startswith("http") else "", zone)
        if not self.agencies:
            if not self.config.get("zone"):
                raise fetch.FeedError("no agency with a known time zone")
            self.agencies[""] = (self.config["name"], "", self.config["zone"])
        self.agency = next(iter(self.agencies))

    def read_services(self):
        """service id -> set of days, counted from the first day of the file."""
        self.services, first, days = {}, self.first_day, self.days
        self.feed_end = None
        columns = ("service_id",) + WEEKDAYS + ("start_date", "end_date")
        for row in self.tables.rows("calendar", *columns):
            start, end = day_number(row[8]), day_number(row[9])
            if start is None or end is None:
                self.dropped["calendars without dates"] += 1
                continue
            on = [value == "1" for value in row[1:8]]
            self.services.setdefault(row[0], set()).update(
                d - first for d in range(max(start, first), min(end, first + days - 1) + 1) if on[(d + 3) % 7])
        for service, date, kind in self.tables.rows("calendar_dates", "service_id", "date", "exception_type"):
            day = day_number(date)
            if day is not None and first <= day < first + days:
                active = self.services.setdefault(service, set())
                (active.discard if kind == "2" else active.add)(day - first)
        for start, end in self.tables.rows("feed_info", "feed_start_date", "feed_end_date"):
            self.feed_end = day_number(end)
        if self.feed_end is not None:
            for active in self.services.values():
                active.difference_update([d for d in active if d + first > self.feed_end])
        self.services = {k: frozenset(v) for k, v in self.services.items() if v}
        if not self.services:
            raise fetch.FeedError("expired: no service from %s on" % (EPOCH + datetime.timedelta(first)))

    def read_stops(self):
        self.stops, parents = {}, {}
        rows = list(self.tables.rows("stops", "stop_id", "stop_name", "stop_lat", "stop_lon", "location_type",
                                     "parent_station", "stop_timezone", "platform_code"))
        where, names = {}, {}
        for key, name, lat, lon, _, parent, _, _ in rows:
            parents[key], names[key] = parent, name
            try:
                lat, lon = float(lat), float(lon)
                if abs(lat) <= 90 and abs(lon) <= 180 and (abs(lat) > 0.01 or abs(lon) > 0.01):
                    where[key] = (round(lat * 1e6), round(lon * 1e6))
            except ValueError:
                pass
        for key, name, _, _, kind, parent, zone, platform in rows:
            at = where.get(key) or where.get(parent)
            if at is None:
                self.dropped["stops without a place"] += 1
                continue
            zone = self.config.get("stop_zones", {}).get(key) or (zone if zone and zone_or_none(zone) else "")
            self.stops[key] = (at[0], at[1], name or names.get(parent, ""), platform, parent or key, zone)
        self.children = collections.defaultdict(list)
        for key, parent in parents.items():
            self.children[parent or key].append(key)

    def read_trips(self):
        self.routes = {}
        for key, agency, short, long, kind, fill, ink in self.tables.rows(
                "routes", "route_id", "agency_id", "route_short_name", "route_long_name", "route_type", "route_color",
                "route_text_color"):
            self.routes[key] = (agency if agency in self.agencies else self.agency, short, long, number(kind, 1700),
                                color(fill), color(ink))
        # trip id -> [route, service, headsign, name, shape, calls as sequence, arrival, departure, stop, flags]
        trips, stop_ids, stop_index = {}, [], {}
        for route, service, key, sign, name, shape in self.tables.rows(
                "trips", "route_id", "service_id", "trip_id", "trip_headsign", "trip_short_name", "shape_id"):
            if service not in self.services:
                self.dropped["trips on other dates"] += 1
            elif route not in self.routes:
                self.dropped["trips of an unknown line"] += 1
            else:
                trips[key] = (route, service, sign, name, shape, array.array("i"))
        for key, arrival, departure, stop, sequence, on, off in self.tables.rows(
                "stop_times", "trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "pickup_type",
                "drop_off_type"):
            trip = trips.get(key)
            if trip is None:
                continue
            index = stop_index.get(stop)
            if index is None:
                if stop not in self.stops:
                    self.dropped["calls at an unknown stop"] += 1
                    continue
                index = stop_index[stop] = len(stop_ids)
                stop_ids.append(stop)
            a, d = seconds(arrival), seconds(departure)
            a, d = (d if a is None else a), (a if d is None else d)
            trip[5].extend((number(sequence), -1 if a is None else a, -1 if d is None else d, index,
                            (on in NOT_FOR_ALL) | (off in NOT_FOR_ALL) << 1))
        frequencies = collections.defaultdict(list)
        for key, start, end, headway, exact in self.tables.rows("frequencies", "trip_id", "start_time", "end_time",
                                                                "headway_secs", "exact_times"):
            start, end, headway = seconds(start), seconds(end), number(headway)
            if start is not None and end is not None and headway >= 30:
                frequencies[key].append((start, min(end, start + 48 * 3600), headway, exact == "1"))

        self.trips = []  # (route, days, sign, name, shape, start minute, headway, stops with flags, profile)
        local = self.config.get("times") == "stop_local"
        for key, (route, service, sign, name, shape, raw) in trips.items():
            calls = sorted(tuple(raw[i:i + 5]) for i in range(0, len(raw), 5))
            calls = [[None if c[1] < 0 else c[1], None if c[2] < 0 else c[2], c[3], c[4]] for c in calls]
            variants = self.shifted(calls, stop_ids, route, service) if local else [(self.services[service], calls)]
            for active, calls in variants:
                calls = fill_times(calls) if len(calls) > 1 else None
                if calls is None:
                    self.dropped["trips with unusable times"] += 1
                    continue
                stops = tuple((stop_ids[c[2]], c[3]) for c in calls)
                begin = calls[0][0]
                for start, headway in self.starts_of(frequencies.get(key), begin):
                    minute = start // 60
                    profile = []
                    for c in calls:
                        profile += [(c[0] - begin + start) // 60 - minute, (c[1] - begin + start) // 60 - minute]
                    if minute > MAX_START or profile[-1] > 0xFFFF:
                        self.dropped["trips with unusable times"] += 1
                        continue
                    self.trips.append((route, active, sign, name, shape, minute, headway, stops, tuple(profile)))
        if not self.trips:
            raise fetch.FeedError("no usable trip")
        self.find_end()

    @staticmethod
    def starts_of(frequencies, begin):
        if not frequencies:
            return [(begin, 0)]
        return [(start, 0 if exact else max(1, round(headway / 60)))
                for first, end, headway, exact in frequencies for start in range(first, max(end, first + 1), headway)]

    def shifted(self, calls, stop_ids, route, service):
        """Some ferry feeds give the time on the clock of each port, against the rules. The clocks differ by season."""
        agency_zone = zone_or_none(self.agencies[self.routes[route][0]][2])
        zones = [zone_or_none(self.stops[stop_ids[c[2]]][5] or agency_zone.key) for c in calls]
        groups = collections.defaultdict(set)
        for day in self.services[service]:
            noon = datetime.datetime.combine(EPOCH + datetime.timedelta(self.first_day + day), datetime.time(12), UTC)
            home = noon.astimezone(agency_zone).utcoffset()
            groups[tuple(int((home - noon.astimezone(z).utcoffset()).total_seconds()) for z in zones)].add(day)
        result = []
        for shifts, days in groups.items():
            moved = [[c[0] if c[0] is None else c[0] + s, c[1] if c[1] is None else c[1] + s, c[2], c[3]]
                     for c, s in zip(calls, shifts)]
            if moved[0][0] is not None and moved[0][0] < 0:
                self.dropped["trips before the start of the day"] += 1
                continue
            result.append((frozenset(days), moved))
        return result

    def find_end(self):
        """A feed often ends with a few stray trips months ahead. It counts as valid while at least half of the usual
        number of trips for that weekday run; what comes after is left out, so that nobody trusts it. Each operator of
        a feed has its own end."""
        by_agency = collections.defaultdict(list)
        for trip in self.trips:
            by_agency[self.routes[trip[0]][0]].append(trip)
        self.valid_of, self.trips = {}, []
        for agency, trips in by_agency.items():
            services = collections.Counter(t[1] for t in trips)
            first, end = self.dates_of(services)
            short = {active: frozenset(d for d in active if d <= end) for active in services}
            kept = [(t[0], short[t[1]]) + t[2:] for t in trips if short[t[1]]]
            if kept:
                self.trips += kept
                self.valid_of[agency] = (self.first_day + first, self.first_day + end)
        if not self.trips:
            raise fetch.FeedError("expired")
        self.valid = (min(v[0] for v in self.valid_of.values()), max(v[1] for v in self.valid_of.values()))

    def dates_of(self, services):
        """The first and the last valid day of trips, given as their sets of days with the number of trips."""
        counts = [0] * self.days
        for active, trips in services.items():
            for day in active:
                counts[day] += trips
        first = next((d for d, c in enumerate(counts) if c), 0)
        usual = {}
        for weekday in range(7):
            sample = [counts[d] for d in range(first, min(first + 28, self.days)) if d % 7 == weekday]
            usual[weekday] = statistics.median(sample) if sample else 0
        # A weekday that usually has no trips says nothing, unless that is true for all of them.
        is_rare = not any(usual.values())
        end = max((d for d, c in enumerate(counts) if c and (is_rare or usual[d % 7]) and c * 2 >= usual[d % 7]),
                  default=first)
        return first, min(end, self.config.get("max_days", self.days) - 1)

    def signature(self, trip):
        """What a trip looks like whoever publishes it: kind, first and last place within about a kilometre, times."""
        route, _, _, _, _, start, _, stops, profile = trip
        a, b = self.stops[stops[0][0]], self.stops[stops[-1][0]]
        return (tf.kind_of(self.routes[route][3]), a[0] // 10000, a[1] // 10000, b[0] // 10000, b[1] // 10000, start,
                profile[-1])

    def signatures(self):
        return {self.signature(trip) for trip in self.trips}

    def leave_out_known_operators(self, seen):
        """For a feed that collects many operators: keeps those that no feed before it has. Raises when none is left."""
        by_agency = collections.defaultdict(set)
        for trip in self.trips:
            by_agency[self.routes[trip[0]][0]].add(self.signature(trip))
        known = {a for a, trips in by_agency.items() if 2 * sum(x in seen for x in trips) > len(trips)}
        kept = [t for t in self.trips if self.routes[t[0]][0] not in known]
        self.dropped["trips of operators in other feeds"] += len(self.trips) - len(kept)
        if not kept:
            raise fetch.FeedError("duplicate: other feeds have all of its operators")
        self.trips = kept
        self.valid_of = {a: v for a, v in self.valid_of.items() if a not in known}
        self.valid = (min(v[0] for v in self.valid_of.values()), max(v[1] for v in self.valid_of.values()))

    def shapes(self, wanted):
        """The lines on the map. Without them a trip is drawn from stop to stop."""
        try:
            return self.read_shapes(wanted)
        except fetch.FeedError:
            self.dropped["damaged shapes"] += 1
            return {}

    def read_shapes(self, wanted):
        points = collections.defaultdict(list)
        for key, lat, lon, sequence in self.tables.rows("shapes", "shape_id", "shape_pt_lat", "shape_pt_lon",
                                                        "shape_pt_sequence"):
            if key in wanted:
                try:
                    lat, lon = float(lat), float(lon)
                except ValueError:
                    continue
                if abs(lat) <= 90 and abs(lon) <= 180:
                    points[key].append((number(sequence), lat, lon))
        return {key: simplify([p[1:] for p in sorted(value)]) for key, value in points.items() if len(value) > 1}


class Region:
    def __init__(self, name, first_day, days):
        self.name, self.first_day, self.days = name, first_day, days
        self.strings = tf.Strings()
        self.zones, self.sections = {}, {tag: [] for tag in tf.RECORDS}
        self.profiles, self.services, self.stops = {}, {}, []
        self.patterns, self.transfers, self.shape_bytes = [], {}, bytearray()
        self.station_count = 0

    def zone(self, name):
        if name not in self.zones:
            zone, changes = zone_or_none(name), self.sections[b"ZCHG"]
            found = zone_changes(zone, self.first_day, self.days)
            self.sections[b"ZONE"].append((self.strings.add(name), len(changes), len(changes) + len(found)))
            changes += [(at, offset, 0) for at, offset in found]
            self.sections[b"DAYS"] += [day_origin(zone, self.first_day + d) for d in range(self.days)]
            self.zones[name] = len(self.zones)
        return self.zones[name]

    def service(self, active):
        if active not in self.services:
            words = [0] * ((self.days + 31) // 32)
            for day in active:
                words[day >> 5] |= 1 << (day & 31)
            self.services[active] = len(self.services)
            self.sections[b"SERV"] += words
        return self.services[active]

    def profile(self, times):
        if times not in self.profiles:
            self.profiles[times] = len(self.sections[b"PROF"])
            self.sections[b"PROF"] += times
        return self.profiles[times]

    def add(self, feed, fetched_day):
        add, config, s = self.strings.add, feed.config, self.sections
        flags = (tf.FEED_UNOFFICIAL if config.get("unofficial") else 0) | (0 if feed.tables else tf.FEED_NO_CLOCK)
        # One entry for all operators whose data ends on the same day.
        indices = {}
        for valid in sorted(set(feed.valid_of.values()), key=lambda v: (v[1], v[0])):
            feed_index = indices[valid] = len(s[b"FEED"])
            s[b"FEED"].append((add(config["name"]), add(config["licence"]), add(config.get("licence_url")),
                               add(config["credit"]), add(config.get("credit_url")), add(config["sources"][0]["url"]),
                               valid[0], valid[1], fetched_day, flags))

        def feed_of(route):
            return indices[feed.valid_of[feed.routes[route][0]]]

        # A stop belongs to the operator there that ends last: until then it is not out of date.
        feed_at = {}
        for route, calls in {(t[0], t[7]) for t in feed.trips}:
            for stop, _ in calls:
                feed_at[stop] = max(feed_at.get(stop, 0), feed_of(route))  # In the order of their ends.

        agencies, lines, stops, stations = {}, {}, {}, {}

        def line_of(key):
            if key not in lines:
                agency, short, long, kind, fill, ink = feed.routes[key]
                if agency not in agencies:
                    name, url, zone = feed.agencies[agency]
                    agencies[agency] = len(s[b"AGCY"])
                    s[b"AGCY"].append((add(name), add(url), feed_of(key), self.zone(zone)))
                lines[key] = len(s[b"LINE"])
                s[b"LINE"].append((agencies[agency], tf.kind_of(kind), fill is not None, min(max(kind, 0), 0xFFFF), 0,
                                   add(short), add(long), fill or 0, ink if ink is not None else 0xFFFFFF))
            return lines[key]

        def stop_of(key):
            if key not in stops:
                lat, lon, name, platform, station, zone = feed.stops[key]
                if station not in stations:
                    stations[station] = self.station_count
                    self.station_count += 1
                stops[key] = len(self.stops)
                self.stops.append((lat, lon, add(name), add(platform), stations[station], feed_at[key],
                                   self.zone(zone or feed.agencies[feed.agency][2])))
            return stops[key]

        # The same run on other dates, or listed twice, is one trip.
        merged = collections.defaultdict(set)
        for route, active, sign, name, shape, start, headway, calls, profile in feed.trips:
            merged[route, calls, start, profile, headway, sign, name, shape].update(active)
        grouped = collections.defaultdict(list)
        for (route, calls, start, profile, headway, sign, name, shape), active in merged.items():
            grouped[route, calls].append((start, profile, headway, sign, name, shape, frozenset(active)))
        shape_at = {}
        for key, points in feed.shapes({t[5] for trips in grouped.values() for t in trips if t[5]}).items():
            shape_at[key] = len(self.shape_bytes) + 1
            tf.varint(len(points), self.shape_bytes)
            last = (0, 0)
            for point in points:
                point = (round(point[0] * 1e5), round(point[1] * 1e5))
                tf.varint(tf.zigzag(point[0] - last[0]), self.shape_bytes)
                tf.varint(tf.zigzag(point[1] - last[1]), self.shape_bytes)
                last = point
        for (route, calls), trips in grouped.items():
            entries = [stop_of(stop) | (tf.NO_BOARDING if flags & 1 else 0) | (tf.NO_ALIGHTING if flags & 2 else 0)
                       for stop, flags in calls]
            for group in self.without_overtaking(trips):
                shape = collections.Counter(shape_at.get(t[5], 0) for t in group).most_common(1)[0][0]
                self.patterns.append((line_of(route), entries, feed_of(route), shape, [
                    (start, headway, self.service(active), self.profile(profile), add(sign), add(name))
                    for start, profile, headway, sign, name, _, active in group], max(t[0] + t[1][-1] for t in group)))
        if feed.tables:
            try:
                self.add_transfers(feed, stops)
            except fetch.FeedError:
                feed.dropped["damaged transfers"] += 1
        return len(lines), len(stops), sum(len(t) for t in grouped.values())

    @staticmethod
    def without_overtaking(trips):
        """Splits trips so that within a group a later one is never earlier at any stop: the search relies on it."""
        groups = []
        for trip in sorted(trips, key=lambda t: (t[0], t[1])):
            times = [trip[0] + p for p in trip[1]]
            for group in groups:
                if all(a <= b for a, b in zip(group[1], times)):
                    group[0].append(trip)
                    group[1] = times
                    break
            else:
                groups.append([[trip], times])
        return [group[0] for group in groups]

    def add_transfers(self, feed, stops):
        # All at once: of a damaged table nothing is used.
        rows = list(feed.tables.rows("transfers", "from_stop_id", "to_stop_id", "transfer_type", "min_transfer_time",
                                     "from_trip_id", "to_trip_id"))
        for a, b, kind, wait, trip_a, trip_b in rows:
            kind = number(kind)
            if trip_a or trip_b or kind not in (0, 2, 3):
                continue
            minutes = min(math.ceil(max(number(wait), 0) / 60), 600) if kind == 2 else 0
            for x in ([a] if a in stops else feed.children.get(a, [])[:60]):
                for y in ([b] if b in stops else feed.children.get(b, [])[:60]):
                    if x in stops and y in stops:
                        key = stops[x], stops[y]
                        old = self.transfers.get(key)
                        # Rules may differ by line. The longest wait is the safe one, and "not possible" is for a few.
                        if old is None or old[1] == 3 or (kind != 3 and minutes > old[0]):
                            self.transfers[key] = (minutes, kind)

    def write(self, path, built):
        s = self.sections
        order = sorted(range(len(self.stops)), key=lambda i: (tf.cell_key(*self.stops[i][:2]), self.stops[i]))
        place = [0] * len(order)
        for new, old in enumerate(order):
            place[old] = new
        s[b"STOP"] = [self.stops[i] for i in order]
        last = None
        for i, stop in enumerate(s[b"STOP"]):
            key = tf.cell_key(*stop[:2])
            if key != last:
                s[b"CELL"].append((key, i))
                last = key
        at_stop = [[] for _ in order]
        flags = tf.NO_BOARDING | tf.NO_ALIGHTING
        for index, (line, entries, feed, shape, trips, end) in enumerate(self.patterns):
            s[b"PATT"].append((line, len(s[b"PSTP"]), len(entries), feed, len(s[b"TRIP"]), len(trips), shape,
                               trips[0][0], min(end, 0xFFFF)))
            for position, entry in enumerate(entries):
                stop = place[entry & ~flags]
                s[b"PSTP"].append(stop | entry & flags)
                at_stop[stop].append((index, position))
            s[b"TRIP"] += trips
        for found in at_stop:
            s[b"SPIX"].append(len(s[b"SPAT"]))
            s[b"SPAT"] += found
        s[b"SPIX"].append(len(s[b"SPAT"]))
        s[b"XFER"] = sorted((place[a], place[b], m, k) for (a, b), (m, k) in self.transfers.items())
        s[b"STRS"], s[b"SHPE"] = self.strings.data, self.shape_bytes
        self.sizes = {tag.decode(): len(rows) * (tf.RECORDS[tag].size if tf.RECORDS[tag] else 1)
                      for tag, rows in s.items()}
        return tf.write(path, self.name, self.first_day, self.days, built, s)


def iso(day):
    return (EPOCH + datetime.timedelta(day)).isoformat()


def build(config, folder, out, today, refresh=False, only=None):
    first_day = (today - EPOCH).days - 2  # A night bus of yesterday may still be on its way.
    days = config.get("days", 200) + 2
    region = Region(config["region"], first_day, days)
    report = {"region": config["region"], "date": today.isoformat(), "used": [], "skipped": [], "no_licence": [],
              "not_downloaded": []}
    seen, started_at = {}, time.time()
    for feed_config in config["feeds"]:
        name, started = feed_config["id"], time.monotonic()
        if only and name not in only:
            continue
        if "skip" in feed_config:
            report["skipped"].append({"id": name, "reason": feed_config["skip"]})
            continue
        if not feed_config.get("licence") or not feed_config.get("credit"):
            report["no_licence"].append({"id": name, "reason": feed_config.get("note", "no stated licence")})
            continue
        try:
            if feed_config.get("type") == "osm_ferries":
                paths = fetch.query(feed_config, folder, refresh)
                path, feed = paths[0], osm_ferries.load(feed_config, paths, first_day, days)
            else:
                path = fetch.fetch(feed_config, folder, refresh)
                try:
                    feed = Feed(feed_config, path, first_day, days)
                except (ValueError, OverflowError, KeyError, IndexError, TypeError) as error:
                    raise fetch.FeedError("unusable: %s: %s" % (type(error).__name__, error))
            if feed.valid[1] < (today - EPOCH).days:
                raise fetch.FeedError("expired: valid until %s" % iso(feed.valid[1]))
            if feed_config.get("collection"):
                feed.leave_out_known_operators(seen)
            signatures = feed.signatures()
            twins = collections.Counter(seen[x] for x in signatures if x in seen)
            twin = twins.most_common(1)[0] if twins else None
            if twin and twin[1] * 2 > len(signatures):
                share = 100 * twin[1] / len(signatures)
                raise fetch.FeedError("duplicate: %d%% of its trips are in %s" % (share, twin[0]))
        except fetch.DownloadError as error:
            report["not_downloaded"].append({"id": name, "reason": str(error)})
            continue
        except fetch.FeedError as error:
            report["skipped"].append({"id": name, "reason": str(error)})
            continue
        seen.update(dict.fromkeys(signatures, name))
        fetched = datetime.date.fromtimestamp(os.path.getmtime(path))
        lines, stops, trips = region.add(feed, (fetched - EPOCH).days)
        kinds = collections.Counter(tf.KINDS[tf.kind_of(feed.routes[r][3])] for r in {t[0] for t in feed.trips})
        report["used"].append({
            "id": name, "name": feed_config["name"], "licence": feed_config["licence"], "lines": dict(kinds),
            "stops": stops, "trips": trips, "valid_from": iso(feed.valid[0]), "valid_until": iso(feed.valid[1]),
            "first_operator_until": iso(min(v[1] for v in feed.valid_of.values())),
            "other": dict(feed.dropped), "old_copy": refresh and os.path.getmtime(path) < started_at,
            "seconds": round(time.monotonic() - started, 1)})
    missing = len(report["not_downloaded"])
    if not fetch.offline and missing > MAX_MISSING * (missing + len(report["used"])):
        raise SystemExit("%s: %d feeds could not be downloaded, nothing is written. The first one: %s" % (
            config["region"], missing, report["not_downloaded"][0]))
    if not report["used"]:
        raise SystemExit("no usable feed: %s" % json.dumps(report, indent=1))
    report["bytes"] = region.write(out, int(time.time()))
    report["sizes"] = region.sizes
    totals = collections.Counter()
    for used in report["used"]:
        totals.update(used["lines"])
    report["lines"] = dict(totals)
    report["stops"], report["trips"] = len(region.stops), sum(used["trips"] for used in report["used"])
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("feeds", help="list of feeds of a region, see feeds/")
    parser.add_argument("--work", required=True, help="folder for downloads, outside the repository")
    parser.add_argument("--out", required=True, help="the timetable file to write")
    parser.add_argument("--only", nargs="*", help="ids of the feeds to use")
    parser.add_argument("--offline", action="store_true", help="download nothing, use only the feeds on the disk")
    parser.add_argument("--refresh", action="store_true", help="download again")
    parser.add_argument("--today", type=datetime.date.fromisoformat, default=datetime.date.today())
    args = parser.parse_args()
    if args.offline and args.refresh:
        parser.error("--offline and --refresh exclude each other")
    fetch.offline = args.offline
    with open(args.feeds, encoding="utf-8") as source:
        config = json.load(source)
    folder = os.path.join(args.work, "feeds")
    os.makedirs(folder, exist_ok=True)
    report = build(config, folder, args.out, args.today, args.refresh, args.only)
    with open(args.out + ".report.json", "w", encoding="utf-8") as target:
        json.dump(report, target, indent=1, ensure_ascii=False)
    for used in report["used"]:
        print("used     %-22s %5d stops %7d trips, until %s, %s %s" % (
            used["id"], used["stops"], used["trips"], used["valid_until"], used["lines"], used["other"] or "") +
            (" (old copy, the download failed)" if used["old_copy"] else ""))
    for key in ("not_downloaded", "skipped", "no_licence"):
        for item in report[key]:
            print("%-8s %-22s %s" % (key[:8], item["id"], item["reason"]))
    print("%s: lines %s, %d stops, %d trips, %.1f MB" % (
        report["region"], report["lines"], report["stops"], report["trips"], report["bytes"] / 1e6))


if __name__ == "__main__":
    main()

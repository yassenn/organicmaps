"""python3 -m unittest test_timetables (from this folder)"""

import datetime
import gzip
import json
import os
import sys
import tempfile
import unittest
import unittest.mock
import zipfile
import zoneinfo

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_timetable as bt  # noqa: E402
import fetch  # noqa: E402
import osm_ferries  # noqa: E402
import publish  # noqa: E402
import ttformat as tf  # noqa: E402

TODAY = datetime.date(2026, 6, 1)  # Monday.
BASE = {
    "agency.txt": "agency_id,agency_name,agency_url,agency_timezone\nA,Agency,https://a.example,Europe/Madrid\n",
    "routes.txt": "route_id,agency_id,route_short_name,route_long_name,route_type,route_color\n"
                  "R,A,1,Line one,3,FF0000\n",
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\nX,Ex,40.0,-3.0\nY,Why,40.1,-3.0\nZ,Zed,40.2,-3.0\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
                    "W,1,1,1,1,1,0,0,20260101,20261231\n",
    "trips.txt": "route_id,service_id,trip_id,trip_headsign\nR,W,T1,Zed\n",
    "stop_times.txt": "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                      "T1,08:00:00,08:00:00,X,1\nT1,,,Y,2\nT1,08:20:00,08:20:00,Z,3\n",
}


class TimetableTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.path = self.folder.name

    def zip(self, name="f", **changes):
        files = dict(BASE)
        files.update({k + ".txt": v for k, v in changes.items()})
        with zipfile.ZipFile(os.path.join(self.path, name + ".zip"), "w", zipfile.ZIP_DEFLATED) as target:
            for file, text in files.items():
                if text is not None:
                    target.writestr(file, text)

    def feed(self, name="f", **extra):
        return {"id": name, "name": name, "licence": "L", "credit": "C",
                "sources": [{"url": "https://x.example"}], **extra}

    def build(self, *feeds, days=30, today=TODAY):
        out = os.path.join(self.path, "out.sctt")
        report = bt.build({"region": "t", "days": days, "feeds": list(feeds) or [self.feed()]}, self.path, out, today)
        return report, tf.read(out)

    def days_of(self, tables, service=0):
        words = (tables["days"] + 31) // 32
        bits = tables[b"SERV"][service * words:(service + 1) * words]
        return {tables["first_day"] + d for d in range(tables["days"]) if bits[d >> 5] >> (d & 31) & 1}

    def test_simple(self):
        self.zip()
        report, t = self.build()
        self.assertEqual(report["lines"], {"bus": 1})
        self.assertEqual(t[b"TRIP"][0][:2], (480, 0))
        self.assertEqual(t[b"PROF"], [0, 0, 10, 10, 20, 20])  # The stop without a time is halfway.
        self.assertEqual([tf.text(t, s[2]) for s in t[b"STOP"]], ["Ex", "Why", "Zed"])
        self.assertEqual(tf.text(t, t[b"FEED"][0][3]), "C")
        monday = (TODAY - bt.EPOCH).days
        self.assertIn(monday, self.days_of(t))
        self.assertNotIn(monday + 5, self.days_of(t))
        self.assertEqual(t[b"LINE"][0][7], 0xFF0000)

    def test_padded_columns(self):
        """Renfe pads names and values with spaces."""
        padded = {k[:-4]: "\n".join(",".join(c + "   " for c in line.split(",")) for line in v.strip().split("\n"))
                  for k, v in BASE.items()}
        self.zip(**padded)
        report, t = self.build()
        self.assertEqual((report["trips"], tf.text(t, t[b"STOP"][0][2])), (1, "Ex"))

    def test_calendar_exceptions(self):
        self.zip(calendar_dates="service_id,date,exception_type\nW,20260602,2\nW,20260606,1\n")
        monday = (TODAY - bt.EPOCH).days
        days = self.days_of(self.build()[1])
        self.assertNotIn(monday + 1, days)
        self.assertIn(monday + 5, days)
        self.zip(calendar=None, calendar_dates="service_id,date,exception_type\nW,20260603,1\n")
        self.assertEqual(self.days_of(self.build()[1]), {monday + 2})

    def test_past_midnight(self):
        self.zip(stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                            "T1,23:50:00,23:50:00,X,1\nT1,24:30:00,24:31:00,Y,2\nT1,25:10:00,25:10:00,Z,3\n")
        t = self.build()[1]
        self.assertEqual((t[b"TRIP"][0][0], t[b"PROF"]), (1430, [0, 0, 40, 41, 80, 80]))

    def test_clock_changes(self):
        madrid, casablanca = zoneinfo.ZoneInfo("Europe/Madrid"), zoneinfo.ZoneInfo("Africa/Casablanca")
        day = (datetime.date(2026, 3, 29) - bt.EPOCH).days  # Clocks go forward in Spain.
        self.assertEqual(bt.day_origin(madrid, day), day * 86400 - 2 * 3600)
        self.assertEqual(bt.day_origin(madrid, day - 1), (day - 1) * 86400 - 3600)
        first = (datetime.date(2026, 2, 1) - bt.EPOCH).days
        # Ramadan of 2026: an hour back on 15 February, forward again on 22 March.
        self.assertEqual([o for _, o in bt.zone_changes(casablanca, first, 90)][:3], [3600, 0, 3600])
        changes = bt.zone_changes(casablanca, first, 90)
        self.assertEqual(datetime.datetime.fromtimestamp(changes[1][0], bt.UTC).isoformat(),
                         "2026-02-15T02:00:00+00:00")

    def test_times_on_the_clock_of_the_port(self):
        self.zip(stops="stop_id,stop_name,stop_lat,stop_lon,stop_timezone\nX,Ex,36.1,-5.4,Europe/Madrid\n"
                       "Y,Why,36,-5.4,Europe/Madrid\nZ,Zed,35.8,-5.5,Atlantic/Canary\n",
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                            "T1,08:00:00,08:00:00,X,1\nT1,08:30:00,08:30:00,Z,2\n")
        self.assertEqual(self.build(self.feed(times="stop_local"))[1][b"PROF"], [0, 0, 90, 90])
        self.assertEqual(self.build()[1][b"PROF"], [0, 0, 30, 30])

    def test_frequencies(self):
        for exact, headway in (("1", 0), ("0", 20)):
            self.zip(frequencies="trip_id,start_time,end_time,headway_secs,exact_times\n"
                                 "T1,06:00:00,07:00:00,1200," + exact)
            self.assertEqual([r[:2] for r in self.build()[1][b"TRIP"]],
                             [(360, headway), (380, headway), (400, headway)])

    def test_overtaking_is_split(self):
        self.zip(trips="route_id,service_id,trip_id\nR,W,T1\nR,W,T2\nR,W,T3\n",
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                            "T1,08:00:00,08:00:00,X,1\nT1,09:00:00,09:00:00,Z,2\n"
                            "T2,08:10:00,08:10:00,X,1\nT2,08:30:00,08:30:00,Z,2\n"
                            "T3,08:20:00,08:20:00,X,1\nT3,09:20:00,09:20:00,Z,2\n")
        t = self.build()[1]
        self.assertEqual(sorted(p[5] for p in t[b"PATT"]), [1, 2])

    def test_same_run_on_other_dates_is_one_trip(self):
        header = BASE["calendar.txt"].split("\n")[0]
        self.zip(calendar=header + "\nA,1,0,0,0,0,0,0,20260101,20261231\nB,0,1,0,0,0,0,0,20260101,20261231\n",
                 trips="route_id,service_id,trip_id\nR,A,T1\nR,B,T2\n",
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" + "".join(
                     "%s,08:00:00,08:00:00,X,1\n%s,09:00:00,09:00:00,Z,2\n" % (t, t) for t in ("T1", "T2")))
        report, t = self.build()
        self.assertEqual(report["trips"], 1)
        self.assertEqual({(d + 3) % 7 for d in self.days_of(t)}, {0, 1})

    def test_expired_duplicate_and_unlicensed(self):
        header = BASE["calendar.txt"].split("\n")[0]
        self.zip("a")
        self.zip("copy")
        self.zip("old", calendar=header + "\nW,1,1,1,1,1,1,1,20250101,20251231\n")
        self.zip("free")
        report, _ = self.build(self.feed("a"), self.feed("copy"), self.feed("old"), self.feed("free", licence=""))
        self.assertEqual([u["id"] for u in report["used"]], ["a"])
        reasons = {s["id"]: s["reason"].split(":")[0] for s in report["skipped"]}
        self.assertEqual(reasons, {"copy": "duplicate", "old": "expired"})
        self.assertEqual([s["id"] for s in report["no_licence"]], ["free"])

    def test_a_collection_gives_only_the_operators_that_are_missing(self):
        self.zip("a")
        more = {"agency": BASE["agency.txt"] + "B,Metro,https://b.example,Europe/Madrid\n",
                "routes": BASE["routes.txt"] + "S,B,L1,Line L1,1,00FF00\n",
                "trips": BASE["trips.txt"] + "S,W,T2,Zed\n",
                "stop_times": BASE["stop_times.txt"] + "T2,09:00:00,09:00:00,X,1\nT2,09:20:00,09:20:00,Z,2\n"}
        self.zip("all", **more)
        self.zip("same")
        report, t = self.build(self.feed("a"), self.feed("all", collection=True), self.feed("same", collection=True))
        self.assertEqual([u["id"] for u in report["used"]], ["a", "all"])
        self.assertEqual(report["used"][1]["lines"], {"subway": 1})
        self.assertEqual(report["used"][1]["other"], {"trips of operators in other feeds": 1})
        self.assertEqual((report["trips"], len(t[b"LINE"]), len(t[b"AGCY"])), (2, 2, 2))
        self.assertEqual([s["reason"].split(":")[0] for s in report["skipped"]], ["duplicate"])

    def test_stray_trips_far_ahead_do_not_count(self):
        header = BASE["calendar.txt"].split("\n")[0]
        rows = "".join("R,W,A%d\n" % i for i in range(5)) + "R,L,B\n"
        self.zip(calendar=header + "\nW,1,1,1,1,1,1,1,20260101,20260614\nL,1,1,1,1,1,1,1,20260101,20261231\n",
                 trips="route_id,service_id,trip_id\n" + rows,
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" + "".join(
                     "%s,08:0%d:00,08:0%d:00,X,1\n%s,09:00:00,09:00:00,Z,2\n" % (k, i, i, k)
                     for i, k in enumerate(["A0", "A1", "A2", "A3", "A4", "B"])))
        report, _ = self.build(days=60)
        self.assertEqual(report["used"][0]["valid_until"], "2026-06-14")

    def test_a_stray_trip_on_a_day_without_service_does_not_count(self):
        self.zip(calendar=BASE["calendar.txt"].split("\n")[0] + "\nW,1,1,1,1,1,0,0,20260101,20260612\n",
                 calendar_dates="service_id,date,exception_type\nW,20260719,1\n")  # A Sunday.
        self.assertEqual(self.build(days=60)[0]["used"][0]["valid_until"], "2026-06-12")
        # When trips are rare on all days, each one counts.
        self.zip(calendar=None, calendar_dates="service_id,date,exception_type\nW,20260610,1\nW,20260719,1\n")
        self.assertEqual(self.build(days=60)[0]["used"][0]["valid_until"], "2026-07-19")

    def test_a_broken_feed_does_not_stop_the_others(self):
        self.zip()
        header = "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
        for name, rows in (("big", "T1,08:00:00,08:00:00,X,3000000000\nT1,09:00:00,09:00:00,Z,1\n"),
                           ("odd", "T1,0\u00b2:00:00,08:00:00,X,1\nT1,09:00:00,09:00:00,Z,2\n")):
            self.zip(name, stop_times=header + rows)
            report, _ = self.build(self.feed(), self.feed(name))
            self.assertEqual([u["id"] for u in report["used"]], ["f"])
            self.assertEqual(report["skipped"][0]["id"], name)

    def test_each_operator_has_its_own_end(self):
        header = BASE["calendar.txt"].split("\n")[0]
        self.zip(agency="agency_id,agency_name,agency_url,agency_timezone\nA,One,u,Europe/Madrid\n"
                        "B,Two,u,Europe/Madrid\n",
                 routes="route_id,agency_id,route_short_name,route_long_name,route_type\nR,A,1,,3\nQ,B,2,,3\n",
                 trips="route_id,service_id,trip_id\nR,W,T1\nQ,L,T2\n",
                 calendar=header + "\nW,1,1,1,1,1,1,1,20260101,20260612\nL,1,1,1,1,1,1,1,20260101,20260625\n",
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" + "".join(
                     "%s,08:00:00,08:00:00,X,1\n%s,09:00:00,09:00:00,Z,2\n" % (k, k) for k in ("T1", "T2")))
        report, t = self.build()
        self.assertEqual(report["used"][0]["first_operator_until"], "2026-06-12")
        self.assertEqual(report["used"][0]["valid_until"], "2026-06-25")
        ends = [bt.iso(f[7]) for f in t[b"FEED"]]
        self.assertEqual(ends, ["2026-06-12", "2026-06-25"])
        self.assertEqual({tf.text(t, a[0]): ends[a[2]] for a in t[b"AGCY"]}, {"One": ends[0], "Two": ends[1]})
        self.assertEqual({s[5] for s in t[b"STOP"]}, {1})
        # A stop that only the first one serves is out of date with it.
        self.zip(agency="agency_id,agency_name,agency_url,agency_timezone\nA,One,u,Europe/Madrid\n"
                        "B,Two,u,Europe/Madrid\n",
                 routes="route_id,agency_id,route_short_name,route_long_name,route_type\nR,A,1,,3\nQ,B,2,,3\n",
                 trips="route_id,service_id,trip_id\nR,W,T1\nQ,L,T2\n",
                 calendar=header + "\nW,1,1,1,1,1,1,1,20260101,20260612\nL,1,1,1,1,1,1,1,20260101,20260625\n",
                 stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                            "T1,08:00:00,08:00:00,X,1\nT1,09:00:00,09:00:00,Y,2\n"
                            "T2,08:00:00,08:00:00,Y,1\nT2,09:00:00,09:00:00,Z,2\n")
        t = self.build()[1]
        self.assertEqual({tf.text(t, s[2]): s[5] for s in t[b"STOP"]}, {"Ex": 0, "Why": 1, "Zed": 1})

    def test_damaged_extras_do_not_stop_the_build(self):
        self.zip()
        rows = bt.fetch.Tables.rows

        def damaged(tables, table, *columns):
            if table in ("shapes", "transfers"):
                raise bt.fetch.FeedError("damaged")
            return rows(tables, table, *columns)

        with unittest.mock.patch.object(bt.fetch.Tables, "rows", damaged):
            report, _ = self.build()
        self.assertEqual(report["used"][0]["other"], {"damaged shapes": 1, "damaged transfers": 1})

    def test_a_mirror_answers_when_the_first_server_refuses(self):
        asked = []

        def download(url, path, **_):
            asked.append(url)
            if "first" in url:
                raise bt.fetch.DownloadError("refused")
            with open(path, "w", encoding="utf-8") as out:
                out.write("{}")

        feed = {"id": "o", "queries": ["q"], "sources": [{"url": "https://first"}, {"url": "https://mirror"}]}
        with unittest.mock.patch.object(bt.fetch, "download", download), \
                unittest.mock.patch.object(bt.fetch.time, "sleep"):
            self.assertEqual(len(bt.fetch.query(feed, self.path)), 1)
        self.assertEqual(asked, ["https://first", "https://first", "https://mirror"])

    def test_offline_downloads_nothing(self):
        self.zip()
        with unittest.mock.patch.object(bt.fetch, "offline", True), \
                unittest.mock.patch.object(bt.fetch.urllib.request, "build_opener", side_effect=AssertionError):
            report, _ = self.build(self.feed(), self.feed("absent"), self.feed("gone"))
        self.assertEqual([u["id"] for u in report["used"]], ["f"])
        self.assertEqual([u["id"] for u in report["not_downloaded"]], ["absent", "gone"])

    def test_nobody_boards_without_a_phone_call(self):
        self.zip(stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type\n"
                            "T1,08:00:00,08:00:00,X,1,0\nT1,08:10:00,08:10:00,Y,2,2\nT1,08:20:00,08:20:00,Z,3,3\n")
        flags = [stop >> 30 for stop in self.build()[1][b"PSTP"]]
        self.assertEqual(flags, [0, 2, 0])

    def test_missing_and_strange_fields(self):
        self.zip(agency=None, stops=BASE["stops.txt"] + "N,Nowhere,,\nO,Zero,0,0\n",
                 stop_times=BASE["stop_times.txt"] + "T1,08:30:00,08:30:00,N,4\nT9,x,y,X,1\n")
        with self.assertRaises(SystemExit):
            self.build()
        report, _ = self.build(self.feed(zone="Europe/Madrid"))
        self.assertEqual(report["used"][0]["other"], {"stops without a place": 2, "calls at an unknown stop": 1})
        self.zip(stop_times="trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
                            "T1,08:00:00,08:00:00,X,1\nT1,07:00:00,07:00:00,Z,2\n")
        with self.assertRaises(SystemExit):
            self.build()

    def test_stations_and_transfers(self):
        self.zip(stops="stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station\nS,Station,40.1,-3,1,\n"
                       "X,Ex,40,-3,,\nY,,,,0,S\nZ,Zed,40.2,-3,,\n",
                 transfers="from_stop_id,to_stop_id,transfer_type,min_transfer_time\nS,S,2,301\nX,Z,3,\n")
        t = self.build()[1]
        self.assertEqual(tf.text(t, t[b"STOP"][1][2]), "Station")
        self.assertEqual(t[b"XFER"], [(0, 2, 0, 3), (1, 1, 6, 2)])

    def test_route_types(self):
        for kind, name in ((0, "tram"), (109, "rail"), (202, "coach"), (401, "subway"), (704, "bus"), (900, "tram"),
                           (1000, "ferry"), (1200, "ferry"), (11, "trolleybus"), (9999, "other")):
            self.assertEqual(tf.KINDS[tf.kind_of(kind)], name)

    def test_damaged_and_hostile_downloads(self):
        path = os.path.join(self.path, "f.zip")
        with open(path, "wb") as out:
            out.write(b"PK\x03\x04 not a zip")
        with self.assertRaises(SystemExit):
            self.build()
        self.zip()
        with open(path, "r+b") as out:  # Damaged in the middle.
            out.seek(60)
            out.write(b"\xff" * 40)
        with self.assertRaises(SystemExit):
            self.build()
        self.zip()
        with self.assertRaises(fetch.FeedError):
            list(fetch.Tables(path, limit=50).rows("stops", "stop_id"))
        with zipfile.ZipFile(path, "a") as target:  # A path trick stays a name: nothing is unpacked.
            target.writestr("../../stops.txt", "stop_id\nEvil\n")
        self.assertEqual(len(list(fetch.Tables(path).rows("stops", "stop_id"))), 3)
        with self.assertRaises(fetch.FeedError):
            fetch.download("file:///etc/passwd", path)

    def test_damaged_result_is_noticed(self):
        self.zip()
        self.build()
        out = os.path.join(self.path, "out.sctt")
        with open(out, "r+b") as target:
            target.seek(-3, 2)
            target.write(b"?")
        with self.assertRaises(ValueError):
            tf.read(out)

    def test_shape(self):
        points = "".join("S,%f,%f,%d\n" % (40 + i / 100, -3 + (0.05 if i == 10 else 0), i) for i in range(21))
        self.zip(trips="route_id,service_id,trip_id,shape_id\nR,W,T1,S\n",
                 shapes="shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\n" + points)
        t = self.build()[1]
        self.assertEqual((t[b"PATT"][0][6], t[b"SHPE"][0]), (1, 5))

    def test_ferries_without_a_timetable(self):
        def way(number, points, **tags):
            return {"type": "way", "id": number, "tags": {"route": "ferry", **tags},
                    "geometry": [{"lat": a, "lon": b} for a, b in points]}

        def place(name, lat, lon, kind="town"):
            return {"type": "node", "lat": lat, "lon": lon, "tags": {"name": name, "place": kind}}
        north, middle, south = (36.128, -5.44), (36.0, -5.4), (35.89, -5.31)
        lines = [way(1, [north, middle, south], name="Algeciras - Ceuta", operator="One;Two", duration="01:00"),
                 way(2, [south, north], operator="Three"),
                 way(3, [north, (36.0, -5.0)], foot="no"),
                 way(4, [north, (36.129, -5.441)])]
        places = [place("Algeciras", 36.13, -5.45, "city"), place("Ceuta", 35.889, -5.32, "city")]
        for i, data in enumerate((lines, places)):
            with open(os.path.join(self.path, "sea.%d.json" % i), "w", encoding="utf-8") as out:
                json.dump({"elements": data}, out)
        self.zip()
        sea = self.feed("sea", type="osm_ferries", queries=["a", "b"], zone="Europe/Madrid")
        report, t = self.build(self.feed(), sea)
        self.assertEqual(report["lines"], {"bus": 1, "ferry": 2})  # One for each way, whatever the number of operators.
        sailings = [trip for trip in t[b"TRIP"] if trip[1] == tf.NO_CLOCK]
        self.assertEqual(len(sailings), 2 * len(osm_ferries.NO_CLOCK_STARTS))
        self.assertIn("One / Two / Three", [tf.text(t, a[0]) for a in t[b"AGCY"]])
        self.assertTrue({"Algeciras", "Ceuta"} <= {tf.text(t, s[2]) for s in t[b"STOP"]})
        self.assertEqual(t[b"PROF"][sailings[0][3] + 2], 60)

    def test_lost_connection_keeps_what_there_is(self):
        def lost(url, path, **_):
            raise fetch.DownloadError("no connection")
        with unittest.mock.patch.object(fetch, "download", lost), unittest.mock.patch.object(fetch.time, "sleep"):
            self.zip("old")
            out = os.path.join(self.path, "out.sctt")
            config = {"region": "t", "days": 30, "feeds": [self.feed("old")]}
            report = bt.build(config, self.path, out, TODAY, refresh=True)
            self.assertTrue(report["used"][0]["id"] == "old" and tf.read(out))
            config["feeds"].append(self.feed("new"))
            os.remove(out)
            with self.assertRaises(SystemExit):
                bt.build(config, self.path, out, TODAY, refresh=True)
            self.assertFalse(os.path.exists(out))

    def test_names_and_durations_of_ferries(self):
        self.assertEqual([osm_ferries.minutes(x) for x in ("01:30", "90", "PT1H30M", "soon", "", None)],
                         [90, 90, 90, None, None, None])
        self.assertEqual(osm_ferries.ends_of_name("Tanger - Tarifa / طنجة - طريفة"), ["Tanger", "Tarifa"])
        self.assertIsNone(osm_ferries.ends_of_name("Ferry"))


class PublishTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.made, self.out = os.path.join(folder.name, "made"), os.path.join(folder.name, "out")
        os.mkdir(self.made)
        os.mkdir(self.out)

    def make(self, region, trips, data=b"data", feeds=None, gone=(), skipped=()):
        with open(os.path.join(self.made, region + ".sctt"), "wb") as out:
            out.write(data)
        with open(os.path.join(self.made, region + ".report.json"), "w", encoding="utf-8") as out:
            json.dump({"trips": trips, "not_downloaded": [{"id": i} for i in gone],
                       "skipped": [{"id": i, "reason": reason} for i, reason in skipped],
                       "used": [{"id": i, "trips": n} for i, n in (feeds or {"all": trips}).items()]}, out)

    def test_packs_and_lists_the_files(self):
        self.make("es", 100, b"spain" * 100)
        self.make("ma", 10)
        result, problems = publish.pack(self.made, self.out, TODAY)
        self.assertEqual((problems, [f["region"] for f in result["files"]]), ([], ["es", "ma"]))
        spain = result["files"][0]
        self.assertEqual((spain["name"], spain["made"], spain["size"]), ("es-20260601.sctt.gz", "2026-06-01", 500))
        with open(os.path.join(self.out, spain["name"]), "rb") as source:
            packed = source.read()
        self.assertEqual((len(packed), publish.digest(packed)), (spain["packed_size"], spain["packed_sha256"]))
        self.assertEqual(publish.digest(gzip.decompress(packed)), spain["sha256"])
        with open(os.path.join(self.out, publish.LIST), encoding="utf-8") as source:
            self.assertEqual(json.load(source), result)

    def test_a_broken_region_keeps_its_last_file(self):
        self.make("es", 100)
        self.make("ma", 10)
        last, _ = publish.pack(self.made, self.out, TODAY)
        later = TODAY + datetime.timedelta(31)
        self.make("es", 60)
        result, problems = publish.pack(self.made, self.out, later, last)
        self.assertEqual([f["made"] for f in result["files"]], ["2026-06-01", "2026-07-02"])
        self.assertEqual(len(problems), 1)
        result, problems = publish.pack(self.made, self.out, later, last, accept_smaller=True)
        self.assertEqual((problems, result["files"][0]["trips"]), ([], 60))
        os.remove(os.path.join(self.made, "ma.sctt"))
        self.make("es", 100)
        result, problems = publish.pack(self.made, self.out, later, last)
        self.assertEqual((result["files"][1], len(problems)), (last["files"][1], 1))
        os.remove(os.path.join(self.made, "es.sctt"))
        with self.assertRaises(SystemExit):
            publish.pack(self.made, self.out, later, last)

    def test_files_of_another_layout_are_not_listed_again(self):
        self.make("es", 1)
        last = {"format": tf.VERSION - 1, "files": [{"region": "ma"}, {"region": "es"}]}
        result, problems = publish.pack(self.made, self.out, TODAY, last)
        self.assertEqual(([f["region"] for f in result["files"]], problems), (["es"], []))

    def test_removes_only_old_packed_files(self):
        names = ["es-20260601.sctt.gz", "es-20260701.sctt.gz", "es-20260801.sctt.gz", "ma-20260101.sctt.gz",
                 "timetables.json", "other.zip"]
        self.assertEqual(publish.outdated(names, {"files": []}), ["es-20260601.sctt.gz"])
        self.assertEqual(publish.outdated(names, {"files": [{"name": "es-20260601.sctt.gz"}]}), [])

    def test_a_lost_download_of_a_big_feed_keeps_the_last_file(self):
        self.make("es", 1000, feeds={"big": 170, "small": 5, "rest": 825})
        last, _ = publish.pack(self.made, self.out, TODAY)
        later = TODAY + datetime.timedelta(31)
        self.make("es", 995, feeds={"big": 170, "rest": 825}, gone=["small"])
        result, problems = publish.pack(self.made, self.out, later, last)
        self.assertEqual((result["files"][0]["made"], len(problems)), (later.isoformat(), 1))
        self.make("es", 990, feeds={"small": 5, "rest": 825, "stand-in": 160}, gone=["big"])
        with self.assertRaises(SystemExit):
            publish.pack(self.made, self.out, later, last)
        self.make("ma", 1)
        result, problems = publish.pack(self.made, self.out, later, last)
        self.assertEqual((result["files"][0], len(problems)), (last["files"][0], 2))

    def test_a_feed_that_was_an_error_page_counts_as_lost(self):
        self.make("es", 1000, feeds={"big": 200, "rest": 800})
        last, _ = publish.pack(self.made, self.out, TODAY)
        later = TODAY + datetime.timedelta(31)
        self.make("es", 800, feeds={"rest": 800}, skipped=[("big", "the answer is not a zip file")])
        with self.assertRaises(SystemExit):
            publish.pack(self.made, self.out, later, last)
        self.make("es", 800, feeds={"rest": 800}, skipped=[("big", "expired: no service from 2026-06-20 on")])
        result, problems = publish.pack(self.made, self.out, later, last)
        self.assertEqual((result["files"][0]["made"], problems), (later.isoformat(), []))

    def test_a_published_file_does_not_change_on_the_same_day(self):
        self.make("es", 100)
        last, _ = publish.pack(self.made, self.out, TODAY)
        self.make("es", 100, b"other")
        with self.assertRaises(SystemExit):
            publish.pack(self.made, self.out, TODAY, last)

    def test_credits_name_every_source_in_use(self):
        text = publish.credits_text(os.path.join(os.path.dirname(os.path.abspath(__file__)), "feeds"))
        for part in ("Renfe Operadora", "MITRAMS", "ODbL"):
            self.assertIn(part, text)


if __name__ == "__main__":
    unittest.main()

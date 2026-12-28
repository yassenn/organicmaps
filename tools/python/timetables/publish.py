#!/usr/bin/env python3
"""Gets the files of refresh.sh ready for the app's own update: packs them, lists them in timetables.json and writes the
credits. A region that failed or lost too many trips keeps its last published file. It uploads nothing itself."""

import argparse
import datetime
import gzip
import hashlib
import json
import os
import re
import sys

import ttformat as tf

MIN_SHARE = 0.7  # A region with fewer trips than this share of the last ones is more likely broken than true.
MAX_LOST = 0.02  # The feeds that could not be downloaded this time had at most this share of the last trips.
KEEP = 2  # An app may still be downloading the file before the newest one.
LIST = "timetables.json"
PACKED = re.compile(r"([a-z]{2,16})-(\d{8})\.sctt\.gz")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def pack_region(folder, target, region, today):
    with open(os.path.join(folder, region + ".sctt"), "rb") as source:
        data = source.read()
    packed = gzip.compress(data, 9, mtime=0)
    name = "%s-%s.sctt.gz" % (region, today.strftime("%Y%m%d"))
    with open(os.path.join(target, name), "wb") as out:
        out.write(packed)
    return {"region": region, "made": today.isoformat(), "name": name, "size": len(data), "sha256": digest(data),
            "packed_size": len(packed), "packed_sha256": digest(packed)}


def pack(folder, target, today, last=None, accept_smaller=False):
    """Writes the packed files and the list. Returns the list and the problems."""
    if last and last["format"] != tf.VERSION:
        last = None  # An app that reads the new layout can't use the old files.
    before = {f["region"]: f for f in (last or {}).get("files", [])}
    files, problems, new = dict(before), [], 0
    made = {n[:-len(".sctt")] for n in os.listdir(folder) if re.fullmatch(r"[a-z]{2,16}\.sctt", n)}
    for region in sorted(made | set(before)):
        if region not in made:
            problems.append("%s was not made, its last file stays" % region)
            continue
        if region in before and before[region]["made"] == today.isoformat():
            continue  # The published list names today's file, so its content must not change.
        with open(os.path.join(folder, region + ".report.json"), encoding="utf-8") as source:
            report = json.load(source)
        old = before.get(region, {"trips": 0, "feeds": {}})
        used = {feed["id"] for feed in report["used"]}
        explained = {feed["id"] for feed in report["skipped"] if feed["reason"].startswith(("expired", "duplicate"))}
        gone = sorted({feed["id"] for feed in report["not_downloaded"]} | set(old["feeds"]) - used - explained)
        if gone:
            problems.append("%s: could not use %s" % (region, ", ".join(gone)))
        if sum(old["feeds"].get(feed, 0) for feed in gone) > MAX_LOST * old["trips"] and not accept_smaller:
            problems.append("%s would lose too much with them, its last file stays" % region)
            continue
        if report["trips"] < MIN_SHARE * old["trips"] and not accept_smaller:
            problems.append("%s has %d trips instead of %d, its last file stays" % (
                region, report["trips"], old["trips"]))
            continue
        files[region] = {**pack_region(folder, target, region, today), "trips": report["trips"],
                         "feeds": {feed["id"]: feed["trips"] for feed in report["used"]}}
        new += 1
    if not new:
        raise SystemExit("; ".join(problems) or "nothing new to publish today")
    result = {"format": tf.VERSION, "files": [files[region] for region in sorted(files)]}
    with open(os.path.join(target, LIST), "w", encoding="utf-8") as out:
        json.dump(result, out, indent=1)
    return result, problems


def credits_text(feeds_folder):
    """The sources of all regions with their licences, for the page people download from."""
    lines = ["Offline timetables for the app, made from the open data of the operators below. "
             "Each one keeps its own licence. Not an official publication of any of them.", ""]
    for name in sorted(os.listdir(feeds_folder)):
        with open(os.path.join(feeds_folder, name), encoding="utf-8") as source:
            feeds = json.load(source)["feeds"]
        seen = {(f["credit"], f["licence"], f.get("licence_url")) for f in feeds
                if f.get("credit") and f.get("licence") and not f.get("skip")}
        lines += ["* %s (%s)" % (credit, "[%s](%s)" % (licence, url) if url else licence)
                  for credit, licence, url in sorted(seen, key=str)]
    return "\n".join(lines) + "\n"


def outdated(names, current):
    """The published files that no app needs any more: all but the newest ones of each region and those in the list."""
    listed = {f["name"] for f in current["files"]}
    by_region = {}
    for name in names:
        match = PACKED.fullmatch(name)
        if match:
            by_region.setdefault(match[1], []).append(name)
    return sorted(name for group in by_region.values() for name in sorted(group)[:-KEEP]
                  if name not in listed)


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--outdated":  # Then the list. Published names in, names to remove out.
        with open(sys.argv[2], encoding="utf-8") as source:
            current = json.load(source)
        for name in outdated(sys.stdin.read().split(), current):
            print(name)
        return
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("folder", help="the folder with the .sctt files and their reports")
    parser.add_argument("target", help="an empty folder for the files to upload, credits.md and problems.txt")
    parser.add_argument("--last", help="the timetables.json of the last time")
    parser.add_argument("--accept-smaller", action="store_true", help="publish even if many trips are gone")
    args = parser.parse_args()
    last = None
    if args.last:
        with open(args.last, encoding="utf-8") as source:
            last = json.load(source)
    today = datetime.datetime.now(datetime.timezone.utc).date()
    result, problems = pack(args.folder, args.target, today, last, args.accept_smaller)
    with open(os.path.join(args.target, "credits.md"), "w", encoding="utf-8") as out:
        out.write(credits_text(os.path.join(os.path.dirname(os.path.abspath(__file__)), "feeds")))
    with open(os.path.join(args.target, "problems.txt"), "w", encoding="utf-8") as out:
        out.writelines(problem + "\n" for problem in problems)
    for file in result["files"]:
        print("%(name)s: %(trips)d trips, %(packed_size)d bytes" % file)
    print("\n".join(problems))


if __name__ == "__main__":
    main()

"""Downloads timetable feeds. What comes back is not trusted: sizes are limited and nothing is ever unpacked to disk."""

import csv
import io
import os
import time
import urllib.parse
import urllib.request
import zipfile

MAX_DOWNLOAD = 300 << 20
MAX_MEMBER = 3 << 30
MAX_MEMBERS = 200
PAUSE = 1  # Seconds after a download: the servers belong to others.
AGENT = "timetable-builder/1.0"


class FeedError(Exception):
    pass


class _HttpOnly(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urllib.parse.urlsplit(newurl).scheme not in ("http", "https"):
            raise FeedError("redirect to an address that is not http")
        result = super().redirect_request(req, fp, code, msg, headers, newurl)
        # A key is only for the host it was given for.
        if result and urllib.parse.urlsplit(newurl).netloc != urllib.parse.urlsplit(req.full_url).netloc:
            for name in [n for n in result.headers if n.lower() == "apikey"]:
                del result.headers[name]
        return result


def download(url, path, headers=None, limit=MAX_DOWNLOAD, body=None):
    if urllib.parse.urlsplit(url).scheme not in ("http", "https"):
        raise FeedError("not an http address")
    request = urllib.request.Request(url, headers={"User-Agent": AGENT, **(headers or {})}, data=body)
    part = path + ".part"
    try:
        with urllib.request.build_opener(_HttpOnly).open(request, timeout=60) as reply, open(part, "wb") as out:
            total, end = 0, time.monotonic() + 900
            while chunk := reply.read(1 << 18):
                total += len(chunk)
                if total > limit:
                    raise FeedError("download is over %d MB" % (limit >> 20))
                if time.monotonic() > end:
                    raise FeedError("download takes too long")
                out.write(chunk)
        if body is None and not zipfile.is_zipfile(part):
            raise FeedError("the answer is not a zip file")
        os.replace(part, path)
    except OSError as error:
        raise FeedError("download failed: %s" % error) from error
    finally:
        if os.path.exists(part):
            os.remove(part)


def query(feed, folder, refresh=False):
    """Paths of the answers of OpenStreetMap's Overpass service to the queries of the feed."""
    paths = []
    for i, text in enumerate(feed["queries"]):
        path = os.path.join(folder, "%s.%d.json" % (feed["id"], i))
        if refresh or not os.path.exists(path):
            body = urllib.parse.urlencode({"data": text}).encode()
            download(feed["sources"][0]["url"], path, limit=50 << 20, body=body)
            time.sleep(PAUSE)
        paths.append(path)
    return paths


def fetch(feed, folder, refresh=False):
    """Path of the feed's zip. Tries each source in turn. Raises FeedError with the reason when there is none."""
    path = os.path.join(folder, feed["id"] + ".zip")
    if os.path.exists(path) and not refresh:
        return path
    reasons = []
    for source in feed["sources"]:
        headers = {}
        if "key_env" in source:
            key = os.environ.get(source["key_env"])
            if not key:
                reasons.append("needs a key in %s" % source["key_env"])
                continue
            headers[source.get("key_header", "ApiKey")] = key
        try:
            download(source["url"], path, headers)
            time.sleep(PAUSE)
            return path
        except FeedError as error:
            reasons.append(str(error))
    raise FeedError("; ".join(reasons) or "no address")


class _Limited(io.RawIOBase):
    """The size a zip states for a member can be a lie, so the bytes are counted."""

    def __init__(self, stream, limit):
        self.stream, self.left = stream, limit

    def readable(self):
        return True

    def readinto(self, buffer):
        data = self.stream.read(len(buffer))
        self.left -= len(data)
        if self.left < 0:
            raise FeedError("a table is too big")
        buffer[:len(data)] = data
        return len(data)


class Tables:
    """The tables of a feed, read straight from the zip."""

    def __init__(self, path, limit=MAX_MEMBER):
        try:
            self.zip = zipfile.ZipFile(path)
        except (OSError, zipfile.BadZipFile) as error:
            raise FeedError("unreadable zip: %s" % error) from error
        names = [n for n in self.zip.namelist() if not n.endswith("/") and "__MACOSX" not in n]
        if len(names) > MAX_MEMBERS:
            raise FeedError("too many files in the zip")
        self.limit = limit
        self.names = {}
        for name in sorted(names, key=lambda n: n.count("/"), reverse=True):  # The least nested one wins.
            self.names[name.rsplit("/", 1)[-1].lower()] = name

    def __contains__(self, table):
        return table + ".txt" in self.names

    def rows(self, table, *columns):
        """Yields the wanted columns as a tuple of stripped strings, "" where the feed has none."""
        name = self.names.get(table + ".txt")
        if name is None:
            return
        try:
            with self.zip.open(name) as member:
                stream = io.TextIOWrapper(io.BufferedReader(_Limited(member, self.limit), 1 << 20), encoding="utf-8-sig",
                                          errors="replace", newline="")
                reader = csv.reader(stream, skipinitialspace=True)
                header = [c.strip().strip('"').lower() for c in next(reader, [])]
                at = [header.index(c) if c in header else -1 for c in columns]
                for row in reader:
                    size = len(row)
                    if size > 1 or (row and row[0].strip()):
                        yield tuple([row[i].strip() if 0 <= i < size else "" for i in at])
        except (zipfile.BadZipFile, csv.Error, OSError, EOFError, RuntimeError, NotImplementedError, ValueError) as error:
            raise FeedError("%s cannot be read: %s" % (name, error)) from error
        except Exception as error:  # zlib.error has no common base.
            if type(error).__name__ != "error":
                raise
            raise FeedError("%s is damaged: %s" % (name, error)) from error

"""Downloads timetable feeds. What comes back is not trusted: sizes are limited and nothing is ever unpacked to disk."""

import csv
import http.client
import io
import json
import os
import time
import urllib.parse
import urllib.request
import zipfile

MAX_DOWNLOAD = 300 << 20
offline = False  # Set to use only what is on the disk.
MAX_MEMBER = 3 << 30
MAX_MEMBERS = 200
RETRY_PAUSE = 10
PAUSE = 1  # Seconds after a download: the servers belong to others.
AGENT = "timetable-builder/1.0"


class FeedError(Exception):
    pass


class DownloadError(FeedError):
    """The feed could not be downloaded, which says nothing about the feed itself."""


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


def _is_osm_answer(path):
    """A busy Overpass server answers with a remark and without elements."""
    try:
        with open(path, encoding="utf-8") as source:
            answer = json.load(source)
        return isinstance(answer, dict) and bool(answer.get("elements")) and "remark" not in answer
    except ValueError:
        return False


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
                    raise DownloadError("download takes too long")
                out.write(chunk)
        if body is None and not zipfile.is_zipfile(part):
            raise FeedError("the answer is not a zip file")
        if body is not None and not _is_osm_answer(part):
            raise DownloadError("the answer has no map data")
        os.replace(part, path)
    except (OSError, http.client.HTTPException) as error:
        raise DownloadError("download failed: %s" % error) from error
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
            for n, source in enumerate(feed["sources"], 1):  # Mirrors of the same data.
                try:
                    _download_patiently(source["url"], path, limit=50 << 20, body=body)
                    break
                except FeedError:
                    if n == len(feed["sources"]) and not os.path.exists(path):
                        raise
        paths.append(path)
    return paths


def _download_patiently(url, path, **options):
    """Tries once more: servers and connections have their moments."""
    if offline:
        raise DownloadError("not on the disk, and downloads are off")
    try:
        download(url, path, **options)
    except DownloadError:
        time.sleep(RETRY_PAUSE)
        download(url, path, **options)
    time.sleep(PAUSE)


def fetch(feed, folder, refresh=False):
    """Path of the feed's zip. Tries each source in turn. Raises FeedError with the reason when there is none.
    A copy from before stays when it cannot be replaced."""
    path = os.path.join(folder, feed["id"] + ".zip")
    if os.path.exists(path) and not refresh:
        return path
    reasons, failed = [], False
    for source in feed["sources"]:
        headers = {}
        if "key_env" in source:
            key = os.environ.get(source["key_env"])
            if not key:
                reasons.append("needs a key in %s" % source["key_env"])
                continue
            headers[source.get("key_header", "ApiKey")] = key
        try:
            _download_patiently(source["url"], path, headers=headers)
            return path
        except FeedError as error:
            failed = failed or isinstance(error, DownloadError)
            reasons.append(str(error))
    if os.path.exists(path):
        return path
    raise (DownloadError if failed else FeedError)("; ".join(reasons) or "no address")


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
                stream = io.TextIOWrapper(io.BufferedReader(_Limited(member, self.limit), 1 << 20),
                                          encoding="utf-8-sig",
                                          errors="replace", newline="")
                reader = csv.reader(stream, skipinitialspace=True)
                header = [c.strip().strip('"').lower() for c in next(reader, [])]
                at = [header.index(c) if c in header else -1 for c in columns]
                for row in reader:
                    size = len(row)
                    if size > 1 or (row and row[0].strip()):
                        yield tuple([row[i].strip() if 0 <= i < size else "" for i in at])
        except (zipfile.BadZipFile, csv.Error, OSError, EOFError, RuntimeError, NotImplementedError,
                ValueError) as error:
            raise FeedError("%s cannot be read: %s" % (name, error)) from error
        except Exception as error:  # zlib.error has no common base.
            if type(error).__name__ != "error":
                raise
            raise FeedError("%s is damaged: %s" % (name, error)) from error

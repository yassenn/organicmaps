"""Layout of the offline timetable file (.sctt). Read on the phone by libs/timetable.

Little endian. A 64-byte header, then a table of sections, then the sections, each aligned to 8 bytes.
Times are whole minutes, dates are days since 1970-01-01. Every index and offset is absolute in its section.
The clock rules of each time zone travel in the file, because the ones on a phone may be years old.
"""

import struct
import zlib

MAGIC = b"SCARTTB1"
VERSION = 1
# magic, version, header size, file size, crc, sections, first day, days, region, built
HEADER = struct.Struct("<8sIIQIIII8sQ8x")
SECTION = struct.Struct("<4sIQQ")  # tag, record size, offset, size in bytes

RECORDS = {
    b"STRS": None,                      # u16 length + UTF-8; offset 0 is the empty string
    # name, licence, licence url, credit, credit url, source url, from, until, fetched, flags
    b"FEED": struct.Struct("<10I"),
    b"ZONE": struct.Struct("<3I"),      # name, first change, end of changes
    b"ZCHG": struct.Struct("<qii"),     # utc second, offset from UTC in seconds, 0
    b"DAYS": struct.Struct("<I"),       # zones x days: utc second of "noon minus 12 hours"
    b"AGCY": struct.Struct("<IIHH"),    # name, url, feed, zone
    # agency, kind, has colour, GTFS type, 0, short name, long name, colour, text colour
    b"LINE": struct.Struct("<HBBHHIIII"),
    b"STOP": struct.Struct("<iiIIIHH"),  # lat and lon * 1e6, name, platform, station id, feed, zone; sorted by cell
    b"CELL": struct.Struct("<II"),      # cell key, first stop
    # line, first stop entry, stop count, feed, first trip, trips, shape + 1, first start, last end
    b"PATT": struct.Struct("<IIHHIIIHH"),
    b"PSTP": struct.Struct("<I"),       # stop, bit 31: no boarding, bit 30: no alighting
    b"TRIP": struct.Struct("<HHIIII"),  # start, headway (0: exact), service, profile, headsign, name; sorted by start
    b"PROF": struct.Struct("<H"),       # arrival, departure for each stop, after the start of the trip
    b"SERV": struct.Struct("<I"),       # a bit for each day, padded to 32 bits
    b"SPIX": struct.Struct("<I"),       # stops + 1: first entry in SPAT
    b"SPAT": struct.Struct("<II"),      # pattern, position in the pattern
    b"XFER": struct.Struct("<IIHH"),    # from stop, to stop, minutes, type (3: not possible); sorted
    b"SHPE": None,                      # varint count, then zigzag varint deltas of lat, lon * 1e5
}

NO_BOARDING = 1 << 31
NO_ALIGHTING = 1 << 30

FEED_UNOFFICIAL = 1
FEED_NO_CLOCK = 2  # Only ferries whose times nobody knows.

NO_CLOCK = 0xFFFF  # As the headway of a trip: nobody knows when it leaves, its times are only for the search.

# The kinds of vehicle, the same numbers as timetable::Kind.
KINDS = ["tram", "subway", "rail", "bus", "ferry", "cable_tram", "aerial_lift", "funicular", "trolleybus", "monorail",
         "coach", "air", "other"]
KIND = {name: i for i, name in enumerate(KINDS)}

CELLS_PER_DEGREE = 100


def cell_key(lat_e6, lon_e6):
    step = 1000000 // CELLS_PER_DEGREE
    return ((lat_e6 + 90000000) // step) * 36001 + (lon_e6 + 180000000) // step


def kind_of(route_type):
    """Basic and extended GTFS route types."""
    basic = {0: "tram", 1: "subway", 2: "rail", 3: "bus", 4: "ferry", 5: "cable_tram", 6: "aerial_lift", 7: "funicular",
             11: "trolleybus", 12: "monorail"}
    if route_type in basic:
        return KIND[basic[route_type]]
    if route_type == 405:
        return KIND["monorail"]
    if route_type == 907:
        return KIND["cable_tram"]
    ranges = {1: "rail", 2: "coach", 3: "rail", 4: "subway", 5: "subway", 6: "subway", 7: "bus", 8: "trolleybus",
              9: "tram", 10: "ferry", 11: "air", 12: "ferry", 13: "aerial_lift", 14: "funicular"}
    return KIND[ranges.get(route_type // 100, "other")]


class Strings:
    def __init__(self):
        self.data = bytearray(b"\0\0")
        self.index = {"": 0}

    def add(self, text):
        text = " ".join((text or "").split())
        at = self.index.get(text)
        if at is None:
            raw = text.encode("utf-8")[:1000].decode("utf-8", "ignore").encode("utf-8")
            at = self.index[text] = len(self.data)
            self.data += struct.pack("<H", len(raw)) + raw
        return at


def varint(value, out):
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)


def zigzag(value):
    return value * 2 if value >= 0 else -value * 2 - 1


def write(path, region, first_day, days, built, sections):
    """sections: tag -> list of tuples, or bytes for the two raw ones."""
    offset = HEADER.size + SECTION.size * len(RECORDS)
    table, body = b"", bytearray()
    for tag, record in RECORDS.items():
        data = sections.get(tag, [])
        if record is None:
            raw = bytes(data)
        elif len(record.format) == 2:  # One number in a record.
            raw = struct.pack("<%d%s" % (len(data), record.format[1]), *data)
        else:
            raw = b"".join(record.pack(*row) for row in data)
        table += SECTION.pack(tag, record.size if record else 1, offset + len(body), len(raw))
        body += raw + b"\0" * (-len(raw) % 8)
    payload = table + bytes(body)
    header = HEADER.pack(MAGIC, VERSION, HEADER.size, HEADER.size + len(payload), zlib.crc32(payload), len(RECORDS),
                         first_day, days, region.encode("ascii"), built)
    with open(path, "wb") as out:
        out.write(header + payload)
    return len(header) + len(payload)


def read(path):
    """The whole file as tuples, for tests and for looking at a file."""
    with open(path, "rb") as source:
        raw = source.read()
    magic, version, _, size, crc, count, first_day, days, region, built = HEADER.unpack_from(raw)
    if magic != MAGIC or version != VERSION or size != len(raw) or zlib.crc32(raw[HEADER.size:]) != crc:
        raise ValueError("not a timetable file, or a damaged one")
    result = {"first_day": first_day, "days": days, "region": region.rstrip(b"\0").decode(), "built": built}
    for i in range(count):
        tag, _, offset, size = SECTION.unpack_from(raw, HEADER.size + i * SECTION.size)
        data, record = raw[offset:offset + size], RECORDS[tag]
        if record is None:
            result[tag] = data
        else:
            rows = list(record.iter_unpack(data))
            result[tag] = [row[0] for row in rows] if len(record.format) == 2 else rows
    return result


def text(tables, at):
    size, = struct.unpack_from("<H", tables[b"STRS"], at)
    return tables[b"STRS"][at + 2:at + 2 + size].decode("utf-8")

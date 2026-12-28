#include "timetable/timetable.hpp"

#include "coding/mmap_reader.hpp"

#include "geometry/point2d.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>
#include <limits>

#include <zlib.h>

namespace timetable
{
namespace
{
static_assert(std::endian::native == std::endian::little, "The file is read as it is");

struct Header
{
  char m_magic[8];
  uint32_t m_version, m_headerSize;
  uint64_t m_fileSize;
  uint32_t m_crc, m_sections, m_firstDay, m_days;
  char m_region[8];
  uint64_t m_built, m_reserved;
};
static_assert(sizeof(Header) == 64);

struct Section
{
  char m_tag[4];
  uint32_t m_recordSize;
  uint64_t m_offset, m_size;
};
static_assert(sizeof(Section) == 24);

static_assert(sizeof(Feed) == 40 && sizeof(Zone) == 12 && sizeof(ZoneChange) == 16 && sizeof(Agency) == 12);
static_assert(sizeof(Line) == 24 && sizeof(Stop) == 24 && sizeof(Cell) == 8 && sizeof(Pattern) == 28);
static_assert(sizeof(Trip) == 20 && sizeof(StopCall) == 8 && sizeof(Transfer) == 12);

char constexpr kMagic[] = "SCARTTB1";
uint32_t constexpr kVersion = 1;
uint32_t constexpr kMaxDays = 1000;
int32_t constexpr kCellSize = 10000;  // 0.01 degree.
int32_t constexpr kCellsInRow = 36001;
double constexpr kMetersInDegree = 111195.0;
// Points of a shape this much further than the nearest one are as good: a line may pass twice near a stop.
double constexpr kSamePlaceM = 30.0;
// A stop further from the shape than this doesn't belong to it.
double constexpr kMaxFromShapeM = 400.0;

#define CHECK_FILE(condition)                                          \
  do                                                                   \
  {                                                                    \
    if (!(condition))                                                  \
      MYTHROW(Timetable::BadFile, ("Damaged timetable:", #condition)); \
  }                                                                    \
  while (false)

bool ReadVarint(std::span<uint8_t const> data, size_t & at, uint32_t & value)
{
  uint64_t result = 0;
  for (int shift = 0; shift < 35; shift += 7)
  {
    if (at >= data.size())
      return false;
    uint8_t const byte = data[at++];
    result |= static_cast<uint64_t>(byte & 127) << shift;
    if (byte < 128)
    {
      value = static_cast<uint32_t>(result);
      return result <= std::numeric_limits<uint32_t>::max();
    }
  }
  return false;
}

int64_t Unzigzag(uint32_t value)
{
  return (static_cast<int64_t>(value) >> 1) ^ -static_cast<int64_t>(value & 1);
}
}  // namespace

Timetable::Timetable(std::string const & path)
{
  MmapReader const reader(path, MmapReader::Advice::Random);
  CHECK_FILE(reader.Size() >= sizeof(Header));
  m_memory = reader.GetMemoryRegion(0, static_cast<size_t>(reader.Size()));
  Open();
  Check();
}

Timetable::Timetable(std::unique_ptr<MemoryRegion> region) : m_memory(std::move(region))
{
  Open();
  Check();
}

void Timetable::Open()
{
  uint8_t const * const data = m_memory->ImmutableData();
  uint64_t const size = m_memory->Size();
  CHECK_FILE(size >= sizeof(Header));

  Header header;
  std::memcpy(&header, data, sizeof(header));
  CHECK_FILE(std::memcmp(header.m_magic, kMagic, sizeof(header.m_magic)) == 0);
  CHECK_FILE(header.m_version == kVersion && header.m_headerSize == sizeof(Header) && header.m_fileSize == size);
  CHECK_FILE(size - sizeof(Header) <= std::numeric_limits<uInt>::max());
  CHECK_FILE(crc32(0, data + sizeof(Header), static_cast<uInt>(size - sizeof(Header))) == header.m_crc);
  CHECK_FILE(header.m_sections <= 100 && sizeof(Header) + header.m_sections * sizeof(Section) <= size);
  CHECK_FILE(header.m_days > 0 && header.m_days <= kMaxDays);

  m_firstDay = header.m_firstDay;
  m_days = header.m_days;
  m_serviceWords = (m_days + 31) / 32;
  m_region.assign(header.m_region, strnlen(header.m_region, sizeof(header.m_region)));

  auto const bind = [&]<typename T>(char const * tag, std::span<T const> & target)
  {
    for (uint32_t i = 0; i < header.m_sections; ++i)
    {
      Section section;
      std::memcpy(&section, data + sizeof(Header) + i * sizeof(Section), sizeof(section));
      if (std::memcmp(section.m_tag, tag, sizeof(section.m_tag)) != 0)
        continue;
      CHECK_FILE(section.m_recordSize == sizeof(T) && section.m_offset % 8 == 0 && section.m_size % sizeof(T) == 0);
      CHECK_FILE(section.m_offset <= size && section.m_size <= size - section.m_offset);
      CHECK_FILE(section.m_size / sizeof(T) < kStopMask);
      target = {reinterpret_cast<T const *>(data + section.m_offset), static_cast<size_t>(section.m_size / sizeof(T))};
      return;
    }
    MYTHROW(BadFile, ("No section", tag));
  };
  bind("STRS", m_strings);
  bind("FEED", m_feeds);
  bind("ZONE", m_zones);
  bind("ZCHG", m_zoneChanges);
  bind("DAYS", m_dayOrigins);
  bind("AGCY", m_agencies);
  bind("LINE", m_lines);
  bind("STOP", m_stops);
  bind("CELL", m_cells);
  bind("PATT", m_patterns);
  bind("PSTP", m_calls);
  bind("TRIP", m_trips);
  bind("PROF", m_profiles);
  bind("SERV", m_services);
  bind("SPIX", m_stopCallsIndex);
  bind("SPAT", m_stopCalls);
  bind("XFER", m_transfers);
  bind("SHPE", m_shapes);
}

void Timetable::Check() const
{
  for (auto const & zone : m_zones)
    CHECK_FILE(zone.m_changesBegin < zone.m_changesEnd && zone.m_changesEnd <= m_zoneChanges.size());
  CHECK_FILE(m_dayOrigins.size() == m_zones.size() * m_days);
  for (auto const & agency : m_agencies)
    CHECK_FILE(agency.m_feed < m_feeds.size() && agency.m_zone < m_zones.size());
  for (auto const & line : m_lines)
    CHECK_FILE(line.m_agency < m_agencies.size() && line.m_kind < static_cast<uint8_t>(Kind::Count));
  for (auto const & stop : m_stops)
  {
    CHECK_FILE(stop.m_feed < m_feeds.size() && stop.m_zone < m_zones.size());
    CHECK_FILE(std::abs(static_cast<int64_t>(stop.m_lat)) <= 90000000);
    CHECK_FILE(std::abs(static_cast<int64_t>(stop.m_lon)) <= 180000000);
  }
  for (size_t i = 0; i < m_cells.size(); ++i)
  {
    CHECK_FILE(m_cells[i].m_firstStop < m_stops.size());
    CHECK_FILE(i == 0 ||
               (m_cells[i - 1].m_key < m_cells[i].m_key && m_cells[i - 1].m_firstStop < m_cells[i].m_firstStop));
  }

  size_t const services = m_services.size() / m_serviceWords;
  for (auto const & pattern : m_patterns)
  {
    CHECK_FILE(pattern.m_line < m_lines.size() && pattern.m_feed < m_feeds.size());
    CHECK_FILE(pattern.m_calls >= 2 && uint64_t{pattern.m_firstCall} + pattern.m_calls <= m_calls.size());
    CHECK_FILE(pattern.m_trips > 0 && uint64_t{pattern.m_firstTrip} + pattern.m_trips <= m_trips.size());
    CHECK_FILE(pattern.m_shape <= m_shapes.size());
    for (auto const & trip : m_trips.subspan(pattern.m_firstTrip, pattern.m_trips))
    {
      CHECK_FILE(trip.m_service < services);
      CHECK_FILE(uint64_t{trip.m_profile} + 2 * pattern.m_calls <= m_profiles.size());
    }
  }
  for (uint32_t const call : m_calls)
    CHECK_FILE((call & kStopMask) < m_stops.size());

  CHECK_FILE(m_stopCallsIndex.size() == m_stops.size() + 1 && m_stopCallsIndex.back() <= m_stopCalls.size());
  CHECK_FILE(std::is_sorted(m_stopCallsIndex.begin(), m_stopCallsIndex.end()));
  for (auto const & call : m_stopCalls)
    CHECK_FILE(call.m_pattern < m_patterns.size() && call.m_position < m_patterns[call.m_pattern].m_calls);
  for (auto const & transfer : m_transfers)
    CHECK_FILE(transfer.m_from < m_stops.size() && transfer.m_to < m_stops.size());
}

std::string_view Timetable::GetString(uint32_t offset) const
{
  if (uint64_t{offset} + 2 > m_strings.size())
    return {};
  size_t const size = m_strings[offset] | m_strings[offset + 1] << 8;
  if (offset + 2 + size > m_strings.size())
    return {};
  return {reinterpret_cast<char const *>(m_strings.data()) + offset + 2, size};
}

FeedInfo Timetable::GetFeed(size_t index) const
{
  auto const & feed = m_feeds[index];
  FeedInfo info;
  info.m_name = GetString(feed.m_name);
  info.m_licence = GetString(feed.m_licence);
  info.m_licenceUrl = GetString(feed.m_licenceUrl);
  info.m_credit = GetString(feed.m_credit);
  info.m_creditUrl = GetString(feed.m_creditUrl);
  info.m_validFrom = feed.m_validFrom;
  info.m_validUntil = feed.m_validUntil;
  info.m_fetched = feed.m_fetched;
  info.m_isUnofficial = (feed.m_flags & 1) != 0;
  info.m_hasNoTimes = (feed.m_flags & 2) != 0;
  return info;
}

uint32_t Timetable::GetUsefulUntil() const
{
  std::vector<uint32_t> ends;
  for (size_t i = 0; i < m_feeds.size(); ++i)
    if (auto const feed = GetFeed(i); !feed.m_hasNoTimes)
      ends.push_back(feed.m_validUntil);
  if (ends.empty())
    return m_firstDay + m_days;
  auto const quarter = ends.begin() + (ends.size() - 1) / 4;
  std::nth_element(ends.begin(), quarter, ends.end());
  return *quarter;
}

int32_t Timetable::GetClockOffset(uint32_t stop, int64_t utcSeconds) const
{
  auto const & zone = m_zones[m_stops[stop].m_zone];
  auto const changes = m_zoneChanges.subspan(zone.m_changesBegin, zone.m_changesEnd - zone.m_changesBegin);
  int32_t offset = changes.front().m_offset;
  for (auto const & change : changes)
    if (change.m_utc <= utcSeconds)
      offset = change.m_offset;
  return offset;
}

double Timetable::QuickDistance(ms::LatLon const & a, ms::LatLon const & b)
{
  double const dy = (a.m_lat - b.m_lat) * kMetersInDegree;
  double const dx = (a.m_lon - b.m_lon) * kMetersInDegree * std::cos(math::DegToRad((a.m_lat + b.m_lat) / 2));
  return std::hypot(dx, dy);
}

void Timetable::ForEachStopRange(ms::LatLon const & point, double radiusM, RangeFn const & fn) const
{
  double const dLat = radiusM / kMetersInDegree;
  double const dLon = dLat / std::max(0.05, std::cos(math::DegToRad(point.m_lat)));
  auto const index = [](double degrees, double shift)
  { return static_cast<int32_t>(std::floor(std::clamp(degrees + shift, 0.0, 2 * shift) * 1e6 / kCellSize)); };

  int32_t const left = index(point.m_lon - dLon, 180), right = index(point.m_lon + dLon, 180);
  for (int32_t row = index(point.m_lat - dLat, 90); row <= index(point.m_lat + dLat, 90); ++row)
  {
    auto const keyLess = [](Cell const & cell, uint32_t key) { return cell.m_key < key; };
    auto const begin =
        std::lower_bound(m_cells.begin(), m_cells.end(), static_cast<uint32_t>(row * kCellsInRow + left), keyLess);
    auto const end =
        std::lower_bound(begin, m_cells.end(), static_cast<uint32_t>(row * kCellsInRow + right + 1), keyLess);
    if (begin != end)
      fn(begin->m_firstStop, end == m_cells.end() ? static_cast<uint32_t>(m_stops.size()) : end->m_firstStop);
  }
}

std::vector<ms::LatLon> Timetable::ReadShape(uint32_t offset) const
{
  size_t at = offset;
  uint32_t count = 0;
  if (!ReadVarint(m_shapes, at, count) || count > m_shapes.size())
    return {};
  std::vector<ms::LatLon> points;
  points.reserve(count);
  int64_t lat = 0, lon = 0;
  for (uint32_t i = 0; i < count; ++i)
  {
    uint32_t dLat = 0, dLon = 0;
    if (!ReadVarint(m_shapes, at, dLat) || !ReadVarint(m_shapes, at, dLon))
      return {};
    lat += Unzigzag(dLat);
    lon += Unzigzag(dLon);
    if (std::abs(lat) > 9000000 || std::abs(lon) > 18000000)
      return {};
    points.emplace_back(lat * 1e-5, lon * 1e-5);
  }
  return points;
}

std::vector<ms::LatLon> Timetable::GetPath(uint32_t patternIndex, uint32_t from, uint32_t to) const
{
  auto const & pattern = m_patterns[patternIndex];
  std::vector<ms::LatLon> stops;
  for (uint32_t i = from; i <= to && i < pattern.m_calls; ++i)
    stops.push_back(GetPoint(m_calls[pattern.m_firstCall + i] & kStopMask));
  if (pattern.m_shape == 0 || stops.size() < 2)
    return stops;
  auto const shape = ReadShape(pattern.m_shape - 1);
  if (shape.size() < 2)
    return stops;

  // Meters around the first stop.
  double const cosLat = std::cos(math::DegToRad(stops.front().m_lat));
  auto const flat = [&](ms::LatLon const & p)
  {
    return m2::PointD((p.m_lon - stops.front().m_lon) * kMetersInDegree * cosLat,
                      (p.m_lat - stops.front().m_lat) * kMetersInDegree);
  };
  std::vector<m2::PointD> line;
  line.reserve(shape.size());
  for (auto const & point : shape)
    line.push_back(flat(point));

  // The place of each stop on the shape, always further than the one before.
  struct Place
  {
    size_t m_segment = 0;
    double m_part = 0;
  };
  Place last, first;
  bool isFirst = true;
  for (auto const & stop : stops)
  {
    m2::PointD const p = flat(stop);
    std::vector<std::pair<double, Place>> places;
    double best = std::numeric_limits<double>::max();
    for (size_t i = last.m_segment; i + 1 < line.size(); ++i)
    {
      m2::PointD const direction = line[i + 1] - line[i];
      double const norm = direction.SquaredLength();
      double part = norm > 0 ? std::clamp(m2::DotProduct(p - line[i], direction) / norm, 0.0, 1.0) : 0.0;
      if (i == last.m_segment)
        part = std::max(part, last.m_part);
      double const distance = (line[i] + direction * part - p).Length();
      best = std::min(best, distance);
      places.emplace_back(distance, Place{i, part});
    }
    if (places.empty() || best > kMaxFromShapeM)
      return stops;
    // The first place that is as good as the best one, followed while it gets better.
    size_t i = 0;
    while (places[i].first > best + kSamePlaceM)
      ++i;
    while (i + 1 < places.size() && places[i + 1].first < places[i].first)
      ++i;
    last = places[i].second;
    if (isFirst)
      first = last;
    isFirst = false;
  }

  auto const at = [&](Place const & place)
  {
    auto const &a = shape[place.m_segment], &b = shape[place.m_segment + 1];
    return ms::LatLon(a.m_lat + (b.m_lat - a.m_lat) * place.m_part, a.m_lon + (b.m_lon - a.m_lon) * place.m_part);
  };
  std::vector<ms::LatLon> path = {at(first)};
  path.insert(path.end(), shape.begin() + first.m_segment + 1, shape.begin() + last.m_segment + 1);
  path.push_back(at(last));
  return path;
}
}  // namespace timetable

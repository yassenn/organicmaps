#pragma once

#include "timetable/planner.hpp"
#include "timetable/timetable.hpp"

#include "coding/reader.hpp"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <numeric>
#include <string>
#include <utility>
#include <vector>

#include <zlib.h>

namespace timetable_tests
{
class Bytes : public MemoryRegion
{
public:
  explicit Bytes(std::vector<uint8_t> data) : m_data((data.size() + 7) / 8), m_size(data.size())
  {
    std::memcpy(m_data.data(), data.data(), data.size());
  }
  uint64_t Size() const override { return m_size; }
  uint8_t const * ImmutableData() const override { return reinterpret_cast<uint8_t const *>(m_data.data()); }

private:
  std::vector<uint64_t> m_data;  // Aligned like a mapped file.
  size_t m_size;
};

/// Makes small timetable files without the Python tool.
class Builder
{
public:
  static uint32_t constexpr kFirstDay = 20600;
  static uint32_t constexpr kDays = 40;

  struct TestTrip
  {
    std::vector<std::pair<uint16_t, uint16_t>> m_times;  // Arrival and departure, minutes of the service day.
    std::vector<uint32_t> m_days;
    std::string m_name;
    uint16_t m_headway = 0;
  };

  explicit Builder(int32_t offsetSeconds = 0)
  {
    m_strings = {0, 0};
    m_changes.push_back({0, offsetSeconds, 0});
    m_zones.push_back({AddString("Zone"), 0, 1});
    for (uint32_t day = 0; day < kDays; ++day)
      m_origins.push_back((kFirstDay + day) * 86400 - offsetSeconds);
    m_feeds.push_back({AddString("Feed"), AddString("Licence"), 0, AddString("Credit"), 0, 0, kFirstDay, kFirstDay + 30,
                       kFirstDay, 1});
    m_agencies.push_back({AddString("Agency"), 0, 0, 0});
  }

  uint32_t AddString(std::string const & text)
  {
    uint32_t const at = static_cast<uint32_t>(m_strings.size());
    m_strings.push_back(static_cast<uint8_t>(text.size()));
    m_strings.push_back(static_cast<uint8_t>(text.size() >> 8));
    m_strings.insert(m_strings.end(), text.begin(), text.end());
    return at;
  }

  uint32_t AddStop(double lat, double lon, std::string const & name = "Stop")
  {
    uint32_t const index = static_cast<uint32_t>(m_stops.size());
    m_stops.push_back({static_cast<int32_t>(std::lround(lat * 1e6)), static_cast<int32_t>(std::lround(lon * 1e6)),
                       AddString(name), 0, index, 0, 0});
    return index;
  }

  /// Trips have to be in the order of time and must not overtake each other.
  void AddPattern(timetable::Kind kind, std::vector<uint32_t> const & calls, std::vector<TestTrip> const & trips,
                  std::vector<uint8_t> const & shape = {})
  {
    m_lines.push_back({0, static_cast<uint8_t>(kind), 0, 3, 0, AddString("Line"), 0, 0, 0});
    timetable::Pattern pattern{};
    pattern.m_line = static_cast<uint32_t>(m_lines.size() - 1);
    pattern.m_firstCall = static_cast<uint32_t>(m_calls.size());
    pattern.m_calls = static_cast<uint16_t>(calls.size());
    pattern.m_firstTrip = static_cast<uint32_t>(m_trips.size());
    pattern.m_trips = static_cast<uint32_t>(trips.size());
    if (!shape.empty())
    {
      pattern.m_shape = static_cast<uint32_t>(m_shapes.size() + 1);
      m_shapes.insert(m_shapes.end(), shape.begin(), shape.end());
    }
    pattern.m_firstStart = trips.front().m_times.front().first;
    m_calls.insert(m_calls.end(), calls.begin(), calls.end());
    for (auto const & trip : trips)
    {
      uint16_t const start = trip.m_times.front().first;
      pattern.m_lastEnd = std::max(pattern.m_lastEnd, trip.m_times.back().second);
      m_trips.push_back({start, trip.m_headway, static_cast<uint32_t>(m_services.size() / kWords),
                         static_cast<uint32_t>(m_profiles.size()), 0, AddString(trip.m_name)});
      for (auto const & [arrival, departure] : trip.m_times)
      {
        m_profiles.push_back(arrival - start);
        m_profiles.push_back(departure - start);
      }
      m_services.resize(m_services.size() + kWords);
      for (uint32_t const day : trip.m_days)
        m_services[m_services.size() - kWords + day / 32] |= 1U << (day % 32);
    }
    m_patterns.push_back(pattern);
  }

  std::vector<uint8_t> Build() const
  {
    // Stops are in the order of cells.
    auto const key = [](timetable::Stop const & s)
    { return static_cast<uint32_t>((s.m_lat + 90000000) / 10000 * 36001 + (s.m_lon + 180000000) / 10000); };
    std::vector<uint32_t> order(m_stops.size()), place(m_stops.size());
    std::iota(order.begin(), order.end(), 0);
    std::stable_sort(order.begin(), order.end(), [&](auto a, auto b) { return key(m_stops[a]) < key(m_stops[b]); });
    std::vector<timetable::Stop> stops;
    std::vector<timetable::Cell> cells;
    for (uint32_t const old : order)
    {
      place[old] = static_cast<uint32_t>(stops.size());
      if (cells.empty() || cells.back().m_key != key(m_stops[old]))
        cells.push_back({key(m_stops[old]), place[old]});
      stops.push_back(m_stops[old]);
    }
    std::vector<uint32_t> calls;
    for (uint32_t const call : m_calls)
      calls.push_back(place[call & timetable::Timetable::kStopMask] | (call & ~timetable::Timetable::kStopMask));
    std::vector<std::vector<timetable::StopCall>> atStop(stops.size());
    for (uint32_t p = 0; p < m_patterns.size(); ++p)
      for (uint32_t i = 0; i < m_patterns[p].m_calls; ++i)
        atStop[calls[m_patterns[p].m_firstCall + i] & timetable::Timetable::kStopMask].push_back({p, i});
    std::vector<uint32_t> index = {0};
    std::vector<timetable::StopCall> stopCalls;
    for (auto const & list : atStop)
    {
      stopCalls.insert(stopCalls.end(), list.begin(), list.end());
      index.push_back(static_cast<uint32_t>(stopCalls.size()));
    }
    std::vector<timetable::Transfer> transfers;
    for (auto t : m_transfers)
      transfers.push_back({place[t.m_from], place[t.m_to], t.m_minutes, t.m_type});
    std::sort(transfers.begin(), transfers.end(),
              [](auto const & a, auto const & b) { return std::pair(a.m_from, a.m_to) < std::pair(b.m_from, b.m_to); });

    std::vector<uint8_t> table, body;
    uint32_t count = 0;
    auto const add = [&](char const * tag, auto const & rows)
    {
      using Row = typename std::decay_t<decltype(rows)>::value_type;
      auto const put = [&table](auto value)
      {
        auto const * p = reinterpret_cast<uint8_t const *>(&value);
        table.insert(table.end(), p, p + sizeof(value));
      };
      table.insert(table.end(), tag, tag + 4);
      put(static_cast<uint32_t>(sizeof(Row)));
      put(static_cast<uint64_t>(64 + 18 * 24 + body.size()));
      put(static_cast<uint64_t>(rows.size() * sizeof(Row)));
      auto const * p = reinterpret_cast<uint8_t const *>(rows.data());
      body.insert(body.end(), p, p + rows.size() * sizeof(Row));
      body.resize((body.size() + 7) / 8 * 8);
      ++count;
    };
    add("STRS", m_strings);
    add("FEED", m_feeds);
    auto zones = m_zones;
    zones[0].m_changesEnd = static_cast<uint32_t>(m_changes.size());
    add("ZONE", zones);
    add("ZCHG", m_changes);
    add("DAYS", m_origins);
    add("AGCY", m_agencies);
    add("LINE", m_lines);
    add("STOP", stops);
    add("CELL", cells);
    add("PATT", m_patterns);
    add("PSTP", calls);
    add("TRIP", m_trips);
    add("PROF", m_profiles);
    add("SERV", m_services);
    add("SPIX", index);
    add("SPAT", stopCalls);
    add("XFER", transfers);
    add("SHPE", m_shapes);

    std::vector<uint8_t> file(64);
    std::memcpy(file.data(), "SCARTTB1", 8);
    file.insert(file.end(), table.begin(), table.end());
    file.insert(file.end(), body.begin(), body.end());
    auto const put = [&file](size_t at, auto value) { std::memcpy(file.data() + at, &value, sizeof(value)); };
    put(8, uint32_t{1});
    put(12, uint32_t{64});
    put(28, count);
    put(32, kFirstDay);
    put(36, kDays);
    file[40] = 't';
    Seal(file);
    return file;
  }

  /// Makes the size and the checksum right again after a change.
  static void Seal(std::vector<uint8_t> & file)
  {
    uint64_t const size = file.size();
    std::memcpy(file.data() + 16, &size, sizeof(size));
    uint32_t const crc = static_cast<uint32_t>(crc32(0, file.data() + 64, static_cast<uInt>(file.size() - 64)));
    std::memcpy(file.data() + 24, &crc, sizeof(crc));
  }

  std::shared_ptr<timetable::Timetable const> Open() const { return Open(Build()); }
  static std::shared_ptr<timetable::Timetable const> Open(std::vector<uint8_t> data)
  {
    return std::make_shared<timetable::Timetable const>(std::make_unique<Bytes>(std::move(data)));
  }

  std::vector<timetable::Transfer> m_transfers;
  std::vector<timetable::ZoneChange> m_changes;
  std::vector<uint32_t> m_origins;
  std::vector<timetable::Feed> m_feeds;

private:
  static size_t constexpr kWords = (kDays + 31) / 32;

  std::vector<uint8_t> m_strings, m_shapes;
  std::vector<timetable::Zone> m_zones;
  std::vector<timetable::Agency> m_agencies;
  std::vector<timetable::Line> m_lines;
  std::vector<timetable::Stop> m_stops;
  std::vector<timetable::Pattern> m_patterns;
  std::vector<uint32_t> m_calls;
  std::vector<timetable::Trip> m_trips;
  std::vector<uint16_t> m_profiles;
  std::vector<uint32_t> m_services;
};

inline int64_t constexpr At(uint32_t day, int hours, int minutes)
{
  return ((Builder::kFirstDay + int64_t{day}) * 24 * 60 + hours * 60 + minutes) * 60;
}
}  // namespace timetable_tests

#include "routing/truck/truck_area.hpp"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <utility>

namespace routing::truck
{
namespace
{
double constexpr kUnitsPerDegree = 100'000.0;

/// Once something can't be read, everything after it reads as zero and IsGood() is false.
class ByteReader
{
public:
  explicit ByteReader(std::string const & data) : m_data(data) {}

  bool IsGood() const { return m_isGood; }

  uint8_t Byte()
  {
    if (!m_isGood || m_pos >= m_data.size())
    {
      m_isGood = false;
      return 0;
    }
    return static_cast<uint8_t>(m_data[m_pos++]);
  }

  uint32_t Number()
  {
    uint32_t n = 0;
    for (uint32_t shift = 0; shift < 35; shift += 7)
    {
      uint8_t const b = Byte();
      n |= static_cast<uint32_t>(b & 0x7f) << shift;
      if (b < 0x80)
        return n;
    }
    m_isGood = false;
    return 0;
  }

  int32_t Signed()
  {
    uint32_t const n = Number();
    return static_cast<int32_t>((n >> 1) ^ (~(n & 1) + 1));
  }

  /// How many things follow; each takes a byte at least.
  uint32_t Count()
  {
    uint32_t const n = Number();
    if (n > m_data.size() - m_pos)
      m_isGood = false;
    return m_isGood ? n : 0;
  }

  std::string Text()
  {
    uint32_t const size = Count();
    m_pos += size;
    return m_data.substr(m_pos - size, size);
  }

private:
  std::string const & m_data;
  size_t m_pos = 0;
  bool m_isGood = true;
};
}  // namespace

std::string GetAreaName(ms::LatLon const & point)
{
  int const lat = static_cast<int>(std::floor(point.m_lat));
  int const lon = static_cast<int>(std::floor(point.m_lon));
  char name[32];
  std::snprintf(name, sizeof(name), "%c%02d%c%03d", lat >= 0 ? 'N' : 'S', std::abs(lat), lon >= 0 ? 'E' : 'W',
                std::abs(lon));
  return name;
}

std::optional<std::vector<Stretch>> ReadArea(std::string const & data,
                                             std::function<bool(Limit const &)> const & isWanted)
{
  ByteReader reader(data);
  for (char const c : {'T', 'R', 'K', '1'})
    if (reader.Byte() != static_cast<uint8_t>(c))
      return {};

  std::vector<std::vector<Limit>> sets(reader.Count());
  for (auto & set : sets)
  {
    for (uint32_t i = reader.Count(); i > 0; --i)
    {
      uint8_t const kind = reader.Byte();
      uint8_t const flags = reader.Byte();
      uint32_t const value = reader.Number();
      // A kind from a newer file is skipped, not guessed.
      if (!reader.IsGood() || kind >= static_cast<uint8_t>(LimitKind::Count))
        continue;
      Limit const limit{static_cast<LimitKind>(kind), value, static_cast<uint8_t>(flags & 3), (flags & 4) != 0,
                        (flags & 8) != 0};
      if (isWanted(limit))
        set.push_back(limit);
    }
  }

  std::vector<std::string> roadNumbers(reader.Count());
  for (auto & numbers : roadNumbers)
    numbers = reader.Text();

  std::vector<Stretch> stretches;
  auto constexpr kUnits = static_cast<int64_t>(kUnitsPerDegree);
  int64_t lastLat = 0;
  int64_t lastLon = 0;
  for (uint32_t i = reader.Count(); i > 0; --i)
  {
    uint32_t const set = reader.Number();
    uint8_t const flags = reader.Byte();
    uint32_t const road = (flags & 16) != 0 ? reader.Number() : 0;
    int const spot = (flags & 32) != 0 ? reader.Byte() : -1;
    uint32_t const count = reader.Count();
    if (!reader.IsGood() || set >= sets.size() || count < 2 || ((flags & 16) != 0 && road >= roadNumbers.size()))
      return {};

    bool const isKept = !sets[set].empty();
    std::vector<ms::LatLon> points;
    if (isKept)
      points.reserve(count);
    int64_t lat = lastLat;
    int64_t lon = lastLon;
    for (uint32_t k = 0; k < count; ++k)
    {
      int64_t const dLat = reader.Signed();
      int64_t const dLon = reader.Signed();
      lat += dLat;
      lon += dLon;
      // A damaged number would make a line around the world.
      if (std::abs(lat) > 90 * kUnits || std::abs(lon) > 181 * kUnits ||
          (k > 0 && (std::abs(dLat) > kUnits || std::abs(dLon) > kUnits)))
      {
        return {};
      }
      if (k == 0)
      {
        lastLat = lat;
        lastLon = lon;
      }
      if (isKept)
        points.emplace_back(static_cast<double>(lat) / kUnitsPerDegree, static_cast<double>(lon) / kUnitsPerDegree);
    }
    if (!reader.IsGood())
      return {};
    if (isKept)
      stretches.push_back({sets[set], (flags & 16) != 0 ? roadNumbers[road] : std::string(), spot, std::move(points)});
  }
  if (!reader.IsGood())
    return {};
  return stretches;
}
}  // namespace routing::truck

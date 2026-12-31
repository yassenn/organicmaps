#include "generator/final_processor_utils.hpp"

#include "coding/file_reader.hpp"

#include "platform/platform.hpp"

#include <algorithm>
#include <fstream>
#include <iterator>
#include <tuple>
#include <utility>

namespace generator
{
using namespace feature;

namespace
{
struct OrderKey
{
  explicit OrderKey(FeatureBuilder const & fb)
    : m_geomType(static_cast<int8_t>(fb.GetGeomType()))
    , m_id(fb.GetMostGenericOsmId())  // may be empty ID
    , m_pointsCount(fb.GetPointsCount())
    , m_keyPoint(fb.GetKeyPoint())
  {}

  bool operator<(OrderKey const & rhs) const
  {
    return std::tie(m_geomType, m_id, m_pointsCount, m_keyPoint) <
           std::tie(rhs.m_geomType, rhs.m_id, rhs.m_pointsCount, rhs.m_keyPoint);
  }

  int8_t m_geomType;
  base::GeoObjectId m_id;
  size_t m_pointsCount;
  m2::PointD m_keyPoint;
};
}  // namespace

bool Less(FeatureBuilder const & lhs, FeatureBuilder const & rhs)
{
  return OrderKey(lhs) < OrderKey(rhs);
}

void Order(std::vector<FeatureBuilder> & fbs)
{
  std::sort(std::begin(fbs), std::end(fbs), Less);
}

void ForEachFeatureRawFormatOrdered(std::string const & filename, std::function<void(FeatureBuilder && fb)> const & fn)
{
  // Happens in tests when the file is empty (no valid Features to emit).
  if (!Platform::IsFileExistsByFullPath(filename))
    return;

  std::vector<std::pair<OrderKey, uint64_t>> order;
  ForEachFeatureRawFormat(filename, [&order](FeatureBuilder && fb, uint64_t pos) { order.emplace_back(fb, pos); });
  std::sort(order.begin(), order.end());

  FileReader const reader(filename);
  for (auto const & [_, pos] : order)
  {
    ReaderSource<FileReader> src(reader);
    src.Skip(pos);
    FeatureBuilder fb;
    ReadFromSourceRawFormat(src, fb);
    fn(std::move(fb));
  }
}

void OrderTextFileByLine(std::string const & filename)
{
  std::ifstream istream;
  istream.exceptions(std::fstream::badbit);
  istream.open(filename);
  std::vector<std::string> lines;
  std::string line;
  while (std::getline(istream, line))
    lines.emplace_back(std::move(line));

  std::sort(std::begin(lines), std::end(lines));
  istream.close();

  std::ofstream ostream;
  ostream.exceptions(std::fstream::failbit | std::fstream::badbit);
  ostream.open(filename);
  std::copy(std::begin(lines), std::end(lines), std::ostream_iterator<std::string>(ostream, "\n"));
}

std::vector<std::vector<std::string>> GetAffiliations(std::vector<FeatureBuilder> const & fbs,
                                                      AffiliationInterface const & affiliation, size_t threadsCount)
{
  base::ComputationalThreadPool pool(threadsCount);
  std::vector<std::future<std::vector<std::string>>> futuresAffiliations;
  for (auto const & fb : fbs)
  {
    auto result = pool.Submit([&]() { return affiliation.GetAffiliations(fb); });
    futuresAffiliations.emplace_back(std::move(result));
  }

  std::vector<std::vector<std::string>> resultAffiliations;
  resultAffiliations.reserve(futuresAffiliations.size());
  for (auto & f : futuresAffiliations)
    resultAffiliations.emplace_back(f.get());

  return resultAffiliations;
}
}  // namespace generator

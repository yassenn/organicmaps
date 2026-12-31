#pragma once

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"
#include "geometry/region2d.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace generator
{
/// Answers the same as m2::RegionD::Contains, but looks only at the edges near the latitude of the point.
/// It is for many points against one polygon: the biggest lakes have thousands of islands.
class PolygonIndex
{
public:
  /// @param points Should outlive the index.
  explicit PolygonIndex(std::vector<m2::PointD> const & points) : m_points(points)
  {
    CHECK(!points.empty(), ());

    double totalHeight = 0;
    ForEachEdge([&](size_t, m2::PointD const & prev, m2::PointD const & curr)
    {
      m_rect.Add(curr);
      totalHeight += std::fabs(curr.y - prev.y);
    });

    // About 8 edges for a band, but not so thin bands that an edge is copied to more than 2 of them on average.
    double const count = static_cast<double>(points.size());
    m_bandHeight = std::max({m_rect.SizeY() / (count / 8 + 1), totalHeight / (2 * count), kEps});

    m_offsets.resize(GetBand(m_rect.maxY()) + 2);
    ForEachEdgeBand([this](size_t, size_t band) { ++m_offsets[band + 1]; });
    for (size_t i = 1; i < m_offsets.size(); ++i)
      m_offsets[i] += m_offsets[i - 1];

    m_edges.resize(m_offsets.back());
    auto next = m_offsets;
    ForEachEdgeBand([&](size_t i, size_t band) { m_edges[next[band]++] = static_cast<uint32_t>(i); });
  }

  bool Contains(m2::PointD const & pt) const
  {
    if (!m_rect.IsPointInside(pt))
      return false;

    // See m2::Region::Contains.
    m2::detail::DefEqualFloat const equalF;
    bool rCross = false;
    bool lCross = false;
    auto const band = GetBand(pt.y);
    for (auto i = m_offsets[band]; i < m_offsets[band + 1]; ++i)
    {
      size_t const idx = m_edges[i];
      if (equalF.EqualPoints(m_points[idx], pt))
        return true;

      auto const curr = m_points[idx] - pt;
      auto const prev = m_points[idx == 0 ? m_points.size() - 1 : idx - 1] - pt;
      bool const rCheck = (curr.y > 0) != (prev.y > 0);
      bool const lCheck = (curr.y < 0) != (prev.y < 0);
      if (!rCheck && !lCheck)
        continue;

      double const cp = m2::CrossProduct(curr, prev);
      if (equalF.EqualZeroSquarePrecision(cp))
        continue;

      bool const isRight = (cp > 0) == (prev.y > curr.y);
      rCross ^= rCheck && isRight;
      lCross ^= lCheck && !isRight;
    }

    // Different parity means that the point is on the edge.
    return rCross || lCross;
  }

private:
  // More than the precision of comparing points.
  static double constexpr kEps = 1.0E-8;

  size_t GetBand(double y) const { return static_cast<size_t>(std::max(0.0, y - m_rect.minY()) / m_bandHeight); }

  template <class Fn>
  void ForEachEdge(Fn && fn) const
  {
    for (size_t i = 0; i < m_points.size(); ++i)
      fn(i, m_points[i == 0 ? m_points.size() - 1 : i - 1], m_points[i]);
  }

  template <class Fn>
  void ForEachEdgeBand(Fn && fn) const
  {
    ForEachEdge([&](size_t i, m2::PointD const & prev, m2::PointD const & curr)
    {
      auto const last = std::min(GetBand(std::max(prev.y, curr.y) + kEps), m_offsets.size() - 2);
      for (auto band = GetBand(std::min(prev.y, curr.y) - kEps); band <= last; ++band)
        fn(i, band);
    });
  }

  std::vector<m2::PointD> const & m_points;
  m2::RectD m_rect;
  double m_bandHeight = 0;
  // Edges of the band i are m_edges[m_offsets[i], m_offsets[i + 1]). An edge has the index of its last point.
  std::vector<size_t> m_offsets;
  std::vector<uint32_t> m_edges;
};
}  // namespace generator

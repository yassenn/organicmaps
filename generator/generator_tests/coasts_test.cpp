#include "testing/testing.hpp"

#include "generator/coastlines_generator.hpp"
#include "generator/feature_builder.hpp"
#include "generator/feature_generator.hpp"
#include "generator/feature_helpers.hpp"

#include "coding/point_coding.hpp"

#include "geometry/cellid.hpp"
#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/region2d/binary_operators.hpp"

#include "indexer/cell_id.hpp"
#include "indexer/scales.hpp"

#include "base/logging.hpp"

#include <cmath>
#include <string>
#include <vector>

namespace coasts_test
{
using feature::FeatureBuilder;

static m2::PointU D2I(double x, double y)
{
  return PointDToPointU(m2::PointD(x, y), kPointCoordBits);
}

class ProcessCoastsBase
{
public:
  explicit ProcessCoastsBase(std::vector<std::string> const & vID) : m_vID(vID) {}

protected:
  bool HasID(FeatureBuilder const & fb) const
  {
    TEST(fb.IsCoastCell(), ());
    return base::IsExist(m_vID, fb.GetName());
  }

private:
  std::vector<std::string> const & m_vID;
};

class DoPrintCoasts : public ProcessCoastsBase
{
public:
  explicit DoPrintCoasts(std::vector<std::string> const & vID) : ProcessCoastsBase(vID) {}

  void operator()(FeatureBuilder const & fb, uint64_t)
  {
    if (HasID(fb))
    {
      // Check common params.
      TEST(fb.IsArea(), ());
      int const upperScale = scales::GetUpperScale();
      TEST(fb.IsDrawableInRange(0, upperScale), ());

      m2::RectD const rect = fb.GetLimitRect();
      LOG(LINFO, ("ID =", fb.GetName(), "Rect =", rect, "Polygons =", fb.GetGeometry()));

      // Make bound rect inflated a little.
      feature::DistanceToSegmentWithRectBounds distFn(rect);
      m2::RectD const boundRect = m2::Inflate(rect, distFn.GetEpsilon(), distFn.GetEpsilon());

      using Points = std::vector<m2::PointD>;
      using Polygons = std::list<Points>;

      Polygons const & poly = fb.GetGeometry();

      // Check that all simplifications are inside bound rect.
      for (int level = 0; level <= upperScale; ++level)
      {
        TEST(fb.IsDrawableInRange(level, level), ());

        for (auto const & rawPts : poly)
        {
          Points pts;
          SimplifyPoints(distFn, level, rawPts, pts);

          LOG(LINFO, ("Simplified. Level =", level, "Points =", pts));

          for (auto const & p : pts)
            TEST(boundRect.IsPointInside(p), (p));
        }
      }
    }
  }
};

class DoCopyCoasts : public ProcessCoastsBase
{
public:
  DoCopyCoasts(std::string const & fName, std::vector<std::string> const & vID)
    : ProcessCoastsBase(vID)
    , m_collector(fName)
  {}

  void operator()(FeatureBuilder const & fb1, uint64_t)
  {
    if (HasID(fb1))
      m_collector.Collect(fb1);
  }

private:
  feature::FeaturesCollector m_collector;
};

// Cutting a coast near the cell first must not change what the exact intersection gives.
UNIT_TEST(Coasts_ClipByRect)
{
  // A coast with deep bays: it enters and leaves each cell many times.
  m2::RegionI coast;
  int constexpr kPoints = 5000;
  for (int i = 0; i < kPoints; ++i)
  {
    double const angle = 2 * math::pi * i / kPoints;
    double const radius = 1.0E6 * (1.0 + 0.7 * std::sin(37 * angle) + 0.05 * std::sin(1001 * angle));
    coast.AddPoint({static_cast<int32_t>(radius * std::cos(angle)), static_cast<int32_t>(radius * std::sin(angle))});
  }

  int constexpr kCell = 250000;
  int nonEmpty = 0;
  for (int x = -8; x < 8; ++x)
  {
    for (int y = -8; y < 8; ++y)
    {
      m2::RectI const rect(x * kCell, y * kCell, (x + 1) * kCell, (y + 1) * kCell);
      m2::RegionI cell;
      cell.AddPoint({rect.minX(), rect.minY()});
      cell.AddPoint({rect.minX(), rect.maxY()});
      cell.AddPoint({rect.maxX(), rect.maxY()});
      cell.AddPoint({rect.maxX(), rect.minY()});

      m2::MultiRegionI expected, actual;
      m2::IntersectRegions(cell, coast, expected);

      m2::RectI margin = rect;
      margin.Inflate(16, 16);
      auto const clipped = coastlines_generator::ClipByRect(coast, margin);
      if (clipped.IsValid())
        m2::IntersectRegions(cell, clipped, actual);

      // Points on the cut edges are rounded, so allow one unit along the sides of the cell.
      TEST_LESS(std::fabs(double(m2::Area(expected)) - double(m2::Area(actual))), 4.0 * kCell, (x, y));
      TEST_EQUAL(expected.size(), actual.size(), (x, y));
      nonEmpty += !expected.empty();
    }
  }
  TEST_GREATER(nonEmpty, 100, ());
}

UNIT_TEST(CellID_CheckRectPoints)
{
  int const level = 6;
  int const count = 1 << 2 * level;

  using Id = m2::CellId<19>;
  using Converter = CellIdConverter<mercator::Bounds, Id>;

  for (size_t i = 0; i < count; ++i)
  {
    Id const cell = Id::FromBitsAndLevel(i, level);
    std::pair<uint32_t, uint32_t> const xy = cell.XY();
    uint32_t const r = 2 * cell.Radius();
    uint32_t const bound = (1 << level) * r;

    double minX, minY, maxX, maxY;
    Converter::GetCellBounds(cell, minX, minY, maxX, maxY);

    double minX_, minY_, maxX_, maxY_;
    if (xy.first > r)
    {
      Id neighbour = Id::FromXY(xy.first - r, xy.second, level);
      Converter::GetCellBounds(neighbour, minX_, minY_, maxX_, maxY_);

      TEST_ALMOST_EQUAL_ULPS(minX, maxX_, ());
      TEST_ALMOST_EQUAL_ULPS(minY, minY_, ());
      TEST_ALMOST_EQUAL_ULPS(maxY, maxY_, ());

      TEST_EQUAL(D2I(minX, minY), D2I(maxX_, minY_), ());
      TEST_EQUAL(D2I(minX, maxY), D2I(maxX_, maxY_), ());
    }

    if (xy.first + r < bound)
    {
      Id neighbour = Id::FromXY(xy.first + r, xy.second, level);
      Converter::GetCellBounds(neighbour, minX_, minY_, maxX_, maxY_);

      TEST_ALMOST_EQUAL_ULPS(maxX, minX_, ());
      TEST_ALMOST_EQUAL_ULPS(minY, minY_, ());
      TEST_ALMOST_EQUAL_ULPS(maxY, maxY_, ());

      TEST_EQUAL(D2I(maxX, minY), D2I(minX_, minY_), ());
      TEST_EQUAL(D2I(maxX, maxY), D2I(minX_, maxY_), ());
    }

    if (xy.second > r)
    {
      Id neighbour = Id::FromXY(xy.first, xy.second - r, level);
      Converter::GetCellBounds(neighbour, minX_, minY_, maxX_, maxY_);

      TEST_ALMOST_EQUAL_ULPS(minY, maxY_, ());
      TEST_ALMOST_EQUAL_ULPS(minX, minX_, ());
      TEST_ALMOST_EQUAL_ULPS(maxX, maxX_, ());

      TEST_EQUAL(D2I(minX, minY), D2I(minX_, maxY_), ());
      TEST_EQUAL(D2I(maxX, minY), D2I(maxX_, maxY_), ());
    }

    if (xy.second + r < bound)
    {
      Id neighbour = Id::FromXY(xy.first, xy.second + r, level);
      Converter::GetCellBounds(neighbour, minX_, minY_, maxX_, maxY_);

      TEST_ALMOST_EQUAL_ULPS(maxY, minY_, ());
      TEST_ALMOST_EQUAL_ULPS(minX, minX_, ());
      TEST_ALMOST_EQUAL_ULPS(maxX, maxX_, ());

      TEST_EQUAL(D2I(minX, maxY), D2I(minX_, minY_), ());
      TEST_EQUAL(D2I(maxX, maxY), D2I(maxX_, minY_), ());
    }
  }
}

/*
UNIT_TEST(WorldCoasts_CheckBounds)
{
  std::vector<std::string> vID;

  // bounds
  vID.push_back("2222");
  vID.push_back("3333");
  vID.push_back("0000");
  vID.push_back("1111");

  // bad cells
  vID.push_back("2021");
  vID.push_back("2333");
  vID.push_back("3313");
  vID.push_back("1231");
  vID.push_back("32003");
  vID.push_back("21330");
  vID.push_back("20110");
  vID.push_back("03321");
  vID.push_back("12323");
  vID.push_back("1231");
  vID.push_back("1311");

  //DoPrintCoasts doProcess(vID);
  DoCopyCoasts doProcess("/Users/alena/omim/omim/data/WorldCoasts.mwm.tmp", vID);
  ForEachFeatureRawFormat("/Users/alena/omim/omim-indexer-tmp/WorldCoasts.mwm.tmp", doProcess);
}
*/
}  // namespace coasts_test

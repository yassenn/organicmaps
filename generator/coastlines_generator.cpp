#include "generator/coastlines_generator.hpp"

#include "generator/feature_builder.hpp"

#include "indexer/cell_id.hpp"
#include "indexer/ftypes_matcher.hpp"

#include "coding/point_coding.hpp"

#include "geometry/region2d/binary_operators.hpp"

#include "base/logging.hpp"

#include <cmath>
#include <condition_variable>
#include <functional>
#include <limits>
#include <thread>

namespace coastlines_generator
{
using RegionT = m2::RegionI;
using PointT = m2::PointI;
using RectT = m2::RectI;

m2::RectD GetLimitRect(RegionT const & rgn)
{
  RectT const r = rgn.GetRect();
  return m2::RectD(r.minX(), r.minY(), r.maxX(), r.maxY());
}

PointT D2I(m2::PointD const & p)
{
  m2::PointU const pu = PointDToPointU(p, kPointCoordBits);
  return PointT(static_cast<int32_t>(pu.x), static_cast<int32_t>(pu.y));
}

m2::RegionI CreateRegionI(std::vector<m2::PointD> const & poly)
{
  CHECK_GREATER(poly.size(), 2, ());
  CHECK(poly.front().EqualDxDy(poly.back(), 1.0E-12), (poly.front(), poly.back()));

  m2::RegionI rgn;
  for (auto it = poly.begin() + 1; it != poly.end(); ++it)
    rgn.AddPoint(D2I(*it));
  return rgn;
}

m2::RegionI ClipByRect(m2::RegionI const & rgn, m2::RectI const & rect)
{
  // Sutherland-Hodgman algorithm, one pass for each side of |rect|.
  std::vector<PointT> src, dst;
  auto const clip = [&dst](auto const & points, bool byX, int32_t bound, bool isMin)
  {
    dst.clear();
    if (std::empty(points))
      return;

    auto const isInside = [&](PointT const & p)
    {
      int32_t const v = byX ? p.x : p.y;
      return isMin ? v >= bound : v <= bound;
    };

    PointT prev = points.back();
    bool prevInside = isInside(prev);
    for (PointT const & curr : points)
    {
      bool const currInside = isInside(curr);
      if (currInside != prevInside)
      {
        double const from = byX ? prev.x : prev.y;
        double const to = byX ? curr.x : curr.y;
        double const k = (bound - from) / (to - from);
        if (byX)
          dst.emplace_back(bound, static_cast<int32_t>(std::lround(prev.y + k * (double(curr.y) - prev.y))));
        else
          dst.emplace_back(static_cast<int32_t>(std::lround(prev.x + k * (double(curr.x) - prev.x))), bound);
      }
      if (currInside)
        dst.push_back(curr);

      prev = curr;
      prevInside = currInside;
    }
  };

  clip(rgn.Data(), true /* byX */, rect.minX(), true /* isMin */);
  src.swap(dst);
  clip(src, true /* byX */, rect.maxX(), false /* isMin */);
  src.swap(dst);
  clip(src, false /* byX */, rect.minY(), true /* isMin */);
  src.swap(dst);
  clip(src, false /* byX */, rect.maxY(), false /* isMin */);

  return m2::RegionI(std::move(dst));
}

class DoAddToTree : public FeatureEmitterIFace
{
  CoastlineFeaturesGenerator & m_rMain;
  size_t m_notMergedCoastsCount;
  size_t m_totalNotMergedCoastsPoints;

public:
  explicit DoAddToTree(CoastlineFeaturesGenerator & rMain)
    : m_rMain(rMain)
    , m_notMergedCoastsCount(0)
    , m_totalNotMergedCoastsPoints(0)
  {}

  virtual void operator()(feature::FeatureBuilder const & fb)
  {
    if (fb.IsGeometryClosed())
      m_rMain.AddRegionToTree(fb);
    else
    {
      base::GeoObjectId const firstWay = fb.GetFirstOsmId();
      base::GeoObjectId const lastWay = fb.GetLastOsmId();
      if (firstWay == lastWay)
        LOG(LINFO, ("Not merged coastline, way", firstWay.GetSerialId(), "(", fb.GetPointsCount(), "points)"));
      else
        LOG(LINFO, ("Not merged coastline, ways", firstWay.GetSerialId(), "to", lastWay.GetSerialId(), "(",
                    fb.GetPointsCount(), "points)"));
      ++m_notMergedCoastsCount;
      m_totalNotMergedCoastsPoints += fb.GetPointsCount();
    }
  }

  bool HasNotMergedCoasts() const { return m_notMergedCoastsCount != 0; }

  size_t GetNotMergedCoastsCount() const { return m_notMergedCoastsCount; }

  size_t GetNotMergedCoastsPoints() const { return m_totalNotMergedCoastsPoints; }
};

class DoDifference
{
  RectT m_src;
  std::vector<RegionT> m_res;
  size_t const m_maxInputPoints;
  size_t m_inputPoints = 0;

public:
  /// @param maxInputPoints Give up when the coasts near the cell have more points.
  DoDifference(RegionT const & rgn, size_t maxInputPoints) : m_maxInputPoints(maxInputPoints)
  {
    m_res.push_back(rgn);
    m_src = rgn.GetRect();
  }

  void operator()(RegionT const & r)
  {
    // The cell will be split anyway.
    if (IsTooComplex())
      return;

    // if r is fully inside source rect region,
    // put it to the result vector without any intersection
    if (m_src.IsRectInside(r.GetRect()))
    {
      m_res.push_back(r);
      m_inputPoints += r.GetPointsCount();
    }
    else
    {
      // A continent has millions of points and is cut by hundreds of cells, so throw away everything far from the
      // cell before the slow exact operation. The margin keeps the edges made by clipping out of the result.
      int32_t constexpr kMargin = 16;
      RectT rect = m_src;
      rect.Inflate(kMargin, kMargin);
      auto const clipped = ClipByRect(r, rect);
      m_inputPoints += clipped.GetPointsCount();
      if (clipped.IsValid() && !IsTooComplex())
        m2::IntersectRegions(m_res.front(), clipped, m_res);
    }
  }

  bool IsTooComplex() const { return m_inputPoints > m_maxInputPoints; }

  size_t GetPointsCount() const
  {
    size_t count = 0;
    for (size_t i = 0; i < m_res.size(); ++i)
      count += m_res[i].GetPointsCount();
    return count;
  }

  void AssignGeometry(feature::FeatureBuilder & fb)
  {
    for (size_t i = 0; i < m_res.size(); ++i)
    {
      std::vector<m2::PointD> points;
      points.reserve(m_res[i].Size() + 1);

      m_res[i].ForEachPoint([&points](PointT const & p)
      {
        points.push_back(
            PointUToPointD(m2::PointU(static_cast<uint32_t>(p.x), static_cast<uint32_t>(p.y)), kPointCoordBits));
      });

      fb.AddPolygon(std::move(points));
    }
  }
};
}  // namespace coastlines_generator

CoastlineFeaturesGenerator::CoastlineFeaturesGenerator() : m_merger(kPointCoordBits, true /* growAtBack */) {}

void CoastlineFeaturesGenerator::AddRegionToTree(feature::FeatureBuilder const & fb)
{
  ASSERT(fb.IsGeometryClosed(), ());

  fb.ForEachPolygon([&](auto const & polygon)
  {
    if (polygon.empty())
      return;

    using namespace coastlines_generator;
    RegionT rgn = CreateRegionI(polygon);
    auto const limitRect = GetLimitRect(rgn);

    m_tree.Add(std::move(rgn), limitRect);
  });
}

void CoastlineFeaturesGenerator::Process(feature::FeatureBuilder const & fb)
{
  if (fb.IsGeometryClosed())
    AddRegionToTree(fb);
  else
    m_merger(fb);
}

bool CoastlineFeaturesGenerator::Finish()
{
  coastlines_generator::DoAddToTree doAdd(*this);
  m_merger.DoMerge(doAdd);

  if (doAdd.HasNotMergedCoasts())
  {
    LOG(LINFO, ("Total not merged coasts:", doAdd.GetNotMergedCoastsCount()));
    LOG(LINFO, ("Total points in not merged coasts:", doAdd.GetNotMergedCoastsPoints()));
    return false;
  }

  return true;
}

class RegionInCellSplitter final
{
public:
  using TCell = RectId;
  using TIndex = m4::Tree<m2::RegionI>;
  using TProcessResultFunc = std::function<void(TCell const &, coastlines_generator::DoDifference &)>;

  static int constexpr kStartLevel = 4;
  static int constexpr kHighLevel = 10;
  static int constexpr kMaxPoints = 20000;

protected:
  struct Context
  {
    std::mutex mutexTasks;
    std::list<TCell> listTasks;
    std::condition_variable listCondVar;
    size_t inWork = 0;
    TProcessResultFunc processResultFunc;
  };

  Context & m_ctx;
  TIndex const & m_index;

  RegionInCellSplitter(Context & ctx, TIndex const & index) : m_ctx(ctx), m_index(index) {}

public:
  static bool Process(size_t numThreads, size_t baseScale, TIndex const & index, TProcessResultFunc funcResult)
  {
    /// @todo Replace with base::ComputationalThreadPool

    Context ctx;

    for (size_t i = 0; i < TCell::TotalCellsOnLevel(baseScale); ++i)
      ctx.listTasks.push_back(TCell::FromBitsAndLevel(i, static_cast<int>(baseScale)));

    ctx.processResultFunc = funcResult;

    std::vector<RegionInCellSplitter> instances;
    std::vector<std::thread> threads;
    for (size_t i = 0; i < numThreads; ++i)
    {
      instances.emplace_back(RegionInCellSplitter(ctx, index));
      threads.emplace_back(instances.back());
    }

    for (auto & thread : threads)
      thread.join();

    // return true if listTask has no error cells
    return ctx.listTasks.empty();
  }

  bool ProcessCell(TCell const & cell)
  {
    // get rect cell
    double minX, minY, maxX, maxY;
    CellIdConverter<mercator::Bounds, TCell>::GetCellBounds(cell, minX, minY, maxX, maxY);

    using namespace coastlines_generator;
    // create rect region
    PointT arr[] = {D2I(m2::PointD(minX, minY)), D2I(m2::PointD(minX, maxY)), D2I(m2::PointD(maxX, maxY)),
                    D2I(m2::PointD(maxX, minY))};
    RegionT rectR(arr, arr + ARRAY_SIZE(arr));

    // Do 'and' with all regions and accumulate the result, including bound region.
    // In 'odd' parts we will have an ocean.
    // The exact operation drops a few points, so be sure that the result will be too big when it is skipped.
    bool const canSplit = cell.Level() < kHighLevel;
    DoDifference doDiff(rectR, canSplit ? 2 * kMaxPoints : std::numeric_limits<size_t>::max());
    m_index.ForEachInRect(GetLimitRect(rectR), std::bind<void>(std::ref(doDiff), std::placeholders::_1));

    // Check if too many points for feature.
    if (canSplit && (doDiff.IsTooComplex() || doDiff.GetPointsCount() >= kMaxPoints))
      return false;

    m_ctx.processResultFunc(cell, doDiff);
    return true;
  }

  void operator()()
  {
    // thread main loop
    while (true)
    {
      std::unique_lock lock(m_ctx.mutexTasks);
      m_ctx.listCondVar.wait(lock, [&] { return (!m_ctx.listTasks.empty() || m_ctx.inWork == 0); });
      if (m_ctx.listTasks.empty())
        break;

      TCell currentCell = m_ctx.listTasks.front();
      m_ctx.listTasks.pop_front();
      ++m_ctx.inWork;
      lock.unlock();

      bool const done = ProcessCell(currentCell);

      lock.lock();
      // return to queue not ready cells
      if (!done)
        for (int8_t i = 0; i < TCell::MAX_CHILDREN; ++i)
          m_ctx.listTasks.push_back(currentCell.Child(i));
      --m_ctx.inWork;
      m_ctx.listCondVar.notify_all();
    }
  }
};

std::vector<feature::FeatureBuilder> CoastlineFeaturesGenerator::GetFeatures(size_t maxThreads)
{
  uint32_t const coastType = ftypes::IsCoastlineChecker::Instance().GetType();

  std::vector<feature::FeatureBuilder> features;
  std::mutex featuresMutex;

  RegionInCellSplitter::Process(
      maxThreads, RegionInCellSplitter::kStartLevel, m_tree,
      [&](RegionInCellSplitter::TCell const & cell, coastlines_generator::DoDifference & cellData)
  {
    feature::FeatureBuilder fb;
    fb.SetCoastCell(cell.ToInt64(RegionInCellSplitter::kHighLevel + 1));

    cellData.AssignGeometry(fb);
    fb.SetArea();
    fb.AddType(coastType);

    // Should represent non-empty geometry
    CHECK_GREATER(fb.GetPolygonsCount(), 0, ());
    CHECK_GREATER_OR_EQUAL(fb.GetPointsCount(), 3, ());

    std::lock_guard lock(featuresMutex);
    features.emplace_back(std::move(fb));
  });

  return features;
}

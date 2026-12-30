#include "followed_polyline.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace routing
{
using Iter = routing::FollowedPolyline::Iter;

Iter FollowedPolyline::Begin() const
{
  ASSERT(IsValid(), ());
  return Iter(m_poly.Front(), 0);
}

Iter FollowedPolyline::End() const
{
  ASSERT(IsValid(), ());
  return Iter(m_poly.Back(), m_poly.GetSize() - 1);
}

Iter FollowedPolyline::GetIterToIndex(size_t index) const
{
  ASSERT(IsValid(), ());
  ASSERT_LESS(index, m_poly.GetSize(), ());

  return Iter(m_poly.GetPoint(index), index);
}

double FollowedPolyline::GetDistanceM(Iter const & it1, Iter const & it2) const
{
  ASSERT(IsValid(), ());
  ASSERT(it1.IsValid() && it2.IsValid(), ());
  ASSERT_LESS_OR_EQUAL(it1.m_ind, it2.m_ind, ());
  ASSERT_LESS(it1.m_ind, m_poly.GetSize(), ());
  ASSERT_LESS(it2.m_ind, m_poly.GetSize(), ());

  if (it1.m_ind == it2.m_ind)
    return mercator::DistanceOnEarth(it1.m_pt, it2.m_pt);

  return (mercator::DistanceOnEarth(it1.m_pt, m_poly.GetPoint(it1.m_ind + 1)) + m_segDistance[it2.m_ind - 1] -
          m_segDistance[it1.m_ind] + mercator::DistanceOnEarth(m_poly.GetPoint(it2.m_ind), it2.m_pt));
}

double FollowedPolyline::GetTotalDistanceMeters() const
{
  if (!IsValid())
  {
    ASSERT(IsValid(), ());
    return 0;
  }
  return m_segDistance.back();
}

double FollowedPolyline::GetDistanceFromStartMeters() const
{
  if (!IsValid() || !m_current.IsValid())
  {
    ASSERT(IsValid(), ());
    ASSERT(m_current.IsValid(), ());
    return 0;
  }

  return GetDistanceFromStartMeters(m_current);
}

double FollowedPolyline::GetDistanceFromStartMeters(Iter const & it) const
{
  ASSERT(it.IsValid(), ());
  return (it.m_ind > 0 ? m_segDistance[it.m_ind - 1] : 0.0) +
         mercator::DistanceOnEarth(it.m_pt, m_poly.GetPoint(it.m_ind));
}

Iter FollowedPolyline::GetIterAtDistance(double distM) const
{
  ASSERT(IsValid(), ());
  if (m_nextCheckpointIndex > 0 && m_nextCheckpointIndex <= m_segDistance.size())
    distM = std::min(distM, m_segDistance[m_nextCheckpointIndex - 1]);
  auto const it = std::lower_bound(m_segDistance.begin(), m_segDistance.end(), distM);
  size_t const i = std::min(static_cast<size_t>(std::distance(m_segDistance.begin(), it)), m_segDistance.size() - 1);
  double const beginM = i > 0 ? m_segDistance[i - 1] : 0.0;
  double const lengthM = m_segDistance[i] - beginM;
  double const part = lengthM > 0.0 ? math::Clamp((distM - beginM) / lengthM, 0.0, 1.0) : 0.0;
  auto const & p1 = m_poly.GetPoint(i);
  return Iter(p1 + (m_poly.GetPoint(i + 1) - p1) * part, i);
}

double FollowedPolyline::GetDistanceToEndMeters() const
{
  return GetTotalDistanceMeters() - GetDistanceFromStartMeters();
}

void FollowedPolyline::Swap(FollowedPolyline & rhs)
{
  m_poly.Swap(rhs.m_poly);
  m_segDistance.swap(rhs.m_segDistance);
  m_segProj.swap(rhs.m_segProj);
  std::swap(m_current, rhs.m_current);
  std::swap(m_nextCheckpointIndex, rhs.m_nextCheckpointIndex);
}

void FollowedPolyline::Update()
{
  size_t n = m_poly.GetSize();
  ASSERT_GREATER(n, 1, ());
  --n;

  m_segDistance.clear();
  m_segDistance.reserve(n);
  m_segProj.clear();
  m_segProj.reserve(n);

  double dist = 0.0;
  for (size_t i = 0; i < n; ++i)
  {
    m2::PointD const & p1 = m_poly.GetPoint(i);
    m2::PointD const & p2 = m_poly.GetPoint(i + 1);

    dist += mercator::DistanceOnEarth(p1, p2);

    m_segDistance.emplace_back(dist);
    m_segProj.emplace_back(p1, p2);
  }

  m_current = Iter(m_poly.Front(), 0);
}

bool FollowedPolyline::IsFakeSegment(size_t index) const
{
  return std::binary_search(m_fakeSegmentIndexes.begin(), m_fakeSegmentIndexes.end(), index);
}

template <class DistanceFn>
Iter FollowedPolyline::GetBestProjection(m2::RectD const & posRect, DistanceFn const & distFn) const
{
  CHECK_EQUAL(m_segProj.size() + 1, m_poly.GetSize(), ());
  // At first trying to find a projection to two closest route segments of route which is close
  // enough to |posRect| center. If |m_current| is right before intermediate point we can get |closestIter|
  // right after intermediate point (in next subroute).
  size_t const hoppingBorderIdx = std::min(m_segProj.size(), m_current.m_ind + 2);
  Iter const closestIter = GetClosestProjectionInInterval(posRect, distFn, m_current.m_ind, hoppingBorderIdx);
  if (closestIter.IsValid())
    return closestIter;

  // If a projection to the two closest route segments is not found tries to find projection to other route
  // segments of current subroute.
  return GetClosestProjectionInInterval(posRect, distFn, hoppingBorderIdx, m_nextCheckpointIndex);
}

Iter FollowedPolyline::GetBestMatchingProjection(m2::RectD const & posRect) const
{
  CHECK_EQUAL(m_segProj.size() + 1, m_poly.GetSize(), ());
  // At first trying to find a projection to two closest route segments of route which is close
  // enough to |posRect| center. If |m_current| is right before intermediate point we can get |iter|
  // right after intermediate point (in next subroute).
  size_t const hoppingBorderIdx = std::min(m_nextCheckpointIndex, std::min(m_segProj.size(), m_current.m_ind + 3));
  auto const iter = GetClosestMatchingProjectionInInterval(posRect, m_current.m_ind, hoppingBorderIdx);
  if (iter.IsValid())
    return iter;
  // If a projection to the 3 closest route segments is not found tries to find projection to other route
  // segments of current subroute.
  return GetClosestMatchingProjectionInInterval(posRect, hoppingBorderIdx, m_nextCheckpointIndex);
}

bool FollowedPolyline::UpdateMatchingProjection(m2::RectD const & posRect)
{
  ASSERT(m_current.IsValid(), ());
  ASSERT_LESS(m_current.m_ind, m_poly.GetSize() - 1, ());

  auto const iter = GetBestMatchingProjection(posRect);

  if (iter.IsValid())
  {
    m_current = iter;
    return true;
  }

  return false;
}

bool FollowedPolyline::StepBack(m2::RectD const & posRect, m2::PointD const & direction, size_t startIdx,
                                double maxBackM)
{
  if (!IsValid() || m_current.m_ind >= m_segProj.size() || startIdx > m_current.m_ind)
    return false;

  m2::PointD const pos = posRect.Center();
  auto const isSameWay = [&](size_t i)
  { return m2::DotProduct(m_poly.GetPoint(i + 1) - m_poly.GetPoint(i), direction) >= 0.0; };

  double const currentM = GetDistanceFromStartMeters();
  Iter back;
  double backM = 0.0;
  // The first place on the way back that fits, not the best of all: the route may pass here more than once.
  for (size_t i = m_current.m_ind + 1; i-- > startIdx;)
  {
    if (i < m_current.m_ind && currentM - m_segDistance[i] >= maxBackM)
      break;

    Iter const it(m_segProj[i].ClosestPointTo(pos), i);
    double const distM = mercator::DistanceOnEarth(it.m_pt, pos);
    bool const fits = posRect.IsPointInside(it.m_pt) && isSameWay(i);
    if (back.IsValid() && (!fits || distM > backM))
      break;
    if (fits)
    {
      back = it;
      backM = distM;
    }
  }
  if (!back.IsValid())
    return false;

  auto const ahead = GetBestMatchingProjection(posRect);
  if (ahead.IsValid() && isSameWay(ahead.m_ind) && mercator::DistanceOnEarth(ahead.m_pt, pos) <= backM)
    return false;

  m_current = back;
  return true;
}

Iter FollowedPolyline::FindNearCurrent(m2::RectD const & posRect, m2::PointD const & direction, double backM,
                                       double aheadM) const
{
  ASSERT(IsValid(), ());
  m2::PointD const pos = posRect.Center();
  // Up to 60 degrees off: a bend is drawn by a few points only.
  double const minCos = 0.5 * direction.Length();
  double const currentM = GetDistanceFromStartMeters();

  // The way back may lead along the same road: of places as near as each other it is the next one along the route.
  double constexpr kAlongWeight = 0.02;
  Iter best;
  double bestCost = std::numeric_limits<double>::max();
  auto const check = [&](size_t i)
  {
    auto const way = m_poly.GetPoint(i + 1) - m_poly.GetPoint(i);
    if (m2::DotProduct(way, direction) < minCos * way.Length())
      return;
    m2::PointD const pt = m_segProj[i].ClosestPointTo(pos);
    if (!posRect.IsPointInside(pt))
      return;
    Iter const it(pt, i);
    double const cost =
        mercator::DistanceOnEarth(pt, pos) + kAlongWeight * std::fabs(GetDistanceFromStartMeters(it) - currentM);
    if (cost < bestCost)
    {
      best = it;
      bestCost = cost;
    }
  };

  size_t const current = std::min(m_current.m_ind, m_segProj.size() - 1);
  size_t const end = std::min(m_segProj.size(), std::max(m_nextCheckpointIndex, current + 1));
  for (size_t i = current; i < end && (i == current || m_segDistance[i - 1] < currentM + aheadM); ++i)
    check(i);
  for (size_t i = current; i-- > 0 && m_segDistance[i] > currentM - backM;)
    check(i);
  return best;
}

Iter FollowedPolyline::UpdateProjection(m2::RectD const & posRect)
{
  ASSERT(m_current.IsValid(), ());
  ASSERT_LESS(m_current.m_ind, m_poly.GetSize() - 1, ());

  Iter res;
  m2::PointD const currPos = posRect.Center();
  res = GetBestProjection(posRect, [&](Iter const & it) { return mercator::DistanceOnEarth(it.m_pt, currPos); });

  if (res.IsValid())
    m_current = res;
  return res;
}

void FollowedPolyline::SetFakeSegmentIndexes(std::vector<size_t> && fakeSegmentIndexes)
{
  ASSERT(std::is_sorted(fakeSegmentIndexes.cbegin(), fakeSegmentIndexes.cend()), ());
  m_fakeSegmentIndexes = std::move(fakeSegmentIndexes);
}

double FollowedPolyline::GetDistFromCurPointToRoutePointMerc() const
{
  if (!m_current.IsValid())
    return 0.0;

  return m_poly.GetPoint(m_current.m_ind).Length(m_current.m_pt);
}

double FollowedPolyline::GetDistFromCurPointToRoutePointMeters() const
{
  if (!m_current.IsValid())
    return 0.0;

  return mercator::DistanceOnEarth(m_poly.GetPoint(m_current.m_ind), m_current.m_pt);
}

void FollowedPolyline::GetCurrentDirectionPoint(m2::PointD & pt, double toleranceM) const
{
  ASSERT(IsValid(), ());
  size_t currentIndex = std::min(m_current.m_ind + 1, m_poly.GetSize() - 1);
  m2::PointD point = m_poly.GetPoint(currentIndex);
  for (; currentIndex < m_poly.GetSize() - 1; point = m_poly.GetPoint(++currentIndex))
    if (mercator::DistanceOnEarth(point, m_current.m_pt) > toleranceM)
      break;

  pt = point;
}

Iter FollowedPolyline::GetClosestMatchingProjectionInInterval(m2::RectD const & posRect, size_t startIdx,
                                                              size_t endIdx) const
{
  CHECK_LESS_OR_EQUAL(endIdx, m_segProj.size(), ());
  CHECK_LESS_OR_EQUAL(startIdx, endIdx, ());

  Iter nearestIter;
  double minDist = std::numeric_limits<double>::max();

  m2::PointD const currPos = posRect.Center();

  for (size_t i = startIdx; i < endIdx; ++i)
  {
    m2::PointD const pt = m_segProj[i].ClosestPointTo(currPos);

    if (!posRect.IsPointInside(pt))
      continue;

    double const dp = mercator::DistanceOnEarth(pt, currPos);
    if (dp >= minDist)
      continue;

    nearestIter = Iter(pt, i);
    minDist = dp;
  }

  return nearestIter;
}
}  //  namespace routing

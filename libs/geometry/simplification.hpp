#pragma once

#include "geometry/parametrized_segment.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <algorithm>
#include <cstdint>
#include <iterator>
#include <utility>
#include <vector>

// Polyline simplification algorithms.

namespace simpl
{
///@name This functions take input range NOT like STL does: [first, last].
//@{
template <typename DistanceFn, typename Iter>
std::pair<double, Iter> MaxDistance(Iter first, Iter last, DistanceFn & distFn)
{
  std::pair<double, Iter> res(0.0, last);

  for (Iter i = first + 1; i != last; ++i)
  {
    double const d = distFn(*first, *last, *i);
    if (res.first < d)
    {
      res.first = d;
      res.second = i;
    }
  }

  return res;
}

// Iterative SimplifyDP implementation using explicit stack to avoid stack overflow on large polylines.
template <typename DistanceFn, typename Iter, typename Out>
void SimplifyDP(Iter first, Iter last, double epsilon, DistanceFn & distFn, Out & out)
{
  std::vector<std::pair<Iter, Iter>> stack;
  stack.emplace_back(first, last);

  while (!stack.empty())
  {
    auto const [f, l] = stack.back();
    stack.pop_back();

    if (f != l)
    {
      auto const maxDist = MaxDistance(f, l, distFn);
      if (maxDist.first >= epsilon)
      {
        // Push right first (LIFO) so left is processed first.
        stack.emplace_back(maxDist.second, l);
        stack.emplace_back(f, maxDist.second);
        continue;
      }
    }
    out(*l);
  }
}
//@}

struct SimplifyOptimalRes
{
  SimplifyOptimalRes() = default;
  SimplifyOptimalRes(int32_t nextPoint, uint32_t pointCount) : m_NextPoint(nextPoint), m_PointCount(pointCount) {}

  int32_t m_NextPoint = -1;
  uint32_t m_PointCount = -1U;
};
}  // namespace simpl

// Douglas-Peucker algorithm for STL-like range [beg, end).
// Iteratively includes the point with max distance from the current simplification.
// Average O(n log n), worst case O(n^2).
template <typename DistanceFn, typename Iter, typename Out>
void SimplifyDP(Iter beg, Iter end, double epsilon, DistanceFn distFn, Out out)
{
  if (beg != end)
  {
    out(*beg);
    simpl::SimplifyDP(beg, end - 1, epsilon, distFn, out);
  }
}

namespace simpl
{
// Checks if all points between the ends of a segment are closer to it than epsilon: the same answer as
// MaxDistance(first, last).first < epsilon, but without looking at every point of a long line.
template <typename DistanceFn, typename Iter>
class SegmentChecker
{
public:
  SegmentChecker(Iter beg, int32_t n, double epsilon, DistanceFn & distFn)
    : m_beg(beg)
    , m_epsilon(epsilon)
    , m_boxEpsilon(epsilon * (1 - 1.0E-6))
    , m_distFn(distFn)
  {
    for (int32_t size = kFactor; size <= n; size *= kFactor)
    {
      std::vector<m2::RectD> boxes(n / size);
      for (int32_t i = 0; i < static_cast<int32_t>(boxes.size()); ++i)
        for (int32_t j = i * kFactor; j < (i + 1) * kFactor; ++j)
          if (m_boxes.empty())
            boxes[i].Add(Get(j));
          else
            boxes[i].Add(m_boxes.back()[j]);
      m_boxes.push_back(std::move(boxes));
    }
  }

  bool operator()(int32_t first, int32_t last)
  {
    if (m_epsilon <= 0.0)
      return false;

    m2::PointD const a = Get(first);
    m2::PointD const b = Get(last);
    // Neighbour segments often have the same far point.
    if (first < m_far && m_far < last && m_distFn(a, b, Get(m_far)) >= m_epsilon)
      return false;

    for (int32_t i = first + 1; i < last;)
    {
      if (int32_t const count = GetCloseBlock(a, b, i, last); count > 0)
      {
        i += count;
        continue;
      }
      if (m_distFn(a, b, Get(i)) >= m_epsilon)
      {
        m_far = i;
        return false;
      }
      ++i;
    }
    return true;
  }

private:
  m2::PointD Get(int32_t i) const { return m2::PointD(*(m_beg + i)); }

  // Returns the size of the biggest block of points that starts at i and is close to the segment, or 0.
  // The distance to a segment is a convex function, so its maximum over a box is in one of the corners.
  int32_t GetCloseBlock(m2::PointD const & a, m2::PointD const & b, int32_t i, int32_t last)
  {
    int32_t res = 0;
    int32_t size = kFactor;
    for (auto const & boxes : m_boxes)
    {
      if (i % size != 0 || i + size > last)
        break;
      auto const & box = boxes[i / size];
      for (auto const & corner : {box.LeftBottom(), box.LeftTop(), box.RightTop(), box.RightBottom()})
        if (m_distFn(a, b, corner) >= m_boxEpsilon)
          return res;
      res = size;
      size *= kFactor;
    }
    return res;
  }

  static int32_t constexpr kFactor = 16;

  Iter m_beg;
  double m_epsilon;
  double m_boxEpsilon;  // Leaves a gap for rounding errors.
  DistanceFn & m_distFn;
  // Bounding boxes of 16, 256, ... points.
  std::vector<std::vector<m2::RectD>> m_boxes;
  int32_t m_far = 0;
};
}  // namespace simpl

// Dynamic programming near-optimal simplification.
// Uses O(n) additional memory.
// Worst case O(n^3) performance, but usually much better, see SegmentChecker and nextBetter.
// maxFalseLookAhead limits the number of points to try, that produce error > epsilon.
// Essentially, it's a trade-off between optimality and performance.
// Values around 20 - 200 are reasonable.
template <typename DistanceFn, typename Iter, typename Out>
void SimplifyNearOptimal(int maxFalseLookAhead, Iter beg, Iter end, double epsilon, DistanceFn distFn, Out out)
{
  int32_t const n = static_cast<int32_t>(end - beg);
  if (n <= 2)
  {
    for (Iter it = beg; it != end; ++it)
      out(*it);
    return;
  }

  simpl::SegmentChecker<DistanceFn, Iter> isClose(beg, n, epsilon, distFn);
  std::vector<simpl::SimplifyOptimalRes> F(n);
  F[n - 1] = simpl::SimplifyOptimalRes(n, 1);
  // The next point with a smaller m_PointCount. Points in between can't give a better result.
  std::vector<int32_t> nextBetter(n, n);
  for (int32_t i = n - 2; i >= 0; --i)
  {
    for (int32_t falseCount = 0, j = i + 1; j < n && falseCount < maxFalseLookAhead;)
    {
      uint32_t const newPointCount = F[j].m_PointCount + 1;
      if (newPointCount < F[i].m_PointCount)
      {
        if (!isClose(i, j))
        {
          ++falseCount;
          ++j;
          continue;
        }
        F[i].m_NextPoint = j;
        F[i].m_PointCount = newPointCount;
      }
      j = nextBetter[j];
    }

    int32_t next = i + 1;
    while (next < n && F[next].m_PointCount >= F[i].m_PointCount)
      next = nextBetter[next];
    nextBetter[i] = next;
  }

  for (int32_t i = 0; i < n; i = F[i].m_NextPoint)
    out(*(beg + i));
}

// Additional points filter to use in simplification.
// SimplifyDP can produce points that define degenerate triangle.
template <typename DistanceFn, typename Point>
class AccumulateSkipSmallTrg
{
public:
  AccumulateSkipSmallTrg(DistanceFn & distFn, std::vector<Point> & vec, double eps)
    : m_distFn(distFn)
    , m_vec(vec)
    , m_eps(eps)
  {}

  void operator()(Point const & p) const
  {
    // remove points while they make linear triangle with p
    size_t count;
    while ((count = m_vec.size()) >= 2)
      if (m_distFn(m_vec[count - 2], p, m_vec[count - 1]) < m_eps)
        m_vec.pop_back();
      else
        break;

    m_vec.push_back(p);
  }

private:
  DistanceFn & m_distFn;
  std::vector<Point> & m_vec;
  double m_eps;
};

template <class IterT, class PointT>
void SimplifyDefault(IterT beg, IterT end, double squareEps, std::vector<PointT> & out)
{
  m2::SquaredDistanceFromSegmentToPoint distFn;
  SimplifyNearOptimal(20 /* maxFalseLookAhead */, beg, end, squareEps, distFn,
                      AccumulateSkipSmallTrg(distFn, out, squareEps));
}

#include "map/hazard_tap.hpp"

#include "map/hazard_mark.hpp"

namespace hazard_tap
{
bool DoCamerasTakeTaps(State const & state)
{
  return state.m_hasCameraCards && !state.m_isNavigating && !state.m_isRuler && !state.m_isMyPositionTapped;
}

CameraFinder::CameraFinder(m2::PointD const & tap, m2::AnyRectD const & touchRect, m2::AnyRectD const & tileRect,
                           std::optional<m2::PointD> const & tappedPlace)
  : m_tap(tap)
  , m_rect(tappedPlace ? tileRect : touchRect)
{
  if (tappedPlace)
    m_bestSquaredDist = tap.SquaredLength(*tappedPlace);
}

void CameraFinder::operator()(HazardMark const & mark)
{
  if (mark.IsDriversOwn() || !HazardMark::IsCamera(mark.GetHazardType()) || !m_rect.IsPointInside(mark.GetPivot()))
    return;
  double const d = m_tap.SquaredLength(mark.GetPivot());
  // A camera at the very point of a place is the one on top. Of several cameras at one point the last
  // one wins: marks come newest first, so it is the first the app sent, and the warning also prefers the first.
  if (d <= m_bestSquaredDist)
  {
    m_best = &mark;
    m_bestSquaredDist = d;
  }
}
}  // namespace hazard_tap

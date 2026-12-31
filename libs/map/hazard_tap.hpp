#pragma once

#include "geometry/any_rect2d.hpp"
#include "geometry/point2d.hpp"

#include <limits>
#include <optional>

class HazardMark;

/// Which camera mark, if any, a tap on the map opens the card of. The driver's own marks are not
/// looked at here: Framework::FindDriversHazardMark finds them, before this and in any state.
namespace hazard_tap
{
/// Half the width of the camera sign drawn on the map, dp (see HazardMark).
double constexpr kCameraTileHalfSize = 17.0;

struct State
{
  /// Set by a UI that has a card for cameras (the phone). Without it their marks take no taps.
  bool m_hasCameraCards = false;
  /// Turn-by-turn navigation: a card would cover the speed and the navigation bar.
  bool m_isNavigating = false;
  /// Every tap adds a point to the ruler.
  bool m_isRuler = false;
  bool m_isMyPositionTapped = false;
};

bool DoCamerasTakeTaps(State const & state);

/// Feed it the hazard marks; it keeps the camera nearest to the tap.
///
/// With no place under the finger a camera anywhere in the touch rect counts. With one, the place
/// keeps the tap unless the finger is on the camera's own tile, which is drawn above the place, and
/// no farther from the camera than from the place.
class CameraFinder
{
public:
  CameraFinder(m2::PointD const & tap, m2::AnyRectD const & touchRect, m2::AnyRectD const & tileRect,
               std::optional<m2::PointD> const & tappedPlace);

  void operator()(HazardMark const & mark);
  HazardMark const * GetBest() const { return m_best; }

private:
  m2::PointD const m_tap;
  m2::AnyRectD const m_rect;
  double m_bestSquaredDist = std::numeric_limits<double>::max();
  HazardMark const * m_best = nullptr;
};
}  // namespace hazard_tap

#pragma once

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"

// Moroccan roads have their own radar signs. Rough borders are enough to choose a picture: Ceuta, Melilla and the
// Canary Islands are Spain. The same borders are in HazardSigns.kt for the cards.
inline bool IsMoroccanRoad(m2::PointD const & point)
{
  auto const ll = mercator::ToLatLon(point);
  if (ll.m_lat < 20.7 || ll.m_lat > 35.93 || ll.m_lon < -17.2 || ll.m_lon > (ll.m_lat > 33.0 ? -1.7 : -1.0))
    return false;
  bool const isCeuta = ll.m_lat > 35.86 && ll.m_lon > -5.39 && ll.m_lon < -5.27;
  bool const isMelilla = ll.m_lat > 35.26 && ll.m_lat < 35.33 && ll.m_lon > -2.98 && ll.m_lon < -2.92;
  bool const isCanaries = ll.m_lat > 27.55 && ll.m_lon < -13.35;
  return !isCeuta && !isMelilla && !isCanaries;
}

inline char const * RadarSignName(bool isMoroccan)
{
  return isMoroccan ? "scar-sign-radar_ma" : "scar-sign-radar_es";
}

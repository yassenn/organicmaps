#pragma once

#include "routing/routing_callbacks.hpp"

#include "base/assert.hpp"

#include <cstdint>
#include <string>

namespace routing
{
/// What a route is optimized for: the variants offered while planning. A rebuild keeps the style of the route
/// the user follows.
enum class RouteStyle : uint8_t
{
  Main,           // The fastest one, the default.
  Alternative,    // The shorter one, or the one with less walking for transit.
  FuelEfficient,  // Car only, as well as the ones below.
  Fun,
  Relaxing,
  Count
};

inline std::string DebugPrint(RouteStyle style)
{
  switch (style)
  {
  case RouteStyle::Main: return "Main";
  case RouteStyle::Alternative: return "Alternative";
  case RouteStyle::FuelEfficient: return "FuelEfficient";
  case RouteStyle::Fun: return "Fun";
  case RouteStyle::Relaxing: return "Relaxing";
  case RouteStyle::Count: return "Count";
  }
  UNREACHABLE();
}

/// Calls |calculate(style)| and, if there is no route of |style|, once more for the main one.
template <class Fn>
RouterResultCode CalculateOrFallBackToMain(RouteStyle style, Fn && calculate)
{
  auto const code = calculate(style);
  bool const notFound =
      code == RouterResultCode::RouteNotFound || code == RouterResultCode::RouteNotFoundRedressRouteError;
  return notFound && style != RouteStyle::Main ? calculate(RouteStyle::Main) : code;
}
}  // namespace routing

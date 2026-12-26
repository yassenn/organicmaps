#pragma once

namespace routing
{
/// The fuel-efficient, fun and relaxing routes are only offered next to the main one, but the user sees
/// nothing until the whole request is done. Each costs about one more full search, so another one is started
/// only when the request is expected to stay within this time.
double constexpr kExtraRoutesBudgetSec = 6.0;

/// \param elapsedSec time spent on the request so far.
/// \param mainSearchSec time the main route took, the estimate for one more search.
inline bool HasTimeForExtraRoute(double elapsedSec, double mainSearchSec)
{
  return elapsedSec + mainSearchSec <= kExtraRoutesBudgetSec;
}
}  // namespace routing

#pragma once

#include <cstddef>
#include <functional>
#include <string>

namespace route_roads
{
/// Road numbers of |count| consecutive route segments, runs of equal neighbours joined:
/// "<segments>\t<refs>\n" per run. |refOf(i)| is the ref of segment i, empty when the road has none.
/// Tabs and line feeds inside a ref become spaces.
std::string EncodeRefs(size_t count, std::function<std::string const &(size_t)> const & refOf);
}  // namespace route_roads

#pragma once

#include "routing/base/routing_result.hpp"
#include "routing/route_weight.hpp"
#include "routing/segment.hpp"
#include "routing/world_graph.hpp"

#include <map>
#include <set>
#include <tuple>
#include <utility>

namespace routing
{
/// Remembers the calculated legs of a long route, and the ones that cannot be found.
class LegsCache
{
public:
  using Result = RoutingResult<Segment, RouteWeight>;

  /// \returns the leg, whatever mode it was found in, or nullptr.
  Result const * Find(Segment const & from, Segment const & to) const
  {
    auto const it = m_found.find({from, to});
    return it == m_found.end() ? nullptr : &it->second;
  }

  /// \returns true if there is no sense in looking for the leg in |mode|.
  bool IsFailed(Segment const & from, Segment const & to, WorldGraphMode mode) const
  {
    return Find(from, to) == nullptr && m_failed.count({from, to, mode}) != 0;
  }

  /// The result stays where it is as long as the cache lives.
  Result const * Add(Segment const & from, Segment const & to, Result && result)
  {
    return &m_found.insert_or_assign({from, to}, std::move(result)).first->second;
  }

  void AddFailed(Segment const & from, Segment const & to, WorldGraphMode mode) { m_failed.emplace(from, to, mode); }

private:
  std::map<std::pair<Segment, Segment>, Result> m_found;
  std::set<std::tuple<Segment, Segment, WorldGraphMode>> m_failed;
};
}  // namespace routing

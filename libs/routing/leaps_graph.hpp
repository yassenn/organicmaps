#pragma once

#include "routing/base/astar_graph.hpp"
#include "routing/base/astar_vertex_data.hpp"
#include "routing/mwm_hierarchy_handler.hpp"
#include "routing/route_weight.hpp"
#include "routing/segment.hpp"

#include "geometry/latlon.hpp"

#include <map>
#include <utility>
#include <vector>

namespace routing
{
class IndexGraphStarter;
class WorldGraph;

class LeapsGraph : public AStarGraph<Segment, SegmentEdge, RouteWeight>
{
public:
  /// Extra weights of legs between mwm borders, the start and the finish, by the first and the last segment.
  using LegPenalties = std::map<std::pair<Segment, Segment>, RouteWeight>;

  /// The precomputed weights of the legs know nothing about truck limits: |legPenalties| are what was found on them.
  LeapsGraph(IndexGraphStarter & starter, MwmHierarchyHandler && hierarchyHandler, LegPenalties legPenalties = {});

  // AStarGraph overrides:
  // @{
  void GetOutgoingEdgesList(astar::VertexData<Vertex, Weight> const & vertexData, EdgeListT & edges) override;
  void GetIngoingEdgesList(astar::VertexData<Vertex, Weight> const & vertexData, EdgeListT & edges) override;
  RouteWeight HeuristicCostEstimate(Segment const & from, Segment const & to) override;
  RouteWeight GetAStarWeightEpsilon() override;
  // @}

  Segment const & GetStartSegment() const { return m_startSegment; }
  Segment const & GetFinishSegment() const { return m_finishSegment; }
  ms::LatLon const & GetPoint(Segment const & segment, bool front) const;

  /// \returns by how many seconds a found leg between two mwm borders is longer than its precomputed weight |expected|.
  /// The limits of the last segment do not count: they are the border's, see GetEdgesList().
  static double CalcLegDetour(WorldGraph & graph, std::vector<Segment> const & path, RouteWeight const & weight,
                              RouteWeight const & expected);

  RouteWeight CalcMiddleCrossMwmWeight(std::vector<Segment> const & path);

private:
  void GetEdgesList(Segment const & segment, bool isOutgoing, EdgeListT & edges);

  RouteWeight GetLegPenalty(Segment const & from, Segment const & to) const;
  void GetEdgesListFromStart(EdgeListT & edges) const;
  void GetEdgesListToFinish(EdgeListT & edges) const;

private:
  ms::LatLon m_startPoint;
  ms::LatLon m_finishPoint;

  Segment m_startSegment;
  Segment m_finishSegment;

  IndexGraphStarter & m_starter;

  MwmHierarchyHandler m_hierarchyHandler;

  LegPenalties const m_legPenalties;
};
}  // namespace routing

#pragma once

#include "drape_frontend/tile_utils.hpp"

#include "geometry/screenbase.hpp"

#include <mutex>

namespace df
{
class RequestedTiles
{
public:
  RequestedTiles() = default;
  void Set(ScreenBase const & screen, bool have3dBuildings, bool forceRequest, bool forceUserMarksRequest,
           TTilesCollection && tiles);
  /// @param droppedTiles The tiles that were not requested at some moment since the previous call: what the
  /// renderer had of them is gone, so they are to be read again if they are requested now. The reader does not see
  /// every request, the latest one replaces those it had no time for.
  TTilesCollection GetTiles(TTilesCollection & droppedTiles);
  void GetParams(ScreenBase & screen, bool & have3dBuildings, bool & forceRequest, bool & forceUserMarksRequest);

private:
  TTilesCollection m_tiles;
  TTilesCollection m_lastTiles;
  TTilesCollection m_droppedTiles;
  ScreenBase m_screen;
  bool m_have3dBuildings = false;
  bool m_forceRequest = false;
  bool m_forceUserMarksRequest = false;
  std::mutex m_mutex;
};
}  // namespace df

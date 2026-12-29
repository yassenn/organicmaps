#include "drape_frontend/requested_tiles.hpp"

namespace df
{
void RequestedTiles::Set(ScreenBase const & screen, bool have3dBuildings, bool forceRequest, bool forceUserMarksRequest,
                         TTilesCollection && tiles)
{
  std::lock_guard<std::mutex> lock(m_mutex);
  for (auto const & tile : m_lastTiles)
    if (tiles.find(tile) == tiles.end())
      m_droppedTiles.insert(tile);
  m_lastTiles = tiles;
  m_tiles = std::move(tiles);
  m_screen = screen;
  m_have3dBuildings = have3dBuildings;
  m_forceRequest = forceRequest;
  m_forceUserMarksRequest = forceUserMarksRequest;
}

TTilesCollection RequestedTiles::GetTiles(TTilesCollection & droppedTiles)
{
  TTilesCollection tiles;
  droppedTiles.clear();
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_tiles.swap(tiles);
    // An empty answer is not a request, see the caller: what was dropped waits for the next one.
    if (!tiles.empty())
      m_droppedTiles.swap(droppedTiles);
  }
  return tiles;
}

void RequestedTiles::GetParams(ScreenBase & screen, bool & have3dBuildings, bool & forceRequest,
                               bool & forceUserMarksRequest)
{
  std::lock_guard<std::mutex> lock(m_mutex);
  screen = m_screen;
  have3dBuildings = m_have3dBuildings;
  forceRequest = m_forceRequest;
  forceUserMarksRequest = m_forceUserMarksRequest;
}

}  // namespace df

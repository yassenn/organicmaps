#pragma once

#include "platform/platform.hpp"

#include "coding/reader.hpp"

#include "geometry/point2d.hpp"

#include "base/logging.hpp"

#include <cstddef>
#include <cstdint>
#include <list>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <unordered_map>
#include <utility>

namespace df
{
/// A file of data in tiles of one zoom level of the Web Mercator tiling, each compressed on its own. The scripts in
/// tools/python/buildings describe the layout. Thread safe.
class CellsFile
{
public:
  /// The coordinates in a cell are in these units from its top left corner, y goes down.
  static double constexpr kUnitsInCell = 4096.0;

  /// @param magic Four letters. @return nullptr when it is not such a file.
  static std::unique_ptr<CellsFile> Open(std::unique_ptr<Reader> reader, char const * magic);

  /// @return the data of the cell, nothing for a cell that is not in the file.
  std::optional<std::string> Read(uint32_t x, uint32_t y) const;

  bool Has(uint32_t x, uint32_t y) const { return m_cells.contains(MakeKey(x, y)); }
  /// In mercator.
  double GetCellSize() const { return m_cellSize; }
  double GetUnit() const { return m_cellSize / kUnitsInCell; }
  uint32_t GetCellsInRow() const { return m_cellsInRow; }
  /// The top left one.
  m2::PointD GetCorner(uint32_t x, uint32_t y) const;

  static uint64_t MakeKey(uint32_t x, uint32_t y) { return (static_cast<uint64_t>(y) << 32) | x; }

private:
  struct CellEntry
  {
    uint32_t m_offset = 0;
    uint32_t m_size = 0;
  };

  CellsFile() = default;

  std::unique_ptr<Reader> m_reader;
  double m_cellSize = 0.0;
  uint32_t m_cellsInRow = 0;
  std::unordered_map<uint64_t, CellEntry> m_cells;
  // The readers of files have a cache of pages without a lock.
  mutable std::mutex m_readMutex;
};

/// The last used cells, decoded. Thread safe.
template <typename Cell>
class CellsCache
{
public:
  using CellPtr = std::shared_ptr<Cell const>;

  template <typename Decode>
  CellPtr Get(uint64_t key, Decode && decode)
  {
    {
      std::lock_guard<std::mutex> lock(m_mutex);
      for (auto it = m_cells.begin(); it != m_cells.end(); ++it)
      {
        if (it->first != key)
          continue;
        m_cells.splice(m_cells.begin(), m_cells, it);
        return it->second;
      }
    }

    // The other threads do not wait for it. Two of them may decode the same cell, which is rare and harmless.
    CellPtr cell = decode();
    std::lock_guard<std::mutex> lock(m_mutex);
    m_cells.emplace_front(key, cell);
    if (m_cells.size() > kMaxCells)
      m_cells.pop_back();
    return cell;
  }

private:
  // The cells are about a kilometre wide: those of a view from close, some hundred KB each in the middle of a city.
  static size_t constexpr kMaxCells = 24;

  std::mutex m_mutex;
  // The last used first.
  std::list<std::pair<uint64_t, CellPtr>> m_cells;
};

/// @return the pack from the writable folder or from the resources, nullptr without it.
template <typename Pack>
std::unique_ptr<Pack> OpenPackOfApp()
{
  try
  {
    auto res = Pack::Open(GetPlatform().GetReader(Pack::kFileName));
    if (res == nullptr)
      LOG(LWARNING, ("The file of buildings is broken:", Pack::kFileName));
    return res;
  }
  catch (RootException const &)
  {
    LOG(LINFO, ("No file of buildings:", Pack::kFileName));
    return nullptr;
  }
}
}  // namespace df

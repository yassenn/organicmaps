#include "drape_frontend/buildings/cells_file.hpp"

#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"

#include <cstring>
#include <iterator>
#include <vector>

namespace df
{
namespace
{
uint32_t constexpr kCellsVersion = 1;
uint32_t constexpr kMaxCellsZoom = 20;
uint32_t constexpr kCellsHeaderSize = 16;
uint32_t constexpr kCellEntrySize = 16;
}  // namespace

// static
std::unique_ptr<CellsFile> CellsFile::Open(std::unique_ptr<Reader> reader, char const * magic)
{
  if (reader == nullptr || reader->Size() < kCellsHeaderSize)
    return nullptr;

  char letters[4];
  reader->Read(0, letters, sizeof(letters));
  uint32_t header[3];  // Version, zoom, number of cells.
  reader->Read(sizeof(letters), header, sizeof(header));
  if (memcmp(letters, magic, sizeof(letters)) != 0 || header[0] != kCellsVersion || header[1] > kMaxCellsZoom ||
      kCellsHeaderSize + static_cast<uint64_t>(header[2]) * kCellEntrySize > reader->Size())
  {
    return nullptr;
  }

  std::unique_ptr<CellsFile> file(new CellsFile());
  file->m_cellsInRow = 1u << header[1];
  file->m_cellSize = mercator::Bounds::kRangeX / file->m_cellsInRow;

  std::vector<uint32_t> index(static_cast<size_t>(header[2]) * 4);
  if (!index.empty())
    reader->Read(kCellsHeaderSize, index.data(), index.size() * sizeof(uint32_t));
  file->m_cells.reserve(header[2]);
  for (size_t i = 0; i < index.size(); i += 4)
    file->m_cells.emplace(MakeKey(index[i], index[i + 1]), CellEntry{index[i + 2], index[i + 3]});
  file->m_reader = std::move(reader);
  return file;
}

std::optional<std::string> CellsFile::Read(uint32_t x, uint32_t y) const
{
  auto const it = m_cells.find(MakeKey(x, y));
  if (it == m_cells.end())
    return {};

  std::string packed(it->second.m_size, '\0');
  {
    std::lock_guard<std::mutex> lock(m_readMutex);
    m_reader->Read(it->second.m_offset, packed.data(), packed.size());
  }
  std::string bytes;
  coding::ZLib::Inflate const inflate(coding::ZLib::Inflate::Format::ZLib);
  // The file comes with the app, see the error handling policy: a broken one may crash.
  CHECK(inflate(packed.data(), packed.size(), std::back_inserter(bytes)), ("Broken cell of buildings"));
  return bytes;
}

m2::PointD CellsFile::GetCorner(uint32_t x, uint32_t y) const
{
  return {mercator::Bounds::kMinX + x * m_cellSize, mercator::Bounds::kMaxY - y * m_cellSize};
}
}  // namespace df

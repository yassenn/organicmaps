#include "drape_frontend/buildings/heights_pack.hpp"

#include "coding/byte_stream.hpp"
#include "coding/varint.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace df
{
std::string const HeightsPack::kFileName = "building_heights.sctr";

// static
std::unique_ptr<HeightsPack> HeightsPack::Open(std::unique_ptr<Reader> reader)
{
  auto file = CellsFile::Open(std::move(reader), "SCBH");
  if (file == nullptr)
    return nullptr;
  auto pack = std::make_unique<HeightsPack>();
  pack->m_file = std::move(file);
  return pack;
}

// static
HeightsPack * HeightsPack::GetDefault()
{
  static auto const pack = OpenPackOfApp<HeightsPack>();
  return pack.get();
}

std::optional<int> HeightsPack::GetStoreys(m2::RectD const & box)
{
  // The outlines that the heights were estimated for are other ones. The same building has its centre near ours. A big
  // one may be several there: those in its middle, because its corners may be the buildings next to it.
  // Otherwise ours is a part of a bigger one there: the smallest that it is in.
  double constexpr kMinDistanceM = 6.0;
  m2::PointD const center = box.Center();
  double const minDistance =
      mercator::MetersToMercator(kMinDistanceM) / std::cos(math::DegToRad(mercator::YToLat(center.y)));
  double const unit = m_file->GetUnit();
  // In units from the top left corner of the world.
  double const x = (center.x - mercator::Bounds::kMinX) / unit;
  double const y = (mercator::Bounds::kMaxY - center.y) / unit;
  double const dx = std::max(box.SizeX() / 4.0, minDistance) / unit;
  double const dy = std::max(box.SizeY() / 4.0, minDistance) / unit;

  // Boxes in the file are not bigger.
  double constexpr kMaxHalfSize = CellsFile::kUnitsInCell / 16.0;
  double const searchX = std::max(dx, kMaxHalfSize), searchY = std::max(dy, kMaxHalfSize);

  int constexpr kUnitsInSquare = static_cast<int>(CellsFile::kUnitsInCell) / kSquaresInRow;
  double const lastSquare = static_cast<double>(m_file->GetCellsInRow()) * kSquaresInRow - 1.0;
  auto const toSquare = [&](double distance)
  { return static_cast<uint32_t>(math::Clamp(std::floor(distance / kUnitsInSquare), 0.0, lastSquare)); };

  int sum = 0;
  int count = 0;
  int storeysAround = 0;
  int minArea = std::numeric_limits<int>::max();
  uint32_t const minX = toSquare(x - searchX), maxX = toSquare(x + searchX);
  uint32_t const minY = toSquare(y - searchY), maxY = toSquare(y + searchY);
  for (uint32_t cellY = minY / kSquaresInRow; cellY <= maxY / kSquaresInRow; ++cellY)
  {
    for (uint32_t cellX = minX / kSquaresInRow; cellX <= maxX / kSquaresInRow; ++cellX)
    {
      if (!m_file->Has(cellX, cellY))
        continue;
      auto const cell = m_cache.Get(CellsFile::MakeKey(cellX, cellY),
                                    [&] { return std::make_shared<Cell const>(Decode(*m_file->Read(cellX, cellY))); });

      uint32_t const firstX = cellX * kSquaresInRow, firstY = cellY * kSquaresInRow;
      double const left = x - cellX * CellsFile::kUnitsInCell;
      double const top = y - cellY * CellsFile::kUnitsInCell;
      uint32_t const toX = std::min(maxX - firstX, kSquaresInRow - 1u);
      uint32_t const toY = std::min(maxY - firstY, kSquaresInRow - 1u);
      for (uint32_t row = std::max(minY, firstY) - firstY; row <= toY; ++row)
      {
        uint32_t const begin = cell->m_squares[row * kSquaresInRow + std::max(minX, firstX) - firstX];
        uint32_t const end = cell->m_squares[row * kSquaresInRow + toX + 1];
        for (uint32_t i = begin; i < end; ++i)
        {
          auto const & building = cell->m_buildings[i];
          double const fromX = std::fabs(building.m_x - left), fromY = std::fabs(building.m_y - top);
          if (fromX <= dx && fromY <= dy)
          {
            sum += building.m_storeys;
            ++count;
          }
          int const area = building.m_halfX * building.m_halfY;
          if (fromX <= building.m_halfX && fromY <= building.m_halfY && area < minArea)
          {
            minArea = area;
            storeysAround = building.m_storeys;
          }
        }
      }
    }
  }
  if (count > 0)
    return static_cast<int>(std::lround(static_cast<double>(sum) / count));
  if (storeysAround > 0)
    return storeysAround;
  return {};
}

HeightsPack::Cell HeightsPack::Decode(std::string const & bytes) const
{
  uint32_t constexpr kUnitsInSquare = static_cast<uint32_t>(CellsFile::kUnitsInCell) / kSquaresInRow;
  Cell cell;
  ArrayByteSource source(bytes.data());
  for (uint32_t square = 0; square + 1 < cell.m_squares.size(); ++square)
  {
    auto const count = ReadVarUint<uint32_t>(source);
    for (uint32_t i = 0; i < count; ++i)
    {
      Building building;
      building.m_x = static_cast<uint16_t>(square % kSquaresInRow * kUnitsInSquare + source.ReadByte());
      building.m_y = static_cast<uint16_t>(square / kSquaresInRow * kUnitsInSquare + source.ReadByte());
      building.m_halfX = source.ReadByte() * 2;
      building.m_halfY = source.ReadByte() * 2;
      building.m_storeys = source.ReadByte();
      cell.m_buildings.push_back(building);
    }
    cell.m_squares[square + 1] = static_cast<uint32_t>(cell.m_buildings.size());
  }
  ASSERT(source.PtrUint8() == reinterpret_cast<uint8_t const *>(bytes.data()) + bytes.size(), ());
  return cell;
}
}  // namespace df

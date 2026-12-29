#pragma once

#include "geometry/height_field.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <vector>

namespace df
{
/// A tunnel or a bridge: a line that keeps its own heights instead of following the ground.
struct TerrainStructure
{
  std::vector<m2::PointD> m_points;  // Mercator.
  std::vector<float> m_heights;  // Metres above the sea at every point.
};

/// A square of ground heights in the mercator axes: what the shaders lift the map with (shaders_lib.glsl,
/// terrainZ), and the same heights for the code. Immutable, so it is shared between threads.
///
/// A texel is 32 bits, in the bytes of RGBA from the lowest: 14 bits of the height of the ground, 14 bits of the
/// height of the tunnel or the bridge at it, 4 bits of the direction of this structure (0 for none). A height is
/// in kMetresInUnit over kMinHeight.
class TerrainPatch : public m2::HeightField
{
public:
  static uint32_t constexpr kSide = 512;
  static double constexpr kMetresInUnit = 0.5;
  static double constexpr kMinHeight = -500.0;
  static uint32_t constexpr kHeightBits = 14;
  /// Directions of a half turn: a structure is the same both ways.
  static uint32_t constexpr kDirections = 15;
  /// What goes within this many directions of a structure, goes along it: 30 degrees.
  static double constexpr kDirectionTolerance = 2.5;

  /// @param origin The corner with the least mercator coordinates.
  /// @param heights kSide x kSide metres above the sea, as TerrainPack::Sample() gives them.
  TerrainPatch(m2::PointD const & origin, double texelSize, std::vector<float> const & heights,
               std::vector<TerrainStructure> const & structures);

  // m2::HeightField overrides:
  double GetHeight(m2::PointD const & pt, double direction) const override;

  m2::PointD const & GetOrigin() const { return m_origin; }
  double GetTexelSize() const { return m_texelSize; }
  m2::RectD GetRect() const;
  bool HasStructures() const { return m_hasStructures; }

  /// kSide x kSide texels, row by row from the origin.
  std::vector<uint32_t> const & GetTexels() const { return m_texels; }
  /// kSide x kSide bytes of the shading of the relief: kFlatShade on flat ground, less in the shadow.
  std::vector<uint8_t> const & GetShade() const { return m_shade; }
  static uint8_t constexpr kFlatShade = 180;

  /// @return [0, kDirections) for radians in the mercator axes.
  static double ToDirection(double radians);

private:
  static uint32_t ToUnits(double metres);
  double GetTexelHeight(uint32_t x, uint32_t y, double direction) const;
  void Rasterize(TerrainStructure const & structure, std::vector<float> & distances);
  void BuildShade(std::vector<float> const & heights);

  m2::PointD m_origin;
  double m_texelSize;
  std::vector<uint32_t> m_texels;
  std::vector<uint8_t> m_shade;
  bool m_hasStructures = false;
};
}  // namespace df

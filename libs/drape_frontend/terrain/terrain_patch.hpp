#pragma once

#include "geometry/height_field.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <memory>
#include <vector>

namespace df
{
/// A tunnel, a bridge or a ramp: a line that keeps its own heights instead of following the ground.
struct TerrainStructure
{
  std::vector<m2::PointD> m_points;  // Mercator.
  std::vector<float> m_heights;      // Metres above the sea at every point.
  /// A line on the ground beside another one, without heights: it takes the ground back from what goes along it.
  bool m_isGround = false;
  /// Of a road: only they have mouths, and the view from inside.
  bool m_isTunnel = false;
};

/// A square of ground heights in the mercator axes: what the shaders lift the map with (shaders_lib.glsl,
/// terrainZ), and the same heights for the code. Immutable, so it is shared between threads.
///
/// A texel is 32 bits, in the bytes of RGBA from the lowest: 14 bits of the height of the ground, 13 bits of how much
/// higher the tunnel or the bridge at it is (over -kGroundRise), a bit for a tunnel, 4 bits of the direction of this
/// structure (0 for none). A height is in kMetresInUnit over kMinHeight.
class TerrainPatch : public m2::HeightField
{
public:
  static uint32_t constexpr kSide = 512;
  static double constexpr kMetresInUnit = 0.5;
  static double constexpr kMinHeight = -500.0;
  static uint32_t constexpr kHeightBits = 14;
  static uint32_t constexpr kRiseBits = 13;
  static uint32_t constexpr kGroundRise = 1u << (kRiseBits - 1);
  /// Directions of a half turn: a structure is the same both ways.
  static uint32_t constexpr kDirections = 15;
  /// What goes within this many directions of a structure, goes along it: 30 degrees.
  static double constexpr kDirectionTolerance = 2.5;

  /// The far part of a tilted view has a square of coarse texels around this one, with the same center: a texel
  /// of it is kFarTexels of these. The heights go over from one to the other in kBlendTexels at the edge.
  static uint32_t constexpr kFarTexels = 16;
  /// Not with the whole world in view: nothing is seen around it, and the square around would be of dozens of worlds.
  static bool HasFarPart(double texelSize);
  static double constexpr kBlendTexels = 48.0;
  static m2::PointD GetFarOrigin(m2::PointD const & origin, double texelSize);

  /// @param origin The corner with the least mercator coordinates.
  /// @param heights kSide x kSide metres above the sea, as TerrainPack::Sample() gives them.
  /// @param farPart The square around, if any: without it the heights of the edge go on outside.
  TerrainPatch(m2::PointD const & origin, double texelSize, std::vector<float> const & heights,
               std::vector<TerrainStructure> const & structures, std::shared_ptr<TerrainPatch const> farPart = nullptr);

  TerrainPatch const * GetFarPart() const { return m_farPart.get(); }

  // m2::HeightField overrides:
  double GetHeight(m2::PointD const & pt, double direction) const override;

  /// Whether what is at |pt| and goes in |direction|, in radians, is in a tunnel.
  bool IsInTunnel(m2::PointD const & pt, double direction) const;

  m2::PointD const & GetOrigin() const { return m_origin; }
  double GetTexelSize() const { return m_texelSize; }
  m2::RectD GetRect() const;
  bool HasStructures() const { return m_hasStructures; }

  /// kSide x kSide texels, row by row from the origin.
  std::vector<uint32_t> const & GetTexels() const { return m_texels; }
  /// For the shaders: the texels, then as many of the far part.
  std::vector<uint32_t> GetAllTexels() const;
  /// kSide x kSide bytes of the shading of the relief: kFlatShade on flat ground, less in the shadow.
  std::vector<uint8_t> const & GetShade() const { return m_shade; }
  static uint8_t constexpr kFlatShade = 180;

  /// @return [0, kDirections) for radians in the mercator axes.
  static double ToDirection(double radians);

private:
  static uint32_t ToUnits(double metres);
  static uint32_t ToGroundTexel(uint32_t units) { return units | (kGroundRise << kHeightBits); }
  double GetTexelHeight(uint32_t x, uint32_t y, double direction) const;
  double GetOwnHeight(double x, double y, double direction) const;
  void Rasterize(TerrainStructure const & structure, std::vector<float> & distances);
  void BuildShade(std::vector<float> const & heights);

  m2::PointD m_origin;
  double m_texelSize;
  std::vector<uint32_t> m_texels;
  std::vector<uint8_t> m_shade;
  bool m_hasStructures = false;
  std::shared_ptr<TerrainPatch const> m_farPart;
};
}  // namespace df

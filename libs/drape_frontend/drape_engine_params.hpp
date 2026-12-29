#pragma once

#include "drape/color.hpp"

#include "geometry/point3d.hpp"

#include <cstdint>
#include <optional>
#include <string>

namespace df
{
/// Where a marker with a height is seen from on a tilted map. The flat arrow always lies on the map.
enum class Arrow3dView : uint8_t
{
  /// By the camera of the map, from its place on the screen: low on the screen it is much more from above.
  Camera,
  /// As far off its top as the map is tilted, at every place.
  MapTilt,
  /// Lower than that, about 70 degrees off its top at the most tilt while driving and 82 on the most tilted map.
  Low
};

// Declaration for custom Arrow3D object.
struct Arrow3dCustomDecl
{
  // Path to arrow mesh .OBJ file.
  std::string m_arrowMeshPath;
  // Path to arrow mesh texture .PNG file.
  // If it's empty, default arrow color is used.
  std::string m_arrowMeshTexturePath;
  // Path to shadow mesh .OBJ file.
  // If it's empty, no shadow or outline will be rendered.
  std::string m_shadowMeshPath;

  // Allows to load files from bundled resources.
  // You must use string identifiers of resources instead of file names.
  bool m_loadFromDefaultResourceFolder = false;

  // Layout of axes (in the plane of map): x - right, y - up,
  // -z - perpendicular to the map's plane directed towards the observer.

  // Offset is in local (model's) coordinates.
  m3::PointF m_offset = m3::PointF(0.0f, 0.0f, 0.0f);
  // Rotation angles.
  m3::PointF m_eulerAngles = m3::PointF(0.0f, 0.0f, 0.0f);
  // Scale values.
  m3::PointF m_scale = m3::PointF(1.0f, 1.0f, 1.0f);

  // Flip U texture coordinate.
  bool m_flipTexCoordU = false;
  // Flip V texture coordinate (enabled in the Drape by default).
  bool m_flipTexCoordV = true;

  // Enable shadow rendering (only in perspective mode).
  // Shadow mesh must exist, otherwise standard one will be used.
  bool m_enableShadow = false;
  // Enabled outline rendering (only in routing mode).
  // Shadow mesh must exist, otherwise standard one will be used.
  bool m_enableOutline = false;
  // Colour of the outline instead of that of the map style. Such an outline is drawn in every mode.
  std::optional<dp::Color> m_outlineColor;
  // Colour of a soft glow around the marker, drawn in every mode and instead of the outline.
  // Shadow mesh must exist, its intensity is that of the glow.
  std::optional<dp::Color> m_haloColor;

  Arrow3dView m_view = Arrow3dView::MapTilt;
};
}  // namespace df

#pragma once

#include "drape_frontend/drape_engine_params.hpp"
#include "drape_frontend/render_state_extension.hpp"

#include "drape/color.hpp"
#include "drape/glsl_types.hpp"
#include "drape/mesh_object.hpp"

#include "geometry/rect2d.hpp"

#include "base/buffer_vector.hpp"

#include <optional>
#include <string>
#include <vector>

namespace dp
{
class GpuProgram;
class TextureManager;
}  // namespace dp

namespace gpu
{
class ProgramManager;
}  // namespace gpu

class ScreenBase;

namespace df
{
class Arrow3d
{
  using Base = dp::MeshObject;

public:
  struct PreloadedMeshData
  {
    std::vector<float> m_positions;
    std::vector<float> m_normals;
    std::vector<float> m_texCoords;
  };

  struct PreloadedData
  {
    std::optional<PreloadedMeshData> m_meshData;
    std::optional<PreloadedMeshData> m_shadowMeshData;
    bool m_arrowMeshTexturingEnabled = false;
    glsl::vec2 m_texCoordFlipping{0.0f, 1.0f};

    glsl::vec3 m_meshOffset{0.0f, 0.0f, 0.0f};
    glsl::vec3 m_meshEulerAngles{0.0f, 0.0f, 0.0f};
    glsl::vec3 m_meshScale{1.0f, 1.0f, 1.0f};

    bool m_enableShadow = true;
    bool m_enableOutline = true;
    std::optional<dp::Color> m_outlineColor;
    std::optional<dp::Color> m_haloColor;
    Arrow3dView m_view = Arrow3dView::MapTilt;
  };

  /// One draw call of the marker.
  struct Pass
  {
    gpu::Program m_program;
    /// Draws the shadow mesh, else the marker's own one.
    bool m_isShadowMesh;
    dp::Color m_color;
    float m_dz;
    float m_scaleFactor;
    /// How far above the map plane, in units of the mesh.
    float m_lift = 0.0f;
    bool m_isHalo = false;
  };
  using Passes = buffer_vector<Pass, 6>;

  static PreloadedData PreloadMesh(std::optional<Arrow3dCustomDecl> const & customDecl,
                                   ref_ptr<dp::TextureManager> texMng);

  Arrow3d(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> texMng, PreloadedData && preloadedData);

  bool IsValid() const;

  static double GetMaxBottomSize();

  void SetPosition(m2::PointD const & position);
  void SetAzimuth(double azimuth);
  /// Radians, the front goes up if positive. Only for a marker with a height, and on the tilted map. On the 3D terrain
  /// it leans with the ground instead, but less where that is steep.
  void SetPitch(double pitch) { m_pitch = pitch; }
  /// A marker with a volume is as long on the tilted map as this, in mercator, whatever the scale: a car among the
  /// roads of the chase view. 0 for its usual size in pixels.
  void SetRealLength(double mercatorLength) { m_realLength = mercatorLength; }
  void SetPositionObsolete(bool obsolete);

  // Leyout is axes (in the plane of map): x - right, y - up,
  // -z - perpendicular to the map's plane directed towards the observer.
  // Offset is in local coordinates (model's coordinates).
  void SetMeshOffset(glsl::vec3 const & offset);
  void SetMeshRotation(glsl::vec3 const & eulerAngles);
  void SetMeshScale(glsl::vec3 const & scale);

  void SetShadowEnabled(bool enabled);
  void SetOutlineEnabled(bool enabled);

  void Render(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
              bool routingMode);

  /// \returns the pitch to draw the marker with on a road of this |grade|, 0.1 climbs 10 m in 100 m. Real slopes are
  /// hardly seen on a small marker, so it is larger.
  static double GetPitchForGrade(double grade);

  bool IsFlat() const { return m_isFlat; }
  /// \returns how much larger a flat marker is drawn on a map tilted by |tilt| radians: 1 on the flat map.
  static double GetFlatScale(double tilt);
  /// \returns the same for a marker with a height, like a car. It also grows with the zoom level, |zoom| is from 0
  /// to 1.
  static double GetVolumeScale(double tilt, double zoom);

  /// What Render() draws, in this order, and the state each of them is drawn with. Vulkan aborts if a state has
  /// a texture its program does not know, so the two must always fit.
  Passes GetPasses(bool isPerspective, bool routingMode) const;
  dp::RenderState const & GetState(Pass const & pass) const
  {
    if (!pass.m_isShadowMesh)
      return m_state;
    // The halo is drawn like an outline: under the whole marker, without the depth test.
    return pass.m_isHalo || pass.m_program == gpu::Program::Arrow3dOutline ? m_outlineState : m_shadowState;
  }

  /// \returns transform matrix and normal transform matrix. The last column of the latter is not for normals: it is
  /// the eye in the same space, in homogeneous coordinates.
  std::pair<glsl::mat4, glsl::mat4> CalculateTransform(ScreenBase const & screen, Pass const & pass,
                                                       dp::ApiVersion apiVersion) const;

private:
  // How the marker stands on the ground of the 3D terrain.
  struct Stance
  {
    float m_pitch = 0.0f;  // The front goes up if positive.
    float m_roll = 0.0f;   // The right-hand side goes up if positive.
    float m_z = 0.0f;      // Normalized z of its center.
  };
  /// @param pixelsInUnit Pixels of the map plane in a unit of the mesh.
  Stance GetStanceOnGround(ScreenBase const & screen, double pixelsInUnit, double direction) const;

  void RenderPass(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
                  Pass const & pass);

  dp::MeshObject m_arrowMesh;
  bool const m_arrowMeshTexturingEnabled;
  glsl::vec2 const m_texCoordFlipping{0.0f, 1.0f};  // Y is flipped by default.

  drape_ptr<dp::MeshObject> m_shadowMesh;

  bool m_isValid = false;
  // All points of the mesh lie on the map plane: a 2D marker.
  bool m_isFlat = false;
  // How far the mesh rises above the map plane.
  float m_height = 0.0f;
  // From its center to the front and to the rear end of its wheels.
  float m_frontLength = 0.0f;
  float m_rearLength = 0.0f;
  // From its middle to the side of its wheels.
  float m_halfWidth = 0.0f;

  m2::PointD m_position;
  double m_azimuth = 0.0;
  double m_pitch = 0.0;
  double m_realLength = 0.0;
  bool m_obsoletePosition = false;

  dp::RenderState m_state;
  // For the shadow mesh (shadow and outline): never carry the arrow's texture, their programs have no sampler
  // for it and Vulkan aborts on a texture the program does not know.
  dp::RenderState m_shadowState;
  dp::RenderState m_outlineState;

  glsl::vec3 m_meshOffset{0.0f, 0.0f, 0.0f};
  glsl::vec3 m_meshEulerAngles{0.0f, 0.0f, 0.0f};
  glsl::vec3 m_meshScale{1.0f, 1.0f, 1.0f};

  bool m_enableShadow = true;
  bool m_enableOutline = true;
  std::optional<dp::Color> const m_outlineColor;
  std::optional<dp::Color> const m_haloColor;
  Arrow3dView const m_view;
};
}  // namespace df

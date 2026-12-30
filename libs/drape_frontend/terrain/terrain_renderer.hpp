#pragma once

#include "drape_frontend/detail_level.hpp"
#include "drape_frontend/frame_values.hpp"
#include "drape_frontend/terrain/terrain_patch.hpp"

#include "shaders/program_manager.hpp"

#include "drape/mesh_object.hpp"
#include "drape/pointers.hpp"
#include "drape/render_state.hpp"
#include "drape/static_texture.hpp"
#include "drape/texture_manager.hpp"

#include "geometry/point2d.hpp"
#include "geometry/screenbase.hpp"

#include <cstdint>
#include <map>
#include <memory>
#include <optional>
#include <vector>

namespace df
{
/// The 3D terrain on the rendering thread: asks for the patch of ground heights the screen needs, gives it to the
/// shaders (see terrainZ() in shaders_lib.glsl), and draws the shading of the relief.
class TerrainRenderer
{
public:
  struct PatchRequest
  {
    m2::PointD m_origin;
    double m_texelSize = 0.0;

    bool operator==(PatchRequest const &) const = default;
  };

  /// The patch a screen needs: it covers what is seen with a margin, by texels of a power of 2.
  static PatchRequest CalculatePatch(ScreenBase const & screen);
  static bool IsPatchGoodFor(TerrainPatch const & patch, ScreenBase const & screen);

  /// The shaders always need a texture of heights, so this is called with every new context.
  void Init(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager);
  void ClearContextDependentResources();
  bool IsInitialized() const { return m_flatTexture != nullptr; }

  /// @return true when it changed.
  bool SetEnabled(bool isEnabled);
  bool IsEnabled() const { return m_isEnabled; }
  /// Whether the mountains hide what is behind them. Kept off, see FrontendRenderer: no depth buffer is enough
  /// for it with the layers of the map as they are.
  void SetOcclusionEnabled(bool isEnabled) { m_isOcclusionEnabled = isEnabled; }

  /// How fine the relief is drawn.
  void SetDetail(DetailParams const & params);

  /// @return The patch to ask for. Nothing more is asked until SetPatch() brings the answer.
  std::optional<PatchRequest> Update(ScreenBase const & screen);

  /// The answer to what Update() asked for.
  /// @param patch nullptr when there are no ground heights at all.
  void SetPatch(std::shared_ptr<TerrainPatch const> patch);
  /// Makes the textures of a new patch. Only when the textures of the map are ready.
  void UpdateTextures(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager);
  /// The heights to draw with, nullptr when off.
  std::shared_ptr<TerrainPatch const> GetPatch() const { return m_isEnabled ? m_patch : nullptr; }

  /// What terrainZ() of shaders_lib.glsl needs to find the ground of |patch| for a point of |screen|, whose heights
  /// are of this patch.
  static void CalculateFrameValues(TerrainPatch const & patch, ScreenBase const & screen, glsl::vec4 & row0,
                                   glsl::vec4 & row1);
  /// The heights of |screen| have to be the ones of GetPatch().
  void FillFrameValues(ScreenBase const & screen, FrameValues & frameValues) const;

  /// The ground of the lifted map into the depth buffer, before what lies on it: so the mountains hide what is
  /// behind them.
  void RenderSurfaceDepth(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                          ScreenBase const & screen, FrameValues const & frameValues);
  void RenderShade(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
                   FrameValues const & frameValues);

  /// The sky over the end of the map, where a low view looks over it (see ScreenBase::GetSkyHeight()), with or
  /// without the terrain.
  void RenderSky(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
                 bool isDark);

  /// The relief is drawn with a mesh of blocks of cells, and only those of the blocks that may be seen.
  static uint32_t constexpr kBlockCells = 15;
  /// The most blocks that 16 bit indices allow.
  static uint32_t constexpr kMaxBlocks = 17;
  /// @return How many blocks along a side a part of the relief needs: cells much smaller than the samples of the
  /// file of heights would show nothing more.
  static uint32_t CalculateBlocks(double texelSize, uint32_t maxBlocks);
  /// Blocks of one row, one after another in the index buffer.
  struct BlockRange
  {
    uint32_t m_first = 0;
    uint32_t m_count = 0;

    bool operator==(BlockRange const &) const = default;
  };
  /// The blocks of |patch| that |screen| may see.
  static std::vector<BlockRange> CalculateSeenBlocks(TerrainPatch const & patch, ScreenBase const & screen,
                                                     uint32_t blocks);

private:
  using MeshPtr = drape_ptr<dp::MeshObject>;
  static MeshPtr CreateMesh(ref_ptr<dp::GraphicsContext> context, uint32_t blocks);
  static MeshPtr CreatePlane(ref_ptr<dp::GraphicsContext> context, float height);
  void RenderMesh(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
                  FrameValues const & frameValues, bool isDepthOnly);
  void CreateTextures(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager);

  bool m_isEnabled = false;
  bool m_hasNoHeights = false;
  std::shared_ptr<TerrainPatch const> m_patch;
  bool m_isOcclusionEnabled = false;
  bool m_isWaitingForPatch = false;
  bool m_areTexturesOutdated = false;

  drape_ptr<dp::StaticTexture> m_flatTexture;
  drape_ptr<dp::StaticTexture> m_heightsTexture;
  drape_ptr<dp::StaticTexture> m_shadeTexture;
  drape_ptr<dp::StaticTexture> m_farShadeTexture;
  uint32_t m_maxBlocks = kMaxBlocks;
  bool m_hasFarRelief = true;
  /// By the number of blocks along a side.
  std::map<uint32_t, MeshPtr> m_meshes;
  /// For the flat map.
  MeshPtr m_planeMesh;
  MeshPtr m_skyMesh;
  dp::RenderState m_shadeState;
  dp::RenderState m_skyState;

public:
  TerrainRenderer();
};
}  // namespace df

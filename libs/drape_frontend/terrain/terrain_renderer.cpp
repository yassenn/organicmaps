#include "drape_frontend/terrain/terrain_renderer.hpp"

#include "drape_frontend/render_state_extension.hpp"

#include "shaders/program_params.hpp"
#include "shaders/programs.hpp"

#include "drape/glsl_func.hpp"
#include "drape/glsl_types.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <string>
#include <vector>

namespace df
{
namespace
{
std::string const kHeightsSampler = "u_terrainTex";

// The side of a patch is this many times what is seen, at least: room to move without a new patch.
double constexpr kPatchMargin = 1.6;
// The origin of a patch is a multiple of this many texels, less than the margin on a side.
double constexpr kOriginStepTexels = 32.0;
// No texels finer than 2^-14 of a mercator degree, some 7 metres: the heights are much coarser, the tunnels are not.
int constexpr kMinTexelSizeLog2 = -14;
// How much coarser than wanted, as a power of 2, the texels of a patch may be before another one is asked for.
double constexpr kCoarserTexelsLog2 = 1.5;

// Cells of the mesh of the shading along a side: 16 bit indices.
// The most cells a mesh with 16 bit indices has: a cell is of two texels of heights.
uint32_t constexpr kShadeCells = 255;
// How dark the shadows and how bright the lit slopes are, see terrain_shade.fsh.glsl.
float constexpr kShadowStrength = 0.55f;
float constexpr kLightStrength = 0.3f;
// The haze of the sky: the part of the screen it takes from the top, how much of the map it hides there at most,
// and the tilts of the map between which it comes.
float constexpr kSkyHeight = 0.24f;
double constexpr kSkyStrength = 0.92;
double constexpr kSkyStartAngle = math::pi * 28.0 / 180.0;
double constexpr kSkyFullAngle = math::pi * 40.0 / 180.0;
}  // namespace

TerrainRenderer::TerrainRenderer() : m_shadeState(CreateRenderState(gpu::Program::TerrainShade, DepthLayer::GeometryLayer))
{
  m_shadeState.SetDepthTestEnabled(false);
  m_shadeState.SetDepthFunction(dp::TestFunction::LessOrEqual);
  m_shadeState.SetBlending(dp::Blending(true));
  m_shadeState.SetTextureFilter(dp::TextureFilter::Linear);
}

// static
TerrainRenderer::PatchRequest TerrainRenderer::CalculatePatch(ScreenBase const & screen)
{
  m2::RectD const rect = screen.ClipRect();
  double const texelSize = std::max(rect.SizeX(), rect.SizeY()) * kPatchMargin / TerrainPatch::kSide;
  PatchRequest request;
  request.m_texelSize = std::exp2(std::max(kMinTexelSizeLog2, static_cast<int>(std::ceil(std::log2(texelSize)))));
  double const step = request.m_texelSize * kOriginStepTexels;
  double const halfSide = 0.5 * request.m_texelSize * TerrainPatch::kSide;
  request.m_origin = {std::floor((rect.Center().x - halfSide) / step) * step,
                      std::floor((rect.Center().y - halfSide) / step) * step};
  return request;
}

// static
bool TerrainRenderer::IsPatchGoodFor(TerrainPatch const & patch, ScreenBase const & screen)
{
  m2::RectD const rect = screen.ClipRect();
  if (!patch.GetRect().IsRectInside(rect))
    return false;
  // Finer texels that still cover the screen are welcome. Coarser ones are kept for a while, so that a view that
  // goes back and forth over the border between two sizes of texels, as when turning with a route, keeps its patch.
  double const wanted = std::log2(std::max(rect.SizeX(), rect.SizeY()) * kPatchMargin / TerrainPatch::kSide);
  double const has = std::log2(patch.GetTexelSize());
  return has <= std::max(static_cast<double>(kMinTexelSizeLog2), std::ceil(wanted)) || has - wanted < kCoarserTexelsLog2;
}

void TerrainRenderer::Init(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager)
{
  // The sea level everywhere: for the shaders when there is nothing else.
  // Of 64 bytes, a whole number of what Vulkan devices flush at once (nonCoherentAtomSize): a smaller upload is
  // against its rules.
  uint32_t constexpr kFlatSide = 4;
  std::array<uint32_t, kFlatSide * kFlatSide> const flat = {};
  m_flatTexture = make_unique_dp<dp::StaticTexture>();
  m_flatTexture->Create(context,
                        dp::Texture::Params{
                            .m_width = kFlatSide,
                            .m_height = kFlatSide,
                            .m_filter = dp::TextureFilter::Nearest,
                            .m_format = dp::TextureFormat::RGBA8,
                            .m_allocator = textureManager->GetTextureAllocator(),
                        },
                        make_ref(const_cast<uint32_t *>(flat.data())));
  dp::TextureState::SetSharedTexture(kHeightsSampler, make_ref(m_flatTexture));
  m_areTexturesOutdated = m_patch != nullptr;
}

void TerrainRenderer::UpdateTextures(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager)
{
  if (!m_areTexturesOutdated)
    return;
  m_areTexturesOutdated = false;
  if (m_isEnabled && m_patch != nullptr)
    CreateTextures(context, textureManager);
}

void TerrainRenderer::ClearContextDependentResources()
{
  dp::TextureState::SetSharedTexture(kHeightsSampler, nullptr);
  m_flatTexture.reset();
  m_heightsTexture.reset();
  m_shadeTexture.reset();
  m_shadeMesh.reset();
}

bool TerrainRenderer::SetEnabled(bool isEnabled)
{
  if (m_isEnabled == isEnabled)
    return false;
  m_isEnabled = isEnabled;
  if (!isEnabled)
  {
    // The next time starts from what is seen then.
    m_patch.reset();
    m_areTexturesOutdated = false;
    m_heightsTexture.reset();
    m_shadeTexture.reset();
    if (m_flatTexture != nullptr)
      dp::TextureState::SetSharedTexture(kHeightsSampler, make_ref(m_flatTexture));
  }
  return true;
}

std::optional<TerrainRenderer::PatchRequest> TerrainRenderer::Update(ScreenBase const & screen)
{
  if (!m_isEnabled || m_hasNoHeights)
    return {};
  if (m_patch != nullptr && IsPatchGoodFor(*m_patch, screen))
    return {};

  // One at a time: what is asked for after the answer is what the screen needs then, nothing in between is made.
  if (m_isWaitingForPatch)
    return {};
  m_isWaitingForPatch = true;
  return CalculatePatch(screen);
}

void TerrainRenderer::SetPatch(std::shared_ptr<TerrainPatch const> patch)
{
  m_isWaitingForPatch = false;
  if (patch == nullptr)
  {
    m_hasNoHeights = true;
    return;
  }
  if (!m_isEnabled)
    return;
  m_patch = std::move(patch);
  m_areTexturesOutdated = true;
}

void TerrainRenderer::CreateTextures(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager)
{
  // New textures every time: the previous ones may still be in a frame that is being drawn.
  m_heightsTexture = make_unique_dp<dp::StaticTexture>();
  m_heightsTexture->Create(context,
                           dp::Texture::Params{
                               .m_width = TerrainPatch::kSide,
                               .m_height = TerrainPatch::kSide,
                               .m_filter = dp::TextureFilter::Nearest,
                               .m_format = dp::TextureFormat::RGBA8,
                               .m_allocator = textureManager->GetTextureAllocator(),
                           },
                           make_ref(const_cast<uint32_t *>(m_patch->GetTexels().data())));
  dp::TextureState::SetSharedTexture(kHeightsSampler, make_ref(m_heightsTexture));

  m_shadeTexture = make_unique_dp<dp::StaticTexture>();
  m_shadeTexture->Create(context,
                         dp::Texture::Params{
                             .m_width = TerrainPatch::kSide,
                             .m_height = TerrainPatch::kSide,
                             .m_format = dp::TextureFormat::Red,
                             .m_allocator = textureManager->GetTextureAllocator(),
                         },
                         make_ref(const_cast<uint8_t *>(m_patch->GetShade().data())));
  m_shadeState.SetColorTexture(make_ref(m_shadeTexture));
}

void TerrainRenderer::FillFrameValues(ScreenBase const & screen, FrameValues & frameValues) const
{
  frameValues.m_terrainRow0 = frameValues.m_terrainRow1 = glsl::vec4(0.0f, 0.0f, 0.0f, 0.0f);
  // The textures are of the patch from UpdateTextures() on.
  if (!m_isEnabled || m_patch == nullptr || m_areTexturesOutdated || m_heightsTexture == nullptr ||
      screen.GetHeights() != m_patch || screen.GetHeightToZ() == 0.0)
  {
    return;
  }
  CalculateFrameValues(*m_patch, screen, frameValues.m_terrainRow0, frameValues.m_terrainRow1);
  // The sign is for the shaders: with a minus the mountains do not hide what is behind them.
  if (!m_isOcclusionEnabled)
    frameValues.m_terrainRow0.w = -frameValues.m_terrainRow0.w;
}

// static
void TerrainRenderer::CalculateFrameValues(TerrainPatch const & patch, ScreenBase const & screen, glsl::vec4 & row0,
                                           glsl::vec4 & row1)
{
  // From the normalized point of the map plane to the pixel, to the mercator, to the texel.
  ScreenBase::MatrixT const & m = screen.PtoGMatrix();
  double const halfWidth = 0.5 * screen.PixelRect().SizeX();
  double const halfHeight = 0.5 * screen.PixelRect().SizeY();
  double const toTexels = 1.0 / patch.GetTexelSize();
  m2::PointD const origin = patch.GetOrigin();
  row0 = glsl::vec4(static_cast<float>(halfWidth * m(0, 0) * toTexels),
                    static_cast<float>(-halfHeight * m(1, 0) * toTexels),
                    static_cast<float>((halfWidth * m(0, 0) + halfHeight * m(1, 0) + m(2, 0) - origin.x) * toTexels),
                    static_cast<float>(screen.GetHeightToZ() * TerrainPatch::kMetresInUnit));
  row1 = glsl::vec4(static_cast<float>(halfWidth * m(0, 1) * toTexels),
                    static_cast<float>(-halfHeight * m(1, 1) * toTexels),
                    static_cast<float>((halfWidth * m(0, 1) + halfHeight * m(1, 1) + m(2, 1) - origin.y) * toTexels),
                    static_cast<float>((screen.GetRefHeight() - TerrainPatch::kMinHeight) / TerrainPatch::kMetresInUnit));
}

void TerrainRenderer::EnsureMesh(ref_ptr<dp::GraphicsContext> context)
{
  if (m_shadeMesh != nullptr)
    return;

  uint32_t constexpr kRow = kShadeCells + 1;
  std::vector<float> vertices;
  vertices.reserve(2 * kRow * kRow);
  for (uint32_t y = 0; y < kRow; ++y)
  {
    for (uint32_t x = 0; x < kRow; ++x)
    {
      vertices.push_back(static_cast<float>(x) / kShadeCells);
      vertices.push_back(static_cast<float>(y) / kShadeCells);
    }
  }
  std::vector<uint16_t> indices;
  indices.reserve(6 * kShadeCells * kShadeCells);
  for (uint32_t y = 0; y < kShadeCells; ++y)
  {
    for (uint32_t x = 0; x < kShadeCells; ++x)
    {
      auto const i = static_cast<uint16_t>(y * kRow + x);
      for (uint16_t const index : {i, uint16_t(i + 1), uint16_t(i + kRow), uint16_t(i + kRow), uint16_t(i + 1),
                                   uint16_t(i + kRow + 1)})
        indices.push_back(index);
    }
  }
  m_shadeMesh = make_unique_dp<dp::MeshObject>(context, dp::MeshObject::DrawPrimitive::Triangles, "Terrain shade");
  m_shadeMesh->SetBuffer(0, std::move(vertices), 2 * sizeof(float));
  m_shadeMesh->SetAttribute("a_position", 0, 0 /* offset */, 2);
  m_shadeMesh->SetIndexBuffer(std::move(indices));
}

void TerrainRenderer::RenderSurfaceDepth(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                         ScreenBase const & screen, FrameValues const & frameValues)
{
  // Only with the mountains that hide what is behind them, see CalculateFrameValues().
  if (frameValues.m_terrainRow0.w > 0.0f)
    RenderMesh(context, mng, screen, frameValues, true /* isDepthOnly */);
}

void TerrainRenderer::RenderShade(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                  ScreenBase const & screen, FrameValues const & frameValues)
{
  RenderMesh(context, mng, screen, frameValues, false /* isDepthOnly */);
}

void TerrainRenderer::RenderMesh(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                 ScreenBase const & screen, FrameValues const & frameValues, bool isDepthOnly)
{
  if (!m_isEnabled || m_patch == nullptr || m_shadeTexture == nullptr)
    return;

  EnsureMesh(context);

  gpu::MapProgramParams params;
  frameValues.SetTo(params);
  double const side = m_patch->GetTexelSize() * TerrainPatch::kSide;
  math::Matrix<float, 4, 4> const modelView(screen.GetModelView(m_patch->GetOrigin(), 1.0 / side));
  params.m_modelView = glsl::make_mat4(modelView.m_data);
  params.m_contrastGamma = glsl::vec2(kShadowStrength, kLightStrength);
  // Only the depth: nothing of its colour is left.
  params.m_opacity = isDepthOnly ? 0.0f : 1.0f;
  // See terrain_shade.vsh.glsl.
  params.m_interpolation = isDepthOnly ? 1.0f : 0.0f;
  // The far side of a mountain is not seen, nor its shade.
  m_shadeState.SetDepthTestEnabled(frameValues.m_terrainRow0.w > 0.0f);

  auto program = mng->GetProgram(gpu::Program::TerrainShade);
  context->PushDebugLabel(isDepthOnly ? "Terrain depth" : "Terrain shade");
  m_shadeMesh->Render(context, program, m_shadeState, mng->GetParamsSetter(), params, [&]()
  {
    // The mesh is seen from both sides: the mercator and the screen are not of the same hand.
    context->SetCullingEnabled(false);
    m_shadeMesh->DrawPrimitivesSubsetIndexed(context, 6 * kShadeCells * kShadeCells, 0);
    context->SetCullingEnabled(true);
  });
  context->PopDebugLabel();
}
void TerrainRenderer::RenderSky(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                ScreenBase const & screen, FrameValues const & frameValues, bool isDark)
{
  if (!m_isEnabled || m_patch == nullptr || m_shadeTexture == nullptr || frameValues.m_terrainRow0.w == 0.0f)
    return;
  double const strength = GetSkyStrength(screen.GetRotationAngle());
  if (strength <= 0.0)
    return;
  EnsureMesh(context);

  // The first row of cells of the mesh over the top of the screen, in the normalized coordinates of the screen.
  math::Matrix<float, 4, 4> modelView = math::Identity<float, 4>();
  modelView(0, 0) = 2.0f;
  modelView(0, 3) = -1.0f;
  modelView(1, 1) = 2.0f * kSkyHeight * kShadeCells;
  modelView(1, 3) = 1.0f - 2.0f * kSkyHeight;

  gpu::MapProgramParams params;
  params.m_modelView = glsl::make_mat4(modelView.m_data);
  // See terrain_shade.fsh.glsl for what is what here.
  params.m_isOutlinePass = 2.0f;
  params.m_projection = params.m_pivotTransform = glsl::mat4(1.0f);
  params.m_contrastGamma = isDark ? glsl::vec2(0.05f, 0.07f) : glsl::vec2(0.74f, 0.85f);
  params.m_zScale = isDark ? 0.13f : 0.97f;
  params.m_opacity = static_cast<float>(strength);

  m_shadeState.SetDepthTestEnabled(false);
  auto program = mng->GetProgram(gpu::Program::TerrainShade);
  context->PushDebugLabel("Terrain sky");
  m_shadeMesh->Render(context, program, m_shadeState, mng->GetParamsSetter(), params, [&]()
  {
    context->SetCullingEnabled(false);
    m_shadeMesh->DrawPrimitivesSubsetIndexed(context, 6 * kShadeCells, 0);
    context->SetCullingEnabled(true);
  });
  context->PopDebugLabel();
}

// static
double TerrainRenderer::GetSkyStrength(double tiltAngle)
{
  return kSkyStrength * math::Clamp((tiltAngle - kSkyStartAngle) / (kSkyFullAngle - kSkyStartAngle), 0.0, 1.0);
}
}  // namespace df

#include "drape_frontend/terrain/terrain_renderer.hpp"

#include "drape_frontend/render_state_extension.hpp"

#include "shaders/program_params.hpp"
#include "shaders/programs.hpp"

#include "drape/glsl_func.hpp"
#include "drape/glsl_types.hpp"

#include "base/math.hpp"

#include <algorithm>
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

// Cells of the mesh of the shading along a side: 16 bit indices.
uint32_t constexpr kShadeCells = 128;
// How dark the shadows and how bright the lit slopes are, see terrain_shade.fsh.glsl.
float constexpr kShadowStrength = 0.55f;
float constexpr kLightStrength = 0.3f;
}  // namespace

TerrainRenderer::TerrainRenderer() : m_shadeState(CreateRenderState(gpu::Program::TerrainShade, DepthLayer::GeometryLayer))
{
  m_shadeState.SetDepthTestEnabled(false);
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
  return patch.GetTexelSize() == CalculatePatch(screen).m_texelSize && patch.GetRect().IsRectInside(screen.ClipRect());
}

void TerrainRenderer::Init(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager)
{
  // The sea level everywhere: for the shaders when there is nothing else.
  uint32_t flat = 0;
  m_flatTexture = make_unique_dp<dp::StaticTexture>();
  m_flatTexture->Create(context,
                        dp::Texture::Params{
                            .m_width = 1,
                            .m_height = 1,
                            .m_filter = dp::TextureFilter::Nearest,
                            .m_format = dp::TextureFormat::RGBA8,
                            .m_allocator = textureManager->GetTextureAllocator(),
                        },
                        make_ref(&flat));
  dp::TextureState::SetSharedTexture(kHeightsSampler, make_ref(m_flatTexture));

  if (m_patch != nullptr)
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
    m_request.reset();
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

  PatchRequest const request = CalculatePatch(screen);
  if (m_request == request)
    return {};
  m_request = request;
  return request;
}

void TerrainRenderer::SetPatch(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> textureManager,
                               std::shared_ptr<TerrainPatch const> patch)
{
  if (!m_isEnabled)
    return;
  if (patch == nullptr)
  {
    m_hasNoHeights = true;
    return;
  }
  m_patch = std::move(patch);
  CreateTextures(context, textureManager);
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
  if (!m_isEnabled || m_patch == nullptr || screen.GetHeightToZ() == 0.0)
    return;
  ASSERT(screen.GetHeights() == m_patch, ());
  CalculateFrameValues(*m_patch, screen, frameValues.m_terrainRow0, frameValues.m_terrainRow1);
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

void TerrainRenderer::RenderShade(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                  ScreenBase const & screen, FrameValues const & frameValues)
{
  if (!m_isEnabled || m_patch == nullptr || m_shadeTexture == nullptr)
    return;

  if (m_shadeMesh == nullptr)
  {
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

  gpu::MapProgramParams params;
  frameValues.SetTo(params);
  double const side = m_patch->GetTexelSize() * TerrainPatch::kSide;
  math::Matrix<float, 4, 4> const modelView(screen.GetModelView(m_patch->GetOrigin(), 1.0 / side));
  params.m_modelView = glsl::make_mat4(modelView.m_data);
  params.m_contrastGamma = glsl::vec2(kShadowStrength, kLightStrength);
  params.m_opacity = 1.0f;

  auto program = mng->GetProgram(gpu::Program::TerrainShade);
  context->PushDebugLabel("Terrain shade");
  m_shadeMesh->Render(context, program, m_shadeState, mng->GetParamsSetter(), params, [&]()
  {
    // The mesh is seen from both sides: the mercator and the screen are not of the same hand.
    context->SetCullingEnabled(false);
    m_shadeMesh->DrawPrimitivesSubsetIndexed(context, 6 * kShadeCells * kShadeCells, 0);
    context->SetCullingEnabled(true);
  });
  context->PopDebugLabel();
}
}  // namespace df

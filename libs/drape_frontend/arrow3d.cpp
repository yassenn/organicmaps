#include "drape_frontend/arrow3d.hpp"

#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/visual_params.hpp"

#include "shaders/program_manager.hpp"

#include "drape/glsl_func.hpp"
#include "drape/pointers.hpp"
#include "drape/static_texture.hpp"
#include "drape/texture_manager.hpp"

#include "indexer/map_style_reader.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"

#include "geometry/angles.hpp"
#include "geometry/mercator.hpp"
#include "geometry/screenbase.hpp"

#include "base/math.hpp"

#include <cmath>
#include <cstring>
#include <string_view>

#define FAST_OBJ_IMPLEMENTATION
#include "3party/fast_obj/fast_obj.h"

namespace df
{
namespace arrow3d
{
double constexpr kArrowSize = 12.0;
double constexpr kArrow3dScaleMin = 1.0;
double constexpr kArrow3dScaleMax = 2.2;
int constexpr kArrow3dMinZoom = 16;
// A flat marker keeps one size at every zoom level. On the tilted map it is drawn a little larger, because lying
// on the map plane it is seen at an angle there.
double constexpr kFlatArrowPerspectiveScale = 1.5;
// Every marker grows with the tilt up to this angle: the map can be tilted by hand from 0 degrees, and the marker must
// not jump to another size at the first one.
double constexpr kFullScaleAngle = math::DegToRad(15.0);
// A road of 6%, already a steep one, has a slope of 3.4 degrees.
double constexpr kPitchExaggeration = 2.5;
double constexpr kMaxPitch = math::DegToRad(15.0);
// Of the tilt of the map: a climbing car is still seen from behind, and not from above.
double constexpr kMaxPitchShare = 0.25;
// A road is cut level into the side of a mountain.
double constexpr kMaxRoll = math::DegToRad(5.0);
// On the 3D terrain. No road is steeper than this: what is, is the mountain next to a bend or over a tunnel.
double constexpr kMaxGroundGrade = 0.4;
// Metres between the ground and a road in a tunnel or on a bridge, from which on it does not lean with the ground
// beside.
double constexpr kLevelRoadHeight = 5.0;
// How far from the center the slope of such a road is taken, less than half of its width.
double constexpr kRoadSlopePixels = 4.0;
// But at least so many metres: the heights have steps of half a metre, and the car would nod on each.
double constexpr kRoadSlopeMetres = 15.0;

/// \returns from 0 on the flat map to 1.
double GetTiltShare(double tilt)
{
  double const t = math::Clamp(tilt / kFullScaleAngle, 0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}

// About the most that the map is tilted while driving. In the chase view and by hand it can be tilted more, see
// ScreenBase::GetChaseTilt() and ScreenBase::GetMaxManualTilt().
double constexpr kMaxDrivingTilt = math::DegToRad(54.45);
// How much lower than the map is tilted a marker is seen in the low view: 70 degrees off its top while driving.
double constexpr kLowViewShare = 1.28;
// And on the most tilted map: still from above.
double constexpr kMaxLowViewAngle = math::DegToRad(82.0);
// A marker that leans away from the camera is not seen from lower than this. From 90 degrees on it would be its bottom,
// and a large one that is lifted onto the map with its lower end is seen from up to 4 degrees lower.
double constexpr kMaxLeaningAngle = math::DegToRad(85.0);
// This limit comes gradually on a map that is tilted more than while driving.
double constexpr kLeanLimitRange = math::DegToRad(3.0);

/// \returns how far off its top a marker is seen in the low view.
double GetLowViewAngle(double tilt)
{
  if (tilt <= kMaxDrivingTilt)
    return kLowViewShare * tilt;
  double constexpr kStart = kLowViewShare * kMaxDrivingTilt;
  double const share = (tilt - kMaxDrivingTilt) / (ScreenBase::GetMaxManualTilt() - kMaxDrivingTilt);
  return kStart + (kMaxLowViewAngle - kStart) * std::min(share, 1.0);
}

double GetMaxPitch(double tilt)
{
  return std::min(kMaxPitch, kMaxPitchShare * tilt);
}

/// \param angle How far off its top a marker is seen when it does not lean.
/// \returns the part of its lean that is left, from 0 to 1.
double GetLeanShare(double tilt, double angle)
{
  if (tilt <= kMaxDrivingTilt)
    return 1.0;
  double const limit = math::Clamp((kMaxLeaningAngle - angle) / std::hypot(GetMaxPitch(tilt), kMaxRoll), 0.0, 1.0);
  return 1.0 - (1.0 - limit) * std::min((tilt - kMaxDrivingTilt) / kLeanLimitRange, 1.0);
}

double GetScaleForTilt(double tilt, double fullScale)
{
  return 1.0 + (fullScale - 1.0) * GetTiltShare(tilt);
}
}  // namespace arrow3d

namespace
{
float constexpr kOutlineScale = 1.2f;
// Parts of the height of a marker, up to about the front edge of the bonnet of a car.
float constexpr kOutlineLifts[] = {0.25f, 0.51f};
float constexpr kHaloOpacity = 0.62f;
// A textured marker is drawn over a slightly smaller copy of itself, see GetPasses().
float constexpr kUnderlayScale = 0.985f;
// The part of the height of a marker that its wheels touch the road with.
float constexpr kWheelsHeight = 0.1f;

int constexpr kComponentsInVertex = 3;
int constexpr kComponentsInNormal = 3;
int constexpr kComponentsInTexCoord = 2;

df::ColorConstant const kArrow3DShadowColor = "Arrow3DShadow";
df::ColorConstant const kArrow3DObsoleteColor = "Arrow3DObsolete";
df::ColorConstant const kArrow3DColor = "Arrow3D";
df::ColorConstant const kArrow3DOutlineColor = "Arrow3DOutline";

std::string const kDefaultArrowMesh = "arrow.obj";
std::string const kDefaultArrowShadowMesh = "arrow_shadow.obj";

std::string_view const kMainFileId = "main_obj_file_id";

using TLoadingCompletion =
    std::function<void(std::vector<float> positions, std::vector<float> normals, std::vector<float> texCoords)>;
using TLoadingFailure = std::function<void(std::string const &)>;

namespace fast_obj_adapter
{
void * FileOpen(char const * path, void * userData)
{
  // Load only the main OBJ file, skip all the files that can be referred
  // inside the OBJ model.
  if (kMainFileId != path)
    return nullptr;

  return userData;
}

void FileClose(void * file, void * userData)
{
  // Do nothing.
}

size_t FileRead(void * file, void * dst, size_t bytes, void * userData)
{
  auto reader = static_cast<ReaderSource<ReaderPtr<Reader>> *>(userData);
  CHECK(reader != nullptr, ());
  auto const sz = reader->Size();
  if (sz == 0)
    return 0;

  if (bytes > sz)
    bytes = static_cast<size_t>(sz);

  auto const p = reader->Pos();
  reader->Read(dst, bytes);
  CHECK_LESS_OR_EQUAL(p, reader->Pos(), ());
  return static_cast<size_t>(reader->Pos() - p);
}

unsigned long FileSize(void * file, void * userData)
{
  auto reader = static_cast<ReaderSource<ReaderPtr<Reader>> *>(userData);
  CHECK(reader != nullptr, ());
  CHECK_LESS(reader->Size(), static_cast<uint64_t>(std::numeric_limits<size_t>::max()), ());
  return static_cast<size_t>(reader->Size());
}
}  // namespace fast_obj_adapter

class FastObjMeshGuard
{
public:
  explicit FastObjMeshGuard(fastObjMesh * mesh) : m_mesh(mesh) {}

  ~FastObjMeshGuard()
  {
    if (m_mesh)
      fast_obj_destroy(m_mesh);
  }

private:
  fastObjMesh * const m_mesh;
};

// The point all lines of sight go through, in the space |transform| starts from: where x, y and w of the screen are all
// zero. Homogeneous, at infinity (w is 0) if the map is not tilted.
glm::vec4 GetEye(glm::mat4 const & transform)
{
  auto const m = glm::transpose(transform);
  glm::vec4 const & x = m[0];
  glm::vec4 const & y = m[1];
  glm::vec4 const & w = m[3];
  auto const det = [&](int a, int b, int c)
  { return glm::determinant(glm::mat3(x[a], x[b], x[c], y[a], y[b], y[c], w[a], w[b], w[c])); };
  glm::vec4 eye(det(1, 2, 3), -det(0, 2, 3), det(0, 1, 3), -det(0, 1, 2));
  float const size = glm::length(glm::vec3(eye));
  if (size <= 0.0f)
    return {0.0f, 0.0f, -1.0f, 0.0f};
  // The w of a point is positive. An eye at infinity is above the map, which is -z. Any other may even be below the
  // plane of a marker that leans away from it.
  bool const isAtInfinity = std::fabs(eye.w) < 1e-6f * size;
  return eye / ((isAtInfinity ? eye.z > 0.0f : eye.w < 0.0f) ? -size : size);
}

// How a marker with a height is put on the tilted map. The perspective would show what is low on the screen much more
// from above than the map is tilted, or even from the other side, and stretch what is away from the middle. So the
// marker is drawn as it is seen in the middle of the screen, from as far off its top as the map is tilted, and that
// picture is moved to its place.
struct Placement
{
  // From pixels of the map plane at the marker (x - right, y - up, -z - to the observer) to the screen.
  glm::mat4 m_transform{1.0f};
  // Clockwise from the top of the map plane, radians.
  float m_heading = 0.0f;
};

// The lens of a marker of a real size against the one of the map.
float constexpr kRealSizeLens = 3.0f;

/// @param onMap The transform of what lies on the map there.
/// @param heading Where the road goes to on the map.
/// @param tilt How far off its top the marker is seen from.
/// @param lens How many times longer the lens is than the one of the map, from as many times farther: the marker
/// keeps its size, and its near end is less large against its far one. A marker of a real size close to the eye
/// looks as through a fisheye otherwise.
Placement GetPlacementAsInMiddle(ScreenBase const & screen, glm::mat4 const & onMap, float heading, double tilt,
                                 float lens = 1.0f)
{
  m2::RectD const & viewport = screen.PixelRectIn3d();
  auto const width = static_cast<float>(viewport.SizeX());
  auto const height = static_cast<float>(viewport.SizeY());
  auto const cosTilt = static_cast<float>(std::cos(tilt));
  auto const sinTilt = static_cast<float>(std::sin(tilt));
  auto const zoom = static_cast<float>(1.0 / std::tan(0.5 * screen.GetAngleFOV()));

  glm::vec4 const place = onMap * glm::vec4(0.0f, 0.0f, 0.0f, 1.0f);
  float const x = place.x / place.w;
  float const y = place.y / place.w;

  // The direction of the road on the screen, and the one on the plane that looks the same in the middle.
  glm::vec4 const road = onMap * glm::vec4(std::sin(heading), std::cos(heading), 0.0f, 0.0f);
  Placement res;
  res.m_heading = std::atan2((road.x - x * road.w) * width, (road.y - y * road.w) * height / cosTilt);

  // The camera is as far as from its place. Rows of the matrix, the last one is the distance.
  float const toUnits = 2.0f / height;
  glm::vec4 const distance(0.0f, toUnits * sinTilt, toUnits * cosTilt, lens * place.w);
  glm::vec4 const rowX = glm::vec4(lens * zoom * 2.0f / width, 0.0f, 0.0f, 0.0f) + x * distance;
  glm::vec4 const rowY =
      glm::vec4(0.0f, lens * zoom * toUnits * cosTilt, -lens * zoom * toUnits * sinTilt, 0.0f) + y * distance;
  // The depth only sorts the parts of the marker: nothing else is in the buffer. It must not be the one of the map,
  // whose far plane goes through the marker when the map is tilted a little. This one is 0.75 at its place,
  // never above 1, and above 0 up to a quarter of the way from the camera.
  glm::vec4 const rowZ = distance - glm::vec4(0.0f, 0.0f, 0.0f, 0.25f * lens * place.w);
  res.m_transform = glm::transpose(glm::mat4(rowX, rowY, rowZ, distance));
  return res;
}

bool LoadMesh(std::string const & pathToMesh, bool isDefaultResource, TLoadingCompletion const & completionHandler,
              TLoadingFailure const & failureHandler)
{
  CHECK(completionHandler != nullptr, ());
  CHECK(failureHandler != nullptr, ());

  fastObjMesh * meshData = nullptr;
  try
  {
    ReaderPtr<Reader> reader =
        isDefaultResource ? GetStyleReader().GetDefaultResourceReader(pathToMesh) : GetPlatform().GetReader(pathToMesh);
    ReaderSource source(reader);

    // Read OBJ file.
    fastObjCallbacks callbacks;
    callbacks.file_open = fast_obj_adapter::FileOpen;
    callbacks.file_close = fast_obj_adapter::FileClose;
    callbacks.file_read = fast_obj_adapter::FileRead;
    callbacks.file_size = fast_obj_adapter::FileSize;
    meshData = fast_obj_read_with_callbacks(kMainFileId.data(), &callbacks, &source);
    CHECK(meshData != nullptr, ());
    FastObjMeshGuard guard(meshData);

    // Fill buffers.
    std::vector<float> positions;
    if (meshData->position_count > 1)
      positions.resize(meshData->index_count * kComponentsInVertex);

    std::vector<float> normals;
    if (meshData->normal_count > 1)
      normals.resize(meshData->index_count * kComponentsInNormal);

    std::vector<float> texCoords;
    if (meshData->texcoord_count > 1)
      texCoords.resize(meshData->index_count * kComponentsInTexCoord);

    for (uint32_t i = 0; i < meshData->index_count; ++i)
    {
      if (meshData->position_count > 1)
      {
        memcpy(&positions[i * kComponentsInVertex], &meshData->positions[meshData->indices[i].p * kComponentsInVertex],
               sizeof(float) * kComponentsInVertex);
      }

      if (meshData->normal_count > 1)
      {
        memcpy(&normals[i * kComponentsInNormal], &meshData->normals[meshData->indices[i].n * kComponentsInNormal],
               sizeof(float) * kComponentsInNormal);
      }

      if (meshData->texcoord_count > 1)
      {
        memcpy(&texCoords[i * kComponentsInTexCoord],
               &meshData->texcoords[meshData->indices[i].t * kComponentsInTexCoord],
               sizeof(float) * kComponentsInTexCoord);
      }
    }

    completionHandler(std::move(positions), std::move(normals), std::move(texCoords));
  }
  catch (RootException & e)
  {
    failureHandler(e.what());
    return false;
  }

  return true;
}

// The mesh and the texture come from the backend thread one after the other. When the marker is switched twice in
// a row the texture here may already be that of the next marker, or none at all if that one is not textured. Then
// this one is drawn in the plain arrow colour until the next one arrives, a frame or two later.
bool HasArrowTexture(ref_ptr<dp::TextureManager> texMng)
{
  ref_ptr<dp::StaticTexture> const texture = texMng->GetAppliedArrowTexture();
  return texture != nullptr && texture->IsLoadingCorrect();
}
}  // namespace

// static
Arrow3d::PreloadedData Arrow3d::PreloadMesh(std::optional<Arrow3dCustomDecl> const & customDecl,
                                            ref_ptr<dp::TextureManager> texMng)
{
  Arrow3d::PreloadedData data;

  bool const useDefaultResource = !customDecl || customDecl->m_loadFromDefaultResourceFolder;

  // Load arrow mesh.
  auto const & meshPath = customDecl ? customDecl->m_arrowMeshPath : kDefaultArrowMesh;
  data.m_meshData = PreloadedMeshData{};
  if (!LoadMesh(meshPath, useDefaultResource,
                [&](std::vector<float> positions, std::vector<float> normals, std::vector<float> texCoords)
  {
    if (!positions.empty())
    {
      if (normals.empty())
        normals = dp::MeshObject::GenerateNormalsForTriangles(positions, kComponentsInNormal);

      data.m_meshData->m_positions = std::move(positions);
      data.m_meshData->m_normals = std::move(normals);

      // Texture coordinates.
      ref_ptr<dp::StaticTexture> arrowTexture = texMng->GetArrowTexture();
      CHECK(arrowTexture != nullptr, ("Arrow texture must be initialized before the mesh"));
      // NOTE: texture must be loaded before the mesh.
      if (arrowTexture->IsLoadingCorrect() && !texCoords.empty())
      {
        data.m_arrowMeshTexturingEnabled = true;
        data.m_meshData->m_texCoords = std::move(texCoords);
      }
      else
      {
        data.m_arrowMeshTexturingEnabled = false;
      }
    }
    else
    {
      data.m_meshData.reset();
    }
  }, [&](std::string const & reason)
  {
    data.m_meshData.reset();
    LOG(LERROR, ("Arrow3D mesh was not loaded:", reason));
  }))
  {
    return {};
  }

  // Load shadow arrow mesh.
  auto const & shadowMeshPath = customDecl ? customDecl->m_shadowMeshPath : kDefaultArrowShadowMesh;
  if (!shadowMeshPath.empty())
  {
    data.m_shadowMeshData = PreloadedMeshData{};
    LoadMesh(shadowMeshPath, useDefaultResource,
             [&](std::vector<float> positions, std::vector<float> /* normals */, std::vector<float> texCoords)
    {
      // NOTE: Shadow mesh must contain texture coordinates. They're used to create soft shadow.
      if (!positions.empty() && !texCoords.empty())
      {
        data.m_shadowMeshData->m_positions = std::move(positions);
        data.m_shadowMeshData->m_texCoords = std::move(texCoords);
      }
      else
      {
        data.m_shadowMeshData.reset();
      }
    }, [&](std::string const & reason)
    {
      data.m_shadowMeshData.reset();
      LOG(LWARNING, ("Arrow3D shadow mesh was not loaded:", reason));
    });
  }

  if (customDecl.has_value())
  {
    data.m_texCoordFlipping =
        glsl::vec2{customDecl->m_flipTexCoordU ? 1.0f : 0.0f, customDecl->m_flipTexCoordV ? 1.0f : 0.0f};
    data.m_meshOffset = glsl::vec3{customDecl->m_offset.x, customDecl->m_offset.y, customDecl->m_offset.z};
    data.m_meshEulerAngles =
        glsl::vec3{customDecl->m_eulerAngles.x, customDecl->m_eulerAngles.y, customDecl->m_eulerAngles.z};
    data.m_meshScale = glsl::vec3{customDecl->m_scale.x, customDecl->m_scale.y, customDecl->m_scale.z};
    data.m_enableShadow = customDecl->m_enableShadow;
    data.m_enableOutline = customDecl->m_enableOutline;
    data.m_outlineColor = customDecl->m_outlineColor;
    data.m_haloColor = customDecl->m_haloColor;
    data.m_view = customDecl->m_view;
  }

  return data;
}

Arrow3d::Arrow3d(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> texMng,
                 PreloadedData && preloadedData)
  : m_arrowMesh(context, dp::MeshObject::DrawPrimitive::Triangles, "Arrow3d")
  , m_arrowMeshTexturingEnabled(preloadedData.m_arrowMeshTexturingEnabled && HasArrowTexture(texMng))
  , m_texCoordFlipping(std::move(preloadedData.m_texCoordFlipping))
  , m_shadowMesh(
        preloadedData.m_shadowMeshData.has_value()
            ? make_unique_dp<dp::MeshObject>(context, dp::MeshObject::DrawPrimitive::Triangles, "Arrow3dShadow")
            : nullptr)
  , m_state(CreateRenderState(gpu::Program::Arrow3d, DepthLayer::OverlayLayer))
  , m_shadowState(CreateRenderState(gpu::Program::Arrow3d, DepthLayer::OverlayLayer))
  , m_outlineState(CreateRenderState(gpu::Program::Arrow3d, DepthLayer::OverlayLayer))
  , m_meshOffset(std::move(preloadedData.m_meshOffset))
  , m_meshEulerAngles(std::move(preloadedData.m_meshEulerAngles))
  , m_meshScale(std::move(preloadedData.m_meshScale))
  , m_enableShadow(preloadedData.m_enableShadow)
  , m_enableOutline(preloadedData.m_enableOutline)
  , m_outlineColor(preloadedData.m_outlineColor)
  , m_haloColor(preloadedData.m_haloColor)
  , m_view(preloadedData.m_view)
{
  m_state.SetDepthTestEnabled(true);
  m_shadowState.SetDepthTestEnabled(true);
  // An outline of its own colour goes around the whole marker, also where it is above the map plane. It is drawn before
  // the marker and without the depth test, so it never covers a part of it.
  m_outlineState.SetDepthTestEnabled(!m_outlineColor && !m_haloColor);

  m_isValid = preloadedData.m_meshData.has_value();

  // Init arrow mesh.
  auto constexpr kVerticesBufferInd = 0;
  auto constexpr kNormalsBufferInd = 1;
  auto constexpr kTexCoordBufferInd = 2;
  if (m_isValid)
  {
    // Positions.
    auto const & positions = preloadedData.m_meshData->m_positions;
    CHECK(!positions.empty(), ());
    m_isFlat = true;
    for (size_t i = kComponentsInVertex - 1; i < positions.size(); i += kComponentsInVertex)
    {
      m_isFlat = m_isFlat && positions[i] == 0.0f;
      m_height = std::max(m_height, -positions[i]);
    }
    for (size_t i = 0; i < positions.size(); i += kComponentsInVertex)
    {
      if (-positions[i + 2] <= kWheelsHeight * m_height)
      {
        m_frontLength = std::max(m_frontLength, positions[i + 1]);
        m_rearLength = std::max(m_rearLength, -positions[i + 1]);
        m_halfWidth = std::max(m_halfWidth, std::fabs(positions[i]));
      }
    }
    if (m_isFlat)
    {
      // The marker and its outline are on the same plane: with the depth test they would flicker through each other.
      // Drawn in order instead, the marker over its outline.
      m_state.SetDepthTestEnabled(false);
      m_shadowState.SetDepthTestEnabled(false);
      m_outlineState.SetDepthTestEnabled(false);
    }
    m_arrowMesh.SetBuffer(kVerticesBufferInd, std::move(preloadedData.m_meshData->m_positions),
                          sizeof(float) * kComponentsInVertex);
    m_arrowMesh.SetAttribute("a_pos", kVerticesBufferInd, 0 /* offset */, kComponentsInVertex);

    // Normals.
    CHECK(!preloadedData.m_meshData->m_normals.empty(), ());
    m_arrowMesh.SetBuffer(kNormalsBufferInd, std::move(preloadedData.m_meshData->m_normals),
                          sizeof(float) * kComponentsInNormal);
    m_arrowMesh.SetAttribute("a_normal", kNormalsBufferInd, 0 /* offset */, kComponentsInNormal);

    // Texture coordinates.
    if (m_arrowMeshTexturingEnabled)
    {
      CHECK(!preloadedData.m_meshData->m_texCoords.empty(), ());
      m_state.SetColorTexture(texMng->GetAppliedArrowTexture());

      m_arrowMesh.SetBuffer(kTexCoordBufferInd, std::move(preloadedData.m_meshData->m_texCoords),
                            sizeof(float) * kComponentsInTexCoord);
      m_arrowMesh.SetAttribute("a_texCoords", kTexCoordBufferInd, 0 /* offset */, kComponentsInTexCoord);
    }
  }

  // Load shadow arrow mesh.
  if (m_isValid && preloadedData.m_shadowMeshData.has_value())
  {
    CHECK(m_shadowMesh != nullptr, ());
    auto constexpr kTexCoordShadowBufferInd = 1;

    // Positions.
    CHECK(!preloadedData.m_shadowMeshData->m_positions.empty(), ());
    m_shadowMesh->SetBuffer(kVerticesBufferInd, std::move(preloadedData.m_shadowMeshData->m_positions),
                            sizeof(float) * kComponentsInVertex);
    m_shadowMesh->SetAttribute("a_pos", kVerticesBufferInd, 0 /* offset */, kComponentsInVertex);

    // Texture coordinates.
    CHECK(!preloadedData.m_shadowMeshData->m_texCoords.empty(), ());
    m_shadowMesh->SetBuffer(kTexCoordShadowBufferInd, std::move(preloadedData.m_shadowMeshData->m_texCoords),
                            sizeof(float) * kComponentsInTexCoord);
    m_shadowMesh->SetAttribute("a_texCoords", kTexCoordShadowBufferInd, 0 /* offset */, kComponentsInTexCoord);
  }
}

bool Arrow3d::IsValid() const
{
  return m_isValid;
}

// static
double Arrow3d::GetMaxBottomSize()
{
  double const kBottomSize = 1.0;
  return kBottomSize * arrow3d::kArrowSize * arrow3d::kArrow3dScaleMax * kOutlineScale;
}

void Arrow3d::SetPosition(m2::PointD const & position)
{
  m_position = position;
}

void Arrow3d::SetAzimuth(double azimuth)
{
  m_azimuth = azimuth;
}

void Arrow3d::SetPositionObsolete(bool obsolete)
{
  m_obsoletePosition = obsolete;
}

void Arrow3d::SetMeshOffset(glsl::vec3 const & offset)
{
  m_meshOffset = offset;
}

void Arrow3d::SetMeshRotation(glsl::vec3 const & eulerAngles)
{
  m_meshEulerAngles = eulerAngles;
}

void Arrow3d::SetMeshScale(glsl::vec3 const & scale)
{
  m_meshScale = scale;
}

void Arrow3d::SetShadowEnabled(bool enabled)
{
  m_enableShadow = enabled;
}

void Arrow3d::SetOutlineEnabled(bool enabled)
{
  m_enableOutline = enabled;
}

// static
double Arrow3d::GetPitchForGrade(double grade)
{
  return math::Clamp(arrow3d::kPitchExaggeration * std::atan(grade), -arrow3d::kMaxPitch, arrow3d::kMaxPitch);
}

// static
double Arrow3d::GetFlatScale(double tilt)
{
  return arrow3d::GetScaleForTilt(tilt, arrow3d::kFlatArrowPerspectiveScale);
}

// static
double Arrow3d::GetVolumeScale(double tilt, double zoom)
{
  return arrow3d::GetScaleForTilt(tilt, arrow3d::kArrow3dScaleMin * (1.0 - zoom) + arrow3d::kArrow3dScaleMax * zoom);
}

Arrow3d::Passes Arrow3d::GetPasses(bool isPerspective, bool routingMode) const
{
  Passes passes;

  // Shadow.
  if (m_shadowMesh && m_enableShadow && isPerspective)
  {
    passes.push_back({gpu::Program::Arrow3dShadow, true /* m_isShadowMesh */,
                      df::GetColorConstant(df::kArrow3DShadowColor), 0.05f /* m_dz */,
                      routingMode ? kOutlineScale : 1.0f /* m_scaleFactor */});
  }

  // Tilted, what is on the map plane is hidden behind the front of the marker: draw it higher up.
  auto const pushHigher = [&](Pass pass)
  {
    for (float const part : kOutlineLifts)
    {
      pass.m_lift = part * m_height / kOutlineScale;
      passes.push_back(pass);
    }
  };
  bool const isTilted = isPerspective && !m_isFlat;

  // Halo.
  if (m_shadowMesh && m_haloColor)
  {
    auto const & c = *m_haloColor;
    auto const alpha = static_cast<uint8_t>(c.GetAlpha() * kHaloOpacity);
    passes.push_back({gpu::Program::Arrow3dShadow, true /* m_isShadowMesh */,
                      dp::Color(c.GetRed(), c.GetGreen(), c.GetBlue(), alpha), 0.0f /* m_dz */,
                      kOutlineScale /* m_scaleFactor */, 0.0f /* m_lift */, true /* m_isHalo */});
    // Around a marker of a real size, seen from low behind, the higher ones would show between its wheels.
    if (isTilted && m_realLength <= 0.0)
      pushHigher(passes.back());
  }

  // Outline. A flat marker has no shading that sets it apart from the map, so it always has its outline. So does
  // a marker with an outline colour of its own.
  if (m_shadowMesh && m_enableOutline && !m_haloColor && (routingMode || m_isFlat || m_outlineColor))
  {
    Pass const outline{gpu::Program::Arrow3dOutline, true /* m_isShadowMesh */,
                       m_outlineColor ? *m_outlineColor : df::GetColorConstant(df::kArrow3DOutlineColor),
                       0.0f /* m_dz */, kOutlineScale /* m_scaleFactor */};
    // Not on the map plane as well: there it would stick out behind the marker like a shadow.
    if (m_outlineColor && isTilted)
      pushHigher(outline);
    else
      passes.push_back(outline);
  }

  // The marker.
  if (m_arrowMeshTexturingEnabled)
  {
    // Use only alpha channel from arrow color for textured meshes, but grey them out when the position is obsolete.
    auto const color = m_obsoletePosition
                         ? df::GetColorConstant(df::kArrow3DObsoleteColor)
                         : dp::Color(255, 255, 255, df::GetColorConstant(df::kArrow3DColor).GetAlpha());
    // Its edges fade out over a pixel. Where one part is in front of another, like a mirror and the door, the smaller
    // copy fills that pixel, else the map would show through.
    if (!m_isFlat)
      passes.push_back({gpu::Program::Arrow3dTextured, false /* m_isShadowMesh */, color, 0.0f, kUnderlayScale});
    passes.push_back({gpu::Program::Arrow3dTextured, false /* m_isShadowMesh */, color, 0.0f, 1.0f});
  }
  else
  {
    dp::Color const color = df::GetColorConstant(m_obsoletePosition ? df::kArrow3DObsoleteColor : df::kArrow3DColor);
    // The shadow mesh is the same outline with a soft rim, so a flat marker gets smooth edges and its plain colour.
    if (m_isFlat && m_shadowMesh)
      passes.push_back({gpu::Program::Arrow3dOutline, true /* m_isShadowMesh */, color, 0.0f, 1.0f});
    else
      passes.push_back({gpu::Program::Arrow3d, false /* m_isShadowMesh */, color, 0.0f, 1.0f});
  }
  return passes;
}

void Arrow3d::Render(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
                     bool routingMode)
{
  for (auto const & pass : GetPasses(screen.isPerspective(), routingMode))
    RenderPass(context, mng, screen, pass);
}

void Arrow3d::RenderPass(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                         ScreenBase const & screen, Pass const & pass)
{
  gpu::Arrow3dProgramParams params;
  auto [transform, normalTransform] = CalculateTransform(screen, pass, context->GetApiVersion());
  params.m_transform = std::move(transform);
  params.m_normalTransform = std::move(normalTransform);
  params.m_color = glsl::ToVec4(pass.m_color);
  params.m_texCoordFlipping = m_texCoordFlipping;

  auto gpuProgram = mng->GetProgram(pass.m_program);
  dp::MeshObject & mesh = pass.m_isShadowMesh ? *m_shadowMesh : m_arrowMesh;
  mesh.Render(context, gpuProgram, GetState(pass), mng->GetParamsSetter(), params);
}

Arrow3d::Stance Arrow3d::GetStanceOnGround(ScreenBase const & screen, double pixelsInUnit, double direction) const
{
  double const center = screen.GetGroundZ(m_position, direction);
  double const share = arrow3d::GetTiltShare(screen.GetRotationAngle());
  double const front = m_frontLength * pixelsInUnit;
  double const rear = m_rearLength * pixelsInUnit;
  double const side = m_halfWidth * pixelsInUnit;
  if (m_isFlat || front <= 0.0 || rear <= 0.0 || side <= 0.0)
    return {0.0f, 0.0f, static_cast<float>(center)};

  // Up is negative. A unit of the normalized z is half of the height of the viewport.
  double const pixelsInZ = 0.5 * screen.PixelRectIn3d().SizeY();
  double const maxGrade = arrow3d::kMaxGroundGrade * screen.GetHeightExaggeration() *
                          ScreenBase::CalculateHeightExaggeration(screen.GetScale());
  // From 0 for what is on the ground to 1 for a road in a tunnel or on a bridge.
  double const roadHeight = std::fabs(screen.GetGroundZ(m_position) - center) / screen.GetHeightToZ();
  double const roadShare = math::Clamp(roadHeight / arrow3d::kLevelRoadHeight, 0.0, 1.0);

  // How many pixels higher than the center the ground is so many pixels away.
  auto const getRise = [&](double angle, double pixels)
  {
    double const distance = pixels * screen.GetScale();
    m2::PointD const pt = m_position + m2::PointD(std::cos(angle) * distance, std::sin(angle) * distance);
    double const rise = (center - screen.GetGroundZ(pt, direction)) * pixelsInZ;
    return math::Clamp(rise, -maxGrade * pixels, maxGrade * pixels);
  };
  double frontRise = getRise(direction, front);
  double rearRise = getRise(direction + math::pi, rear);
  if (roadShare > 0.0)
  {
    // Tunnels and bridges are narrow: in a bend the ends are beside the road, where the mountain is. So the slope is
    // the one close to the center.
    double const cosLat = std::cos(math::DegToRad(mercator::YToLat(m_position.y)));
    double const pixelsInMetre = mercator::Bounds::kDegreesInMeter / (cosLat * screen.GetScale());
    double const nearby = std::max(arrow3d::kRoadSlopePixels * VisualParams::Instance().GetVisualScale(),
                                   arrow3d::kRoadSlopeMetres * pixelsInMetre);
    double const slope = (getRise(direction, nearby) - getRise(direction + math::pi, nearby)) / (2.0 * nearby);
    frontRise += (slope * front - frontRise) * roadShare;
    rearRise += (-slope * rear - rearRise) * roadShare;
  }
  double const rightRise = getRise(direction - math::pi2, side);
  double const leftRise = getRise(direction + math::pi2, side);

  // Not as steep as the ground where that is too much, see the limits. Beside a road in a tunnel or on a bridge there
  // is no ground at its height, so it does not lean there.
  double const maxPitch = arrow3d::GetMaxPitch(screen.GetRotationAngle());
  double const pitch = math::Clamp(std::atan(share * (frontRise - rearRise) / (front + rear)), -maxPitch, maxPitch);
  // The side is turned with the pitch.
  double const slope = share * (1.0 - roadShare) * (rightRise - leftRise) / (2.0 * side);
  double const roll = math::Clamp(std::atan(slope * std::cos(pitch)), -arrow3d::kMaxRoll, arrow3d::kMaxRoll);

  // In a hollow it stands on its ends, on a top on its middle. Zoomed out it is larger than the valleys, and the exact
  // place matters more.
  double const lift = std::max(0.0, (frontRise * rear + rearRise * front) / (front + rear)) /
                      ScreenBase::CalculateHeightExaggeration(screen.GetScale());
  return {static_cast<float>(pitch), static_cast<float>(roll), static_cast<float>(center - share * lift / pixelsInZ)};
}

std::pair<glsl::mat4, glsl::mat4> Arrow3d::CalculateTransform(ScreenBase const & screen, Pass const & pass,
                                                              dp::ApiVersion apiVersion) const
{
  double arrowScale = VisualParams::Instance().GetVisualScale() * arrow3d::kArrowSize * pass.m_scaleFactor;
  if (screen.isPerspective())
  {
    if (m_isFlat)
    {
      arrowScale *= GetFlatScale(screen.GetRotationAngle());
    }
    else
    {
      double const zoom = GetNormalizedZoomLevel(screen.GetScale(), arrow3d::kArrow3dMinZoom);
      arrowScale *= GetVolumeScale(screen.GetRotationAngle(), zoom);
    }
    // In pixels of the map plane at the marker, as the sizes below are. The flat arrow, wider than a car against
    // its length, by half of it.
    if (m_realLength > 0.0 && m_meshScale.y > 0.0f)
    {
      double const length = m_isFlat ? 0.5 * m_realLength : m_realLength;
      arrowScale = std::max(arrowScale, pass.m_scaleFactor * length / screen.GetScale() / m_meshScale.y);
    }
  }

  m2::PointD const pos = screen.GtoP(m_position);
  auto const dX = static_cast<float>(2.0 * pos.x / screen.PixelRect().SizeX() - 1.0);
  auto const dY = static_cast<float>(2.0 * pos.y / screen.PixelRect().SizeY() - 1.0);

  // The shadow stays on the map.
  bool const isShadow = pass.m_program == gpu::Program::Arrow3dShadow && !pass.m_isHalo;
  bool const isOnSlope = !m_isFlat && screen.isPerspective() && !isShadow;
  double const maxPitch = arrow3d::GetMaxPitch(screen.GetRotationAngle());
  auto pitch = static_cast<float>(
      isOnSlope ? math::Clamp(m_pitch * arrow3d::GetTiltShare(screen.GetRotationAngle()), -maxPitch, maxPitch) : 0.0);

  // On the 3D terrain the position is on the ground, or on the road it goes along: in a tunnel, on a bridge.
  Stance stance;
  bool const isOnTerrain = screen.GetHeightToZ() != 0.0;
  if (isOnTerrain)
  {
    // The outline and the halo are larger, but stand as the marker does.
    stance = GetStanceOnGround(screen, arrowScale / pass.m_scaleFactor * m_meshScale.y,
                               ang::AngleIn2PI(math::pi2 - m_azimuth));
    pitch = stance.m_pitch;
  }

  // From pixels of the map plane at the marker to the screen. The heights are in the same pixels as its length and
  // width.
  auto postProjectionScale = glm::vec3{2.0f / screen.PixelRect().SizeX(), 2.0f / screen.PixelRect().SizeY(), 1.0f};
  postProjectionScale.z = screen.isPerspective() ? postProjectionScale.y * screen.GetScale3d() : 0.1f;
  Placement placement;
  placement.m_transform = glm::translate(glm::mat4(1.0f), glm::vec3{dX, -dY, pass.m_dz + stance.m_z}) *
                          glm::scale(glm::mat4(1.0f), postProjectionScale);
  placement.m_heading = static_cast<float>(m_azimuth + screen.GetAngle());
  if (screen.isPerspective())
    placement.m_transform = glm::mat4(glm::make_mat4x4(screen.Pto3dMatrix().m_data)) * placement.m_transform;
  if (isOnSlope)
  {
    double const tilt = screen.GetRotationAngle();
    // The marker of a real size, in the chase view.
    // Less so when the map is seen through a long lens itself.
    float const lens = m_realLength > 0.0
                         ? std::max(1.0f, kRealSizeLens * static_cast<float>(std::tan(0.5 * screen.GetAngleFOV()) /
                                                                              std::tan(math::pi / 6.0)))
                         : 1.0f;
    switch (m_view)
    {
    case Arrow3dView::Camera:
      // Only its parts are sorted by the depth: keep it off the far plane of the map, which it stands on.
      placement.m_transform = glm::scale(glm::mat4(1.0f), glm::vec3{1.0f, 1.0f, 0.5f}) * placement.m_transform;
      break;
    case Arrow3dView::MapTilt:
      placement = GetPlacementAsInMiddle(screen, placement.m_transform, placement.m_heading, tilt, lens);
      break;
    case Arrow3dView::Low:
      placement = GetPlacementAsInMiddle(screen, placement.m_transform, placement.m_heading,
                                         arrow3d::GetLowViewAngle(tilt), lens);
      break;
    }

    // On a very tilted map the full lean would show the bottom of the marker.
    auto const eye = glm::normalize(glm::vec3(GetEye(placement.m_transform)));
    auto const leanShare = static_cast<float>(arrow3d::GetLeanShare(tilt, std::acos(math::Clamp(-eye.z, -1.0f, 1.0f))));
    pitch *= leanShare;
    stance.m_roll *= leanShare;
  }

  glm::quat const qx = glm::angleAxis(m_meshEulerAngles.x, glm::vec3{1.0f, 0.0f, 0.0f});
  glm::quat const qy = glm::angleAxis(m_meshEulerAngles.y, glm::vec3{0.0f, 1.0f, 0.0f});
  glm::quat qz = glm::angleAxis(placement.m_heading + m_meshEulerAngles.z, glm::vec3{0.0f, 0.0f, -1.0f});
  glm::quat const qPitch =
      glm::angleAxis(-pitch, glm::vec3{1.0f, 0.0f, 0.0f}) * glm::angleAxis(stance.m_roll, glm::vec3{0.0f, 1.0f, 0.0f});
  auto const rotationMatrix = glm::mat4_cast(qz * qPitch * qy * qx);

  // It turns around its center: lift the lower end back onto the map. The outline is larger, but goes up by the same.
  // On the 3D terrain its center is on the ground, and the ground never hides an end of it: it is drawn over the map.
  float const slopeLift = isOnTerrain ? 0.0f
                                      : (pitch > 0.0f ? m_rearLength : m_frontLength) * std::sin(std::fabs(pitch)) /
                                            static_cast<float>(pass.m_scaleFactor);

  qz = glm::angleAxis(static_cast<float>(m_meshEulerAngles.z), glm::vec3{0.0f, 0.0f, -1.0f});
  auto normalMatrix = glm::mat4_cast(qPitch * qz * qy * qx);
  auto const setEye = [&normalMatrix](glm::mat4 const & transform)
  {
    auto const eye = GetEye(transform);
    normalMatrix[3] = glm::vec4(glm::vec3(normalMatrix * glm::vec4(glm::vec3(eye), 0.0f)), eye.w);
  };

  auto const scaleMatrix = glm::scale(
      glm::mat4(1.0f), glm::vec3{arrowScale, arrowScale, screen.isPerspective() ? arrowScale : 1.0} * m_meshScale);

  auto const translationMatrix = glm::translate(glm::mat4(1.0f), m_meshOffset + glm::vec3{0.0f, 0.0f, -slopeLift});
  auto const liftMatrix = glm::translate(glm::mat4(1.0f), glm::vec3{0.0f, 0.0f, -pass.m_lift});

  auto modelTransform = placement.m_transform * scaleMatrix * translationMatrix * rotationMatrix * liftMatrix;
  setEye(modelTransform);
  if (!screen.isPerspective() && apiVersion == dp::ApiVersion::Metal)
  {
    modelTransform[3][2] = modelTransform[3][2] + 0.5f;
    modelTransform[2][2] = modelTransform[2][2] * 0.5f;
  }

  return std::make_pair(modelTransform, normalMatrix);
}
}  // namespace df

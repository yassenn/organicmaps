#include "drape_frontend/line_shape.hpp"

#include "drape_frontend/terrain/terrain_patch.hpp"

#include "shaders/programs.hpp"

#include "drape/attribute_provider.hpp"
#include "drape/batcher.hpp"
#include "drape/glsl_types.hpp"
#include "drape/support_manager.hpp"
#include "drape/texture_manager.hpp"
#include "drape/utils/vertex_decl.hpp"

#include "indexer/drawing_rule_def.hpp"
#include "indexer/scales.hpp"

#include <algorithm>
#include <cmath>
#include <utility>
#include <vector>

namespace df
{
namespace
{
class TextureCoordGenerator
{
public:
  explicit TextureCoordGenerator(dp::TextureManager::StippleRegion const & region)
    : m_region(region)
    , m_maskSize(m_region.GetMaskPixelSize())
  {}

  glsl::vec4 GetTexCoordsByDistance(float distance, bool isLeft) const
  {
    m2::RectF const & texRect = m_region.GetTexRect();
    return {distance / GetMaskLength(), texRect.minX(), texRect.SizeX(), isLeft ? texRect.minY() : texRect.maxY()};
  }

  uint32_t GetMaskLength() const { return m_maskSize.x; }

  dp::TextureManager::StippleRegion const & GetRegion() const { return m_region; }

private:
  dp::TextureManager::StippleRegion const m_region;
  m2::PointU const m_maskSize;
};

struct BaseBuilderParams
{
  dp::TextureManager::ColorRegion m_color;
  float m_pxHalfWidth;
  float m_depth;
  bool m_depthTestEnabled;
  DepthLayer m_depthLayer;
  dp::LineCap m_cap;
  dp::LineJoin m_join;
  LineViewParams::Sides m_sides = LineViewParams::Sides::None;
  float m_pxHalfCasingWidth = 0.0f;

  /// Optional rainbow mode: per-side color UV coords for a color strip texture.
  /// When m_hasRainbow is true, left vertices use m_colorCoordLeft and right use m_colorCoordRight.
  bool m_hasRainbow = false;
  ref_ptr<dp::Texture> m_rainbowTexture;
  glsl::vec2 m_colorCoordLeft;
  glsl::vec2 m_colorCoordRight;
};

template <typename TVertex>
class BaseLineBuilder : public LineShapeInfo
{
public:
  BaseLineBuilder(BaseBuilderParams const & params, size_t geomsSize, size_t joinsSize)
    : m_params(params)
    , m_colorCoord(glsl::ToVec2(params.m_color.GetTexRect().Center()))
    , m_colorCoordLeft(params.m_hasRainbow ? params.m_colorCoordLeft : m_colorCoord)
    , m_colorCoordRight(params.m_hasRainbow ? params.m_colorCoordRight : m_colorCoord)
  {
    m_geometry.reserve(geomsSize);
  }

  dp::BindingInfo const & GetBindingInfo() override { return TVertex::GetBindingInfo(); }

  ref_ptr<void> GetLineData() override { return make_ref(m_geometry.data()); }

  uint32_t GetLineSize() override { return static_cast<uint32_t>(m_geometry.size()); }

  //  ref_ptr<void> GetJoinData() override
  //  {
  //    return make_ref(m_joinGeom.data());
  //  }

  //  uint32_t GetJoinSize() override
  //  {
  //    return static_cast<uint32_t>(m_joinGeom.size());
  //  }

  float GetHalfWidth() { return m_params.m_pxHalfWidth; }

  dp::BindingInfo const & GetCapBindingInfo() override { return GetBindingInfo(); }

  dp::RenderState GetCapState() override { return GetState(); }

  ref_ptr<void> GetCapData() override { return ref_ptr<void>(); }

  uint32_t GetCapSize() override { return 0; }

  dp::RenderState GetSidesState() override { return GetState(); }

  ref_ptr<void> GetSidesData() override { return ref_ptr<void>(); }

  uint32_t GetSidesSize() override { return 0; }

  float GetSide(bool isLeft) const { return isLeft ? 1.0f : -1.0f; }

protected:
  using V = TVertex;
  using TGeometryBuffer = gpu::VBReservedSizeT<V>;

  TGeometryBuffer m_geometry;
  // TGeometryBuffer m_joinGeom;

  BaseBuilderParams m_params;
  glsl::vec2 const m_colorCoord;
  glsl::vec2 const m_colorCoordLeft;
  glsl::vec2 const m_colorCoordRight;
};

class SolidLineBuilder : public BaseLineBuilder<gpu::LineVertex>
{
  using TBase = BaseLineBuilder<gpu::LineVertex>;
  using TNormal = gpu::LineVertex::TNormal;

  struct CapVertex
  {
    using TPosition = gpu::LineVertex::TPosition;
    using TNormal = gpu::LineVertex::TNormal;
    using TTexCoord = gpu::LineVertex::TTexCoord;

    CapVertex() {}
    CapVertex(TPosition const & pos, TNormal const & normal, TTexCoord const & color)
      : m_position(pos)
      , m_normal(normal)
      , m_color(color)
    {}

    TPosition m_position;
    TNormal m_normal;
    TTexCoord m_color;
  };

  using TCapBuffer = gpu::VBUnknownSizeT<CapVertex>;

public:
  using BuilderParams = BaseBuilderParams;

  SolidLineBuilder(BuilderParams const & params, size_t pointsInSpline)
    : TBase(params, pointsInSpline * 2, (pointsInSpline - 2) * 8)
  {}

  dp::RenderState GetState() override
  {
    auto state = CreateRenderState(gpu::Program::Line, m_params.m_depthLayer);
    state.SetColorTexture(m_params.m_hasRainbow ? m_params.m_rainbowTexture : m_params.m_color.GetTexture());
    state.SetDepthTestEnabled(m_params.m_depthTestEnabled);
    return state;
  }

  dp::BindingInfo const & GetCapBindingInfo() override
  {
    ASSERT(!m_capGeometry.empty(), ());

    static std::unique_ptr<dp::BindingInfo> s_capInfo;
    if (s_capInfo == nullptr)
    {
      dp::BindingFiller<CapVertex> filler(3);
      filler.FillDecl<CapVertex::TPosition>("a_position");
      filler.FillDecl<CapVertex::TNormal>("a_normal");
      filler.FillDecl<CapVertex::TTexCoord>("a_colorTexCoords");

      s_capInfo.reset(new dp::BindingInfo(filler.m_info));
    }

    return *s_capInfo;
  }

  dp::RenderState GetCapState() override
  {
    ASSERT(!m_capGeometry.empty(), ());

    auto state = CreateRenderState(gpu::Program::CapJoin, m_params.m_depthLayer);
    state.SetDepthTestEnabled(m_params.m_depthTestEnabled);
    state.SetColorTexture(m_params.m_color.GetTexture());
    state.SetDepthFunction(dp::TestFunction::Less);
    return state;
  }

  ref_ptr<void> GetCapData() override { return make_ref<void>(m_capGeometry.data()); }

  uint32_t GetCapSize() override { return static_cast<uint32_t>(m_capGeometry.size()); }

  void SubmitVertex(glsl::vec3 const & pivot, glsl::vec2 const & normal, bool isLeft)
  {
    // The last one is the part that does not grow, see line.vsh.glsl.
    m_geometry.emplace_back(pivot, TNormal(GetHalfWidth() * normal, m_params.m_pxHalfCasingWidth),
                            isLeft ? m_colorCoordLeft : m_colorCoordRight);
  }

  void SubmitJoin(glsl::vec2 const & pos, glsl::vec2 const & tangent)
  {
    if (m_params.m_join == dp::RoundJoin)
      CreateRoundCap(pos, tangent);
  }

  void SubmitCap(glsl::vec2 const & pos, glsl::vec2 const & tangent)
  {
    if (m_params.m_cap != dp::ButtCap)
      CreateRoundCap(pos, tangent);
  }

  /// What is built at a part of a road, see road_side.vsh.glsl. The walls have no height on the ground. Their front is
  /// seen from the road when they go up, and from outside when they go down.
  void SubmitSides(glsl::vec2 const & p1, glsl::vec2 const & p2, glsl::vec2 const & leftNormal)
  {
    using Sides = LineViewParams::Sides;
    if (m_params.m_sides == Sides::None)
      return;
    glsl::vec2 const left = GetHalfWidth() * leftNormal;
    if (m_params.m_sides == Sides::Tunnel)
    {
      // What is around the camera when it or the car is in the tunnel. Its depth is made by the shader.
      SubmitSideQuad(p1, p2, 0.0f, {-left, RoomBottom}, {left, RoomBottom});
      // The walls have a bright panel, the roof two rows of lamps.
      SubmitSideQuad(p1, p2, 0.0f, {-left, RoomMiddle + kFloor}, {-left, RoomBottom + kFloor});
      SubmitSideQuad(p1, p2, 0.0f, {left, RoomBottom + kFloor}, {left, RoomMiddle + kFloor});
      SubmitSideQuad(p1, p2, 0.0f, {-left, RoomTop}, {-left, RoomMiddle});
      SubmitSideQuad(p1, p2, 0.0f, {left, RoomMiddle}, {left, RoomTop});
      SubmitSideQuad(p1, p2, 0.0f, {left, RoomTop}, {-left, RoomTop});
      ForEachRegularly(p1, p2, kLampDistance, [&](glsl::vec2 const & p, glsl::vec2 const & tangent)
      {
        glsl::vec2 const half = 0.5f * kLampLength * tangent;
        glsl::vec2 const outer = 0.55f * left;
        glsl::vec2 const inner = 0.45f * left;
        SubmitSideQuad(p - half, p + half, 0.0f, {outer, RoofLamp}, {inner, RoofLamp});
        SubmitSideQuad(p - half, p + half, 0.0f, {-inner, RoofLamp}, {-outer, RoofLamp});
      });
      return;
    }
    auto const submitWalls = [&](float depth, float atRoad, float away)
    {
      SubmitSideQuad(p1, p2, depth, {-left, away}, {-left, atRoad});
      SubmitSideQuad(p1, p2, depth, {left, atRoad}, {left, away});
    };
    // Seen from both sides, with a bright coping: so the rails of two roads beside each other can be told apart.
    auto const submitRails = [&](float depth)
    {
      submitWalls(depth, RailTop + kFloor, RailBottom);
      submitWalls(depth, RailTop, RailTop + kCoping);
      submitWalls(depth, RailBottom, RailTop + kFloor);
      submitWalls(depth, RailTop + kCoping, RailTop);
    };
    // Right over the line: a wall never covers its own road, but the joins of the road have corners that are not seen.
    float const depth = m_params.m_depth + kSideDepth;
    if (m_params.m_sides == Sides::Ramp)
    {
      submitWalls(depth, WallAtRoad, WallAtGround);
      submitRails(depth);
      // Over all roads on the ground, under the ones that are raised, see terrainRampDepth() in shaders_lib.glsl.
      float constexpr kUnderRamps = 0.6f * drule::kLayerPriorityRange - kUnderLayer;
      SubmitShadow(p1, p2, left, kUnderRamps);
      SubmitPiers(p1, p2, kPierDistance, kUnderRamps + kPierDepth);
      return;
    }
    float const layer = GetLayerDepth(m_params.m_depth);
    SubmitShadow(p1, p2, left, layer - kUnderLayer);
    SubmitPiers(p1, p2, kBridgePierDistance, layer - kUnderLayer + kPierDepth);
    float const railsDepth = layer + drule::kLayerPriorityRange - kUnderLayer;
    submitWalls(railsDepth, RailBottom + kFloor, BridgeBottom);
    submitRails(railsDepth);
  }

  void SubmitShadow(glsl::vec2 const & p1, glsl::vec2 const & p2, glsl::vec2 const & left, float depth)
  {
    SubmitSideQuad(p1, p2, depth, {-left, Shadow}, {left, Shadow});
    // Where the line turns there is a gap at the outer side, the inner one of the two is not drawn.
    if (m_isShadowBegun && left != m_shadowLeft)
    {
      // Not in the very middle, where there is no direction.
      float constexpr kMiddle = 0.01f;
      auto const add = [&](glsl::vec2 const & n1, glsl::vec2 const & n2, glsl::vec2 const & n3)
      {
        for (auto const & normal : {n1, n2, n3, n3})
          m_sides.emplace_back(glsl::vec3(p1, depth), TNormal(normal, Shadow), m_colorCoord);
      };
      add(kMiddle * left, m_shadowLeft, left);
      add(-kMiddle * left, -left, -m_shadowLeft);
    }
    m_isShadowBegun = true;
    m_shadowLeft = left;
  }

  /// A box across the road, under its middle.
  void SubmitPier(glsl::vec2 const & p, glsl::vec2 const & tangent, float depth)
  {
    glsl::vec2 const across = kPierWidth * GetHalfWidth() * glsl::vec2(-tangent.y, tangent.x);
    glsl::vec2 const along = kPierThickness * GetHalfWidth() * tangent;
    auto const face = [&](glsl::vec2 const & right, glsl::vec2 const & left, float light)
    {
      for (auto const point : {PierBottom, PierTop})
        for (auto const & normal : {right, left})
          m_sides.emplace_back(glsl::vec3(p, depth), TNormal(normal, point + light), m_colorCoord);
    };
    // The ones that are seen from the back are not drawn.
    face(-across - along, across - along, kFloor);
    face(across + along, -across + along, kFloor);
    face(across - along, across + along, 0.0f);
    face(-across + along, -across - along, 0.0f);
  }

  /// At the end |p| of a bridge: beside of what is under it.
  void SubmitBridgeEnd(glsl::vec2 const & p, glsl::vec2 const & tangent)
  {
    SubmitPier(p, tangent, GetLayerDepth(m_params.m_depth) - kUnderLayer + kPierDepth);
  }

  void SubmitPiers(glsl::vec2 const & p1, glsl::vec2 const & p2, float distance, float depth)
  {
    ForEachRegularly(p1, p2, distance,
                     [&](glsl::vec2 const & p, glsl::vec2 const & tangent) { SubmitPier(p, tangent, depth); });
  }

  /// Calls |fn| with the points at every |distance| of the line, |p1|, |p2| is its next part.
  template <typename Fn>
  void ForEachRegularly(glsl::vec2 const & p1, glsl::vec2 const & p2, float distance, Fn && fn)
  {
    float const length = glsl::length(p2 - p1);
    glsl::vec2 const tangent = (p2 - p1) / length;
    float at = m_toNext < 0.0f ? 0.5f * distance : m_toNext;
    for (; at < length; at += distance)
      fn(p1 + at * tangent, tangent);
    m_toNext = at - length;
  }

  /// The mouth of a tunnel at its end |p|, |tangent| goes into the tunnel.
  void SubmitMouth(glsl::vec2 const & p, glsl::vec2 const & tangent)
  {
    glsl::vec2 const left = GetHalfWidth() * glsl::vec2(-tangent.y, tangent.x);
    // Over the roads on the ground and the ones that lead into the tunnel, whatever its layer is, and under the
    // bridges.
    float constexpr depth = drule::kLayerPriorityRange - kUnderLayer;
    auto const submit = [&](SidePoint bottom, SidePoint top)
    {
      for (auto const point : {bottom, top})
        for (auto const & normal : {-left, left})
          m_sides.emplace_back(glsl::vec3(p, depth), TNormal(normal, point), m_colorCoord);
    };
    // One over the other: the frame, the dark, and what is seen of the inside.
    submit(FrameBottom, FrameTop);
    submit(MouthBottom, MouthTop);
    auto const add = [&](glsl::vec2 const & normal, float point)
    { m_sides.emplace_back(glsl::vec3(p, depth), TNormal(normal, point), m_colorCoord); };
    add(-left, NearBottom + kFloor);
    add(left, NearBottom + kFloor);
    add(-left, FarBottomRight + kFloor);
    add(left, FarBottomLeft + kFloor);
    add(-left, NearBottom);
    add(-left, FarBottomRight);
    add(-left, NearTop);
    add(-left, FarTopRight);
    add(left, FarBottomLeft);
    add(left, NearBottom);
    add(left, FarTopLeft);
    add(left, NearTop);
  }

  dp::RenderState GetSidesState() override
  {
    auto state = CreateRenderState(gpu::Program::RoadSide, m_params.m_depthLayer);
    state.SetColorTexture(m_params.m_color.GetTexture());
    state.SetDepthTestEnabled(m_params.m_depthTestEnabled);
    return state;
  }

  ref_ptr<void> GetSidesData() override { return make_ref<void>(m_sides.data()); }

  uint32_t GetSidesSize() override { return static_cast<uint32_t>(m_sides.size()); }

private:
  static float constexpr kSideDepth = 0.5f;
  // Over everything of a layer, and under the next one.
  static float constexpr kUnderLayer = 15.0f;
  // Over the shadow.
  static float constexpr kPierDepth = 5.0f;
  // About 40 metres in Morocco and Spain.
  static float constexpr kPierDistance = 0.00045f * kShapeCoordScalar;
  // Only a long bridge has some between its ends, a short one has what it crosses there.
  static float constexpr kBridgePierDistance = 0.0012f * kShapeCoordScalar;
  static float constexpr kLampDistance = 0.00008f * kShapeCoordScalar;
  static float constexpr kLampLength = 0.00005f * kShapeCoordScalar;
  // Of the half width of the road.
  static float constexpr kPierWidth = 0.6f;
  static float constexpr kPierThickness = 0.15f;

  /// Synchronized with road_side.vsh.glsl.
  enum SidePoint : uint8_t
  {
    WallAtRoad,
    WallAtGround,
    BridgeBottom,
    RailBottom,
    RailTop,
    Shadow,
    MouthBottom,
    MouthTop,
    FrameBottom,
    FrameTop,
    NearBottom,
    NearTop,
    FarBottomLeft,
    FarTopLeft,
    FarBottomRight,
    FarTopRight,
    PierBottom,
    PierTop,
    RoomBottom,
    RoomTop,
    RoomMiddle,
    RoofLamp
  };
  // Added to a point that has another brightness or height, what it means depends on the point.
  static float constexpr kFloor = 0.25f;
  // Added to the top of a rail for the lower edge of its coping.
  static float constexpr kCoping = 0.4f;

  static float GetLayerDepth(float depth)
  {
    float constexpr kRange = drule::kLayerPriorityRange;
    return std::floor(depth / kRange) * kRange;
  }

  using SideEdge = std::pair<glsl::vec2, float>;

  void SubmitSideQuad(glsl::vec2 const & p1, glsl::vec2 const & p2, float depth, SideEdge const & right,
                      SideEdge const & left)
  {
    // A little over the ends: where a tile ends, the next one begins with a rounding of its own. Not the shadow: it
    // would be twice as dark there.
    glsl::vec2 const over = (left.second == Shadow ? 0.0f : 0.005f) * (p2 - p1);
    for (auto const & p : {p1 - over, p2 + over})
      for (auto const & edge : {right, left})
        m_sides.emplace_back(glsl::vec3(p, depth), TNormal(edge.first, edge.second), m_colorCoord);
  }

  void CreateRoundCap(glsl::vec2 const & pos, glsl::vec2 const & tangent)
  {
    // Here we use an equilateral triangle to render circle (incircle of a triangle).
    static float const kSqrt3 = sqrt(3.0f);
    float const radius = GetHalfWidth();
    // The radius that grows with the map: not the one of the casing around it. With the direction of the line, for its
    // height on the 3D terrain: see circle.vsh.glsl.
    float const growingRadius = radius - m_params.m_pxHalfCasingWidth;
    float constexpr kDirectionStep = 1024.0f;
    ASSERT_LESS(growingRadius, kDirectionStep, ());
    float const z = growingRadius + kDirectionStep * (1.0f + std::floor(static_cast<float>(TerrainPatch::ToDirection(
                                                                 std::atan2(tangent.y, tangent.x)))));

    m_capGeometry.emplace_back(CapVertex::TPosition(pos, m_params.m_depth),
                               CapVertex::TNormal(-radius * kSqrt3, -radius, z), CapVertex::TTexCoord(m_colorCoord));
    m_capGeometry.emplace_back(CapVertex::TPosition(pos, m_params.m_depth),
                               CapVertex::TNormal(radius * kSqrt3, -radius, z), CapVertex::TTexCoord(m_colorCoord));
    m_capGeometry.emplace_back(CapVertex::TPosition(pos, m_params.m_depth), CapVertex::TNormal(0, 2.0f * radius, z),
                               CapVertex::TTexCoord(m_colorCoord));
  }

private:
  TCapBuffer m_capGeometry;
  gpu::VBUnknownSizeT<gpu::LineVertex> m_sides;
  // To the next pier or lamp, negative before the first one.
  float m_toNext = -1.0f;
  // The one of the last part of the line.
  glsl::vec2 m_shadowLeft{0.0f, 0.0f};
  bool m_isShadowBegun = false;
};

class SimpleSolidLineBuilder : public BaseLineBuilder<gpu::AreaVertex>
{
  using TBase = BaseLineBuilder<gpu::AreaVertex>;

public:
  using BuilderParams = BaseBuilderParams;

  SimpleSolidLineBuilder(BuilderParams const & params, size_t pointsInSpline, int lineWidth)
    : TBase(params, pointsInSpline, 0)
    , m_lineWidth(lineWidth)
  {}

  dp::RenderState GetState() override
  {
    auto state = CreateRenderState(gpu::Program::AreaOutline, m_params.m_depthLayer);
    state.SetDepthTestEnabled(m_params.m_depthTestEnabled);
    state.SetColorTexture(m_params.m_color.GetTexture());
    state.SetDrawAsLine(true);
    state.SetLineWidth(m_lineWidth);
    return state;
  }

  void SubmitVertex(glsl::vec3 const & pivot) { m_geometry.emplace_back(pivot, m_colorCoord); }

private:
  int m_lineWidth;
};

class DashedLineBuilder : public BaseLineBuilder<gpu::DashedLineVertex>
{
  using TBase = BaseLineBuilder<gpu::DashedLineVertex>;
  using TNormal = gpu::LineVertex::TNormal;

public:
  struct BuilderParams : BaseBuilderParams
  {
    dp::TextureManager::StippleRegion m_stipple;
    float m_baseGtoP;
  };

  DashedLineBuilder(BuilderParams const & params, size_t pointsInSpline)
    : TBase(params, pointsInSpline * 8, (pointsInSpline - 2) * 8)
    , m_texCoordGen(params.m_stipple)
    , m_baseGtoPScale(params.m_baseGtoP)
  {}

  float GetMaskLengthG() const { return m_texCoordGen.GetMaskLength() / m_baseGtoPScale; }

  dp::RenderState GetState() override
  {
    auto state = CreateRenderState(gpu::Program::DashedLine, m_params.m_depthLayer);
    state.SetDepthTestEnabled(m_params.m_depthTestEnabled);
    state.SetColorTexture(m_params.m_hasRainbow ? m_params.m_rainbowTexture : m_params.m_color.GetTexture());
    state.SetMaskTexture(m_texCoordGen.GetRegion().GetTexture());
    return state;
  }

  void SubmitVertex(glsl::vec3 const & pivot, glsl::vec2 const & normal, bool isLeft, float offsetFromStart)
  {
    float const halfWidth = GetHalfWidth();
    m_geometry.emplace_back(pivot, TNormal(halfWidth * normal, halfWidth * GetSide(isLeft)),
                            isLeft ? m_colorCoordLeft : m_colorCoordRight,
                            m_texCoordGen.GetTexCoordsByDistance(offsetFromStart, isLeft));
  }

private:
  TextureCoordGenerator m_texCoordGen;
  float const m_baseGtoPScale;
};
}  // namespace

LineShape::LineShape(m2::SharedSpline const & spline, LineViewParams const & params)
  : m_params(params)
  , m_spline(spline)
  , m_isSimple(false)
{
  ASSERT_GREATER(m_spline->GetPath().size(), 1, ());
}

template <typename TBuilder>
void LineShape::Construct(TBuilder & builder) const
{
  ASSERT(false, ("No implementation"));
}

template <class FnT>
void LineShape::ForEachSplineSection(FnT && fn) const
{
  std::vector<m2::PointD> const & path = m_spline->GetPath();
  ASSERT(!path.empty(), ());
  size_t const sz = path.size() - 1;

  for (size_t i = 0, j = 1; j <= sz; ++j)
  {
    /// @todo Make this kind of filtration in Spline?
    if (path[i].EqualDxDy(path[j], kMwmPointAccuracy) && j < sz)
      continue;

    std::pair<m2::PointD, double> tanlen;
    if (j == i + 1)
    {
      // Fast path - take calculated tangent and length.
      tanlen = m_spline->GetTangentAndLength(i);
    }
    else
    {
      tanlen.first = path[j] - path[i];
      tanlen.second = tanlen.first.Length();
      tanlen.first = tanlen.first / tanlen.second;
    }

    glsl::vec2 const tangent = glsl::ToVec2(tanlen.first);

    fn(ToShapeVertex2(path[i]), ToShapeVertex2(path[j]), tangent, tanlen.second, {-tangent.y, tangent.x},
       {tangent.y, -tangent.x}, (i == 0 ? 0x1 : 0) + (j == sz ? 0x2 : 0));

    i = j;
  }
}

// Specialization optimized for dashed lines.
template <>
void LineShape::Construct<DashedLineBuilder>(DashedLineBuilder & builder) const
{
  float constexpr toShapeFactor = kShapeCoordScalar;  // the same as in ToShapeVertex2

  // Each segment should lie in pattern mask according to the "longest" possible pixel length in current tile.
  // Since, we calculate vertices once, usually for the "smallest" tile scale, need to apply divide factor here.
  // In other words, if m_baseGtoPScale = Scale(tileLevel), we should use Scale(tileLevel + 1) to calculate
  // 'maskLengthG'.
  /// @todo Logically, the factor should be 2, but drawing artifacts are still present at higher visual scales.
  /// Use 3 for the best quality, but need to review here, probably I missed something.
  float const maskLengthG = builder.GetMaskLengthG() / 3;

  float offset = 0;
  ForEachSplineSection([&](glsl::vec2 const & p1, glsl::vec2 const & p2, glsl::vec2 const & tangent, float toDraw,
                           glsl::vec2 const & leftNormal, glsl::vec2 const & rightNormal, int)
  {
    glsl::vec2 currPivot = p1;
    do
    {
      glsl::vec2 nextPivot;
      float nextOffset = offset + toDraw;
      if (maskLengthG >= nextOffset)
      {
        // Fast lane, where most of segments, that fit into mask, should draw.
        nextPivot = p2;
        toDraw = 0;
      }
      else
      {
        // Break path section here.
        float const len = maskLengthG - offset;
        ASSERT_GREATER(len, 0, ());
        nextPivot = currPivot + tangent * (len * toShapeFactor);

        nextOffset = maskLengthG;
        toDraw -= len;
      }

      builder.SubmitVertex({currPivot, m_params.m_depth}, rightNormal, false /* isLeft */, offset);
      builder.SubmitVertex({currPivot, m_params.m_depth}, leftNormal, true /* isLeft */, offset);
      builder.SubmitVertex({nextPivot, m_params.m_depth}, rightNormal, false /* isLeft */, nextOffset);
      builder.SubmitVertex({nextPivot, m_params.m_depth}, leftNormal, true /* isLeft */, nextOffset);

      currPivot = nextPivot;
      offset = nextOffset;
      if (offset >= maskLengthG)
        offset = 0;
    }
    while (toDraw > 0);
  });
}

// Specialization optimized for solid lines.
template <>
void LineShape::Construct<SolidLineBuilder>(SolidLineBuilder & builder) const
{
  // Skip joins generation for thin lines.
  bool const generateJoins = builder.GetHalfWidth() > 2.5f;

  ForEachSplineSection([&](glsl::vec2 const & p1, glsl::vec2 const & p2, glsl::vec2 const & tangent, double length,
                           glsl::vec2 const & leftNormal, glsl::vec2 const & rightNormal, int flag)
  {
    int const parts = m_params.m_maxPartLength > 0.0
                        ? std::max(1, static_cast<int>(std::ceil(length / m_params.m_maxPartLength)))
                        : 1;
    glsl::vec2 begin = p1;
    for (int i = 1; i <= parts; ++i)
    {
      glsl::vec2 const end = i == parts ? p2 : p1 + (p2 - p1) * (static_cast<float>(i) / parts);
      builder.SubmitVertex({begin, m_params.m_depth}, rightNormal, false /* isLeft */);
      builder.SubmitVertex({begin, m_params.m_depth}, leftNormal, true /* isLeft */);
      builder.SubmitVertex({end, m_params.m_depth}, rightNormal, false /* isLeft */);
      builder.SubmitVertex({end, m_params.m_depth}, leftNormal, true /* isLeft */);
      builder.SubmitSides(begin, end, leftNormal);
      begin = end;
    }

    auto const submitEnd = [&](glsl::vec2 const & p, glsl::vec2 const & inward)
    {
      if (m_params.m_sides == LineViewParams::Sides::Bridge)
        builder.SubmitBridgeEnd(p, inward);
      else
        builder.SubmitMouth(p, inward);
    };
    if ((flag & 0x1) && m_params.m_hasFirstEnd)
      submitEnd(p1, tangent);
    if ((flag & 0x2) && m_params.m_hasLastEnd)
      submitEnd(p2, -tangent);

    // Generate joins.
    if (flag & 0x1)  // p1 - first point
      builder.SubmitCap(p1, tangent);
    if (flag & 0x2)  // p2 - last point
      builder.SubmitCap(p2, tangent);
    else if (generateJoins)  // p2 - middle point
      builder.SubmitJoin(p2, tangent);
  });
}

// Specialization optimized for simple solid lines.
template <>
void LineShape::Construct<SimpleSolidLineBuilder>(SimpleSolidLineBuilder & builder) const
{
  std::vector<m2::PointD> const & path = m_spline->GetPath();
  ASSERT_GREATER(path.size(), 1, ());

  // Build geometry.
  for (m2::PointD const & pt : path)
    builder.SubmitVertex(glsl::vec3(ToShapeVertex2(pt), m_params.m_depth));
}

bool LineShape::CanBeSimplified(int & lineWidth) const
{
  // Disable simplification for world map.
  if (m_params.m_zoomLevel > 0 && m_params.m_zoomLevel <= scales::GetUpperCountryScale())
    return false;

  float const width = std::min(2.5f, dp::SupportManager::Instance().GetMaxLineWidth());
  if (m_params.m_width <= width)
  {
    lineWidth = std::max(1, static_cast<int>(m_params.m_width));
    return true;
  }

  lineWidth = 1;
  return false;
}

void LineShape::Prepare(ref_ptr<dp::TextureManager> textures) const
{
  auto commonParamsBuilder = [this, textures](BaseBuilderParams & p)
  {
    dp::TextureManager::ColorRegion colorRegion;
    textures->GetColorRegion(m_params.m_color, colorRegion);

    p.m_cap = m_params.m_cap;
    p.m_color = colorRegion;
    p.m_depthTestEnabled = m_params.m_depthTestEnabled;
    p.m_depth = m_params.m_depth;
    p.m_depthLayer = m_params.m_depthLayer;
    p.m_join = m_params.m_join;
    p.m_pxHalfWidth = m_params.m_width / 2;
    p.m_sides = m_params.m_sides;
    p.m_pxHalfCasingWidth = m_params.m_casingWidth / 2;

    if (!m_params.m_rainbowColors.empty())
    {
      if (auto const rainbow = textures->GetRainbowRegion(m_params.m_rainbowColors))
      {
        p.m_hasRainbow = true;
        p.m_rainbowTexture = rainbow->m_texture;
        p.m_colorCoordLeft = rainbow->m_uvLeft;
        p.m_colorCoordRight = rainbow->m_uvRight;
      }
      // else: atlas full, fall back to single m_color.
    }
  };

  bool const hasRainbow = !m_params.m_rainbowColors.empty();

  // Rainbow lines must use the DashedLine program because the solid Line program samples color
  // per-vertex (VTF), which blends colors instead of producing crisp stripes. The DashedLine
  // program always samples per-fragment. For solid rainbow lines, use a fully-opaque stipple mask.
  dp::PenPatternT pattern = m_params.m_pattern;
  if (hasRainbow && pattern.empty())
    pattern = {2};  // Single 2px dash, no gap = fully opaque mask.

  if (pattern.empty())
  {
    int lineWidth = 1;
    m_isSimple = CanBeSimplified(lineWidth);
    if (m_isSimple)
    {
      SimpleSolidLineBuilder::BuilderParams p;
      commonParamsBuilder(p);

      auto builder = std::make_unique<SimpleSolidLineBuilder>(p, m_spline->GetPath().size(), lineWidth);
      Construct<SimpleSolidLineBuilder>(*builder);
      m_lineShapeInfo = std::move(builder);
    }
    else
    {
      SolidLineBuilder::BuilderParams p;
      commonParamsBuilder(p);

      auto builder = std::make_unique<SolidLineBuilder>(p, m_spline->GetPath().size());
      Construct<SolidLineBuilder>(*builder);
      m_lineShapeInfo = std::move(builder);
    }
  }
  else
  {
    dp::TextureManager::StippleRegion maskRegion;
    textures->GetStippleRegion(pattern, maskRegion);

    DashedLineBuilder::BuilderParams p;
    commonParamsBuilder(p);
    p.m_stipple = maskRegion;
    p.m_baseGtoP = static_cast<float>(m_params.m_baseGtoPScale);

    auto builder = std::make_unique<DashedLineBuilder>(p, m_spline->GetPath().size());
    Construct<DashedLineBuilder>(*builder);
    m_lineShapeInfo = std::move(builder);
  }
}

void LineShape::Draw(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::Batcher> batcher,
                     ref_ptr<dp::TextureManager> textures) const
{
  if (!m_lineShapeInfo)
    Prepare(textures);

  ASSERT(m_lineShapeInfo != nullptr, ());
  dp::RenderState state = m_lineShapeInfo->GetState();
  dp::AttributeProvider provider(1, m_lineShapeInfo->GetLineSize());
  provider.InitStream(0, m_lineShapeInfo->GetBindingInfo(), m_lineShapeInfo->GetLineData());
  if (!m_isSimple)
  {
    batcher->InsertListOfStrip(context, state, make_ref(&provider), dp::Batcher::VertexPerQuad);

    // Not used, keep comment for possible usage. LineJoin::RoundJoin is processed as _Cap_.
    //    uint32_t const joinSize = m_lineShapeInfo->GetJoinSize();
    //    if (joinSize > 0)
    //    {
    //      dp::AttributeProvider joinsProvider(1, joinSize);
    //      joinsProvider.InitStream(0, m_lineShapeInfo->GetBindingInfo(), m_lineShapeInfo->GetJoinData());
    //      batcher->InsertTriangleList(context, state, make_ref(&joinsProvider));
    //    }

    uint32_t const capSize = m_lineShapeInfo->GetCapSize();
    if (capSize > 0)
    {
      dp::AttributeProvider capProvider(1, capSize);
      capProvider.InitStream(0, m_lineShapeInfo->GetCapBindingInfo(), m_lineShapeInfo->GetCapData());
      batcher->InsertTriangleList(context, m_lineShapeInfo->GetCapState(), make_ref(&capProvider));
    }

    // There is no 3D terrain with Metal.
    uint32_t const sidesSize = m_lineShapeInfo->GetSidesSize();
    if (sidesSize > 0 && context->GetApiVersion() != dp::ApiVersion::Metal)
    {
      dp::AttributeProvider sidesProvider(1, sidesSize);
      sidesProvider.InitStream(0, m_lineShapeInfo->GetBindingInfo(), m_lineShapeInfo->GetSidesData());
      batcher->InsertListOfStrip(context, m_lineShapeInfo->GetSidesState(), make_ref(&sidesProvider),
                                 dp::Batcher::VertexPerQuad);
    }
  }
  else
  {
    batcher->InsertLineStrip(context, state, make_ref(&provider));
  }
}
}  // namespace df

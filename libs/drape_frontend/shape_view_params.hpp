#pragma once

#include "drape_frontend/render_state_extension.hpp"

#include "drape/color.hpp"
#include "drape/drape_global.hpp"
#include "drape/rainbow_colors.hpp"
#include "drape/stipple_pen_resource.hpp"  // for PenPatternT

#include "kml/type_utils.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/point2d.hpp"

#include <limits>
#include <string>

namespace df
{
double constexpr kShapeCoordScalar = 1000;
int constexpr kBuildingOutlineSize = 16;
uint32_t constexpr kStartUserMarkOverlayIndex = 1000;

struct CommonViewParams
{
  DepthLayer m_depthLayer = DepthLayer::GeometryLayer;
  float m_depth = 0;
  bool m_depthTestEnabled = true;
  int m_minVisibleScale = 0;
  uint8_t m_rank = 0;
  m2::PointD m_tileCenter;
};

enum class SpecialDisplacement : uint8_t
{
  None,
  UserMark,
  SpecialModeUserMark,
};

struct CommonOverlayViewParams : public CommonViewParams
{
  SpecialDisplacement m_specialDisplacement = SpecialDisplacement::None;
  uint16_t m_specialPriority = std::numeric_limits<uint16_t>::max();
  uint8_t m_startOverlayRank = 0;

  FeatureID m_featureId;
  kml::MarkId m_markId = kml::kInvalidMarkId;
};

struct PoiSymbolViewParams : CommonOverlayViewParams
{
  std::string m_symbolName;
  uint32_t m_extendingSize = 0;
  float m_posZ = 0;
  bool m_hasArea = false;
  bool m_prioritized = false;
  std::string m_maskColor;
  dp::Anchor m_anchor = dp::Center;
  m2::PointF m_offset{0, 0};

  // If greater then actual width of the symbol then symbol splitted at horz center and
  // extended horizontally using texture coordinates taken at split line.
  // If less or equal, then ignored.
  float m_pixelWidth = 0;
};

struct AreaViewParams : CommonViewParams
{
  dp::Color m_color;
  dp::Color m_outlineColor = dp::Color::Transparent();
  float m_minPosZ = 0;
  float m_posZ = 0;
  bool m_is3D = false;
  std::string_view m_areaPattern;  // analytic pattern key (hatch or solid-fill), empty for a plain fill
  double m_baseGtoPScale = 1.0;
};

struct LineViewParams : CommonViewParams
{
  dp::Color m_color;
  float m_width = 0;
  /// @todo Consider set defaults like RoundCap, RoundJoin?
  dp::LineCap m_cap;
  dp::LineJoin m_join;
  dp::PenPatternT m_pattern;
  double m_baseGtoPScale = 1.0;
  int m_zoomLevel = -1;

  /// Parts of a solid line are at most so long, in mercator: for the ramps of the 3D terrain. 0 for no limit.
  double m_maxPartLength = 0.0;
  /// What is built around the road where it is not on the ground.
  enum class Sides : uint8_t
  {
    None,
    Ramp,    // Walls from the edges to the ground, up or down.
    Bridge,  // The bridge itself, its rails, and its shadow.
    Tunnel   // The mouths.
  };
  Sides m_sides = Sides::None;
  /// Of a tunnel or a bridge: whether it ends where the line does. A line also ends at the border of a tile.
  bool m_hasFirstEnd = false;
  bool m_hasLastEnd = false;
  /// How much of the width of a solid line is what goes around the line over it: it does not grow with the map.
  float m_casingWidth = 0.0f;

  /// Optional rainbow mode: colors for a multi-stripe overlay.
  /// When non-empty, LineShape allocates a color strip texture in Prepare().
  dp::RainbowColors m_rainbowColors;
};

struct TextViewParams : CommonOverlayViewParams
{
  dp::TitleDecl m_titleDecl;
  bool m_hasArea = false;
  bool m_createdByEditor = false;
  uint32_t m_extendingSize = 0;
  float m_posZ = 0;
  bool m_limitedText = false;
  m2::PointF m_limits{0, 0};
};

struct PathTextViewParams : CommonOverlayViewParams
{
  dp::FontDecl m_textFont;
  std::string m_mainText;
  std::string m_auxText;
  double m_baseGtoPScale = 1.0;
  // StringUtf8Multilang code of m_mainText for HarfBuzz `locl` shaping. The concatenated
  // "main + aux" path-text is shaped under this single tag (aux is the minority case and
  // typically shares main's script). kUnsupportedLanguageCode means "no locl hint".
  int8_t m_lang = StringUtf8Multilang::kUnsupportedLanguageCode;

  std::string ConcatRenderText() const
  {
    if (!m_auxText.empty())
    {
      if (m_mainText.size() > m_auxText.size())
      {
        if (m_mainText.find(m_auxText) != std::string::npos)
          return m_mainText;
      }
      else
      {
        if (m_auxText.find(m_mainText) != std::string::npos)
          return m_auxText;
      }
      return m_mainText + "   " + m_auxText;
    }
    return m_mainText;
  }
};

struct PathSymbolViewParams : CommonViewParams
{
  std::string m_symbolName;
  float m_offset = 0;
  float m_step = 0;
  double m_baseGtoPScale = 1.0;
};

struct ColoredSymbolViewParams : CommonOverlayViewParams
{
  enum class Shape
  {
    Rectangle,
    Circle,
    RoundedRectangle
  };

  Shape m_shape = Shape::Circle;
  dp::Anchor m_anchor = dp::Center;
  dp::Color m_color;
  dp::Color m_outlineColor;
  float m_radiusInPixels = 0;
  m2::PointF m_sizeInPixels{0, 0};
  float m_outlineWidth = 0;
  m2::PointF m_offset{0, 0};
  // RoundedRectangle only: draw a triangular tail pointing from the body's nearest edge
  // back to the pivot (i.e., the tail tip lands at -m_offset in body-local coords).
  bool m_drawTail = false;
};
}  // namespace df

#pragma once

#include "geometry/any_rect2d.hpp"
#include "geometry/height_field.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include "base/matrix.hpp"

#include <array>
#include <memory>
#include <optional>

class ScreenBase
{
public:
  using MatrixT = math::Matrix<double, 3, 3>;
  using Matrix3dT = math::Matrix<double, 4, 4>;
  using Vector3dT = math::Matrix<double, 1, 4>;

  ScreenBase();
  ScreenBase(m2::RectI const & pxRect, m2::AnyRectD const & glbRect);
  ScreenBase(ScreenBase const & s, m2::PointD const & org, double scale, double angle);

  void SetFromRect(m2::AnyRectD const & rect);

  void SetFromParams(m2::PointD const & org, double angle, double scale);
  void SetFromRects(m2::AnyRectD const & glbRect, m2::RectD const & pxRect);
  void SetOrg(m2::PointD const & p);

  void Move(double dx, double dy);
  void MoveG(m2::PointD const & p);

  /// scale global rect
  void Scale(double scale);
  void Rotate(double angle);

  void OnSize(m2::RectI const & r);
  void OnSize(int x0, int y0, int w, int h);

  double GetScale() const
  {
    ASSERT_GREATER(m_Scale, 0.0, ());
    return m_Scale;
  }
  void SetScale(double scale);

  double GetAngle() const { return m_Angle.val(); }
  ang::AngleD GetAngleD() const { return m_Angle; }
  void SetAngle(double angle);

  m2::PointD const & GetOrg() const { return m_Org; }

  int GetWidth() const;
  int GetHeight() const;

  m2::PointD GtoP(m2::PointD const & pt) const { return pt * m_GtoP; }

  m2::PointD PtoG(m2::PointD const & pt) const { return pt * m_PtoG; }

  void GtoP(m2::RectD const & gr, m2::RectD & sr) const;
  void PtoG(m2::RectD const & pr, m2::RectD & gr) const;

  void MatchGandP3d(m2::PointD const & g, m2::PointD const & p3d);

  /// @return Global point in the center of the viewport. GlobalRect().Center() is another point if the map is tilted.
  m2::PointD GetViewportCenter() const;

  m2::AnyRectD GetTouchRect(m2::PointD const & pixPoint, double const pxWidth, double const pxHeight) const;

  MatrixT const & GtoPMatrix() const { return m_GtoP; }
  MatrixT const & PtoGMatrix() const { return m_PtoG; }

  m2::RectD const & PixelRect() const { return m_PixelRect; }
  m2::AnyRectD const & GlobalRect() const { return m_GlobalRect; }
  m2::RectD const & ClipRect() const { return m_ClipRect; }

  void ApplyPerspective(double currentRotationAngle, double maxRotationAngle, double angleFOV);
  void ResetPerspective();

  void SetRotationAngle(double rotationAngle);
  double GetRotationAngle() const { return m_3dAngleX; }
  double GetMaxRotationAngle() const { return m_3dMaxAngleX; }
  double GetAngleFOV() const { return m_3dFOV; }
  double GetScale3d() const { return m_3dScale; }
  /// The scale of the heights of what stands on the map, the buildings first of all, into the normalized z.
  double GetZScale() const;
  /// How many times higher than they are the buildings are drawn, 1 by default.
  void SetBuildingsScale(double scale) { m_buildingsScale = scale; }
  double GetBuildingsScale() const { return m_buildingsScale; }

  double GetDepth3d() const { return m_3dFarZ - m_3dNearZ; }

  m2::PointD P3dtoP(m2::PointD const & pt) const;
  m2::PointD P3dtoP(m2::PointD const & pt, double ptZ) const;

  /// @name Heights of the ground: the 3D terrain.
  /// With heights and a perspective, PtoP3d() puts every point on the ground, as the shaders do, see
  /// drape_frontend/terrain. The ground under the anchor stays in the map plane, so the map plane, which all the
  /// other methods keep working with (the gestures and the animations too), is the right one there.
  /// @{
  void SetHeights(std::shared_ptr<m2::HeightField const> heights, double exaggeration);
  std::shared_ptr<m2::HeightField const> const & GetHeights() const { return m_heights; }
  double GetHeightExaggeration() const { return m_heightExaggeration; }
  /// @param viewportPixel Where the anchor is seen, the center of the viewport when not set.
  /// @param isOnRoad The anchor follows what moves up the screen, a tunnel or a bridge included.
  void SetHeightAnchor(std::optional<m2::PointD> const & viewportPixel, bool isOnRoad);
  /// Height of the anchor in metres above the sea.
  double GetRefHeight() const { return m_refHeight; }
  /// Normalized z, as in Pto3dMatrix(), in a metre of height. 0 on the flat map and without heights.
  double GetHeightToZ() const { return m_heightToZ; }
  /// @return Normalized z of the ground, or of what goes in |direction| (see m2::HeightField), at the mercator
  /// point. Negative is up.
  double GetGroundZ(m2::PointD const & globalPt, double direction = m2::HeightField::kGround) const;
  /// @return Mercator point of the ground, that is seen in the pixel of the viewport.
  m2::PointD P3dtoG(m2::PointD const & pt) const;

  /// The ground is never drawn closer to the camera than this, in normalized z: a mountain above a tunnel would
  /// reach the camera. Synchronized with kTerrainMaxRise in shaders_lib.glsl.
  static double constexpr kMaxGroundRise = 0.75;
  /// How many times higher than it is the ground is drawn, more on the zoomed out map, where it would be flat.
  static double CalculateHeightExaggeration(double scale);
  /// @}

  Matrix3dT const & Pto3dMatrix() const { return m_Pto3d; }
  bool isPerspective() const { return m_isPerspective; }
  bool isAutoPerspective() const { return m_isAutoPerspective; }
  void SetAutoPerspective(bool isAutoPerspective);

  /// The automatic angle is a mix of two angles that depend on the scale: CalculateAutoPerspectiveAngle(), which is
  /// flat from GetStartPerspectiveScale() on, and the one for driving, CalculateDrivingTiltLimit(), which is not.
  /// Both shares are 0 on the flat map, and a gradual change of them gives a smooth way from one look to another.
  /// Like the methods below it keeps GetOrg().
  struct TiltShares
  {
    double m_close = 0.0;
    double m_driving = 0.0;
    /// The share of the chase view, CalculateChaseTilt(): from behind the position on a close map.
    double m_chase = 0.0;

    bool operator==(TiltShares const &) const = default;
  };
  void SetAutoTilt(TiltShares const & tilt);
  TiltShares GetAutoTilt() const { return m_isAutoPerspective ? m_autoTilt : TiltShares(); }

  /// @name Manual tilt.
  /// The angle the user asked for. While it is set, it wins over the automatic perspective. The angle in use is never
  /// above CalculateManualTiltLimit(), so the map flattens when zooming out and tilts again when zooming in.
  /// These methods keep GetOrg(), so the caller has to keep the needed point in place (see MatchGandP3d).
  /// @{
  bool HasManualTilt() const { return m_manualTilt >= 0.0; }
  double GetManualTilt() const { return m_manualTilt; }
  void SetManualTilt(double angle);
  /// Goes back to the automatic perspective if it is on, to the flat map otherwise.
  void ResetManualTilt();

  static double GetMaxManualTilt();
  /// The field of view at the scale: narrower in the chase view, which looks through a long lens from far behind.
  double CalculateFOV(double scale) const;
  /// How much of the chase view the view at the scale is, from 0 to 1: by the share of it and by how close the map
  /// is. Its lens, heights and widths of the lines come with it.
  double GetChaseCloseness(double scale) const;
  double GetChaseCloseness() const { return GetChaseCloseness(m_Scale); }
  /// The angle of the chase view: the lowest without the sky.
  static double GetChaseTilt();
  /// The tilt of the chase view at the scale: GetChaseTilt() on a close map, the one for driving on a farther one.
  static double CalculateChaseTilt(double scale);
  static double CalculateManualTiltLimit(double scale);
  /// The limit of the automatic angle for driving: not as low as by hand, the far end of the map stays far.
  static double CalculateDrivingTiltLimit(double scale);
  /// @}

  /// @return Global rect of the flat screen with the same scale, angle and point in the center of the viewport.
  m2::AnyRectD GetFlatGlobalRect() const;

  bool IsReverseProjection3d(m2::PointD const & pt) const;

  m2::PointD PtoP3d(m2::PointD const & pt) const;
  m2::PointD PtoP3d(m2::PointD const & pt, double ptZ) const;

  m2::RectD const & PixelRectIn3d() const { return m_ViewportRect; }

  /// The height of the upper part of PixelRectIn3d() where the map is not seen: a low view looks over its end.
  /// 0 when the map fills the viewport.
  double GetSkyHeight() const;
  /// How far the map is drawn in a tilted view, in the distances of its nearest part, the lower side of the
  /// viewport. The plane of the map (PixelRect(), ClipRect()) is smaller: it is for what is near.
  /// kFarDepth is the least: a view from close over the ground, where that would be a few hundred metres, goes
  /// farther, see GetFarDepth().
  static constexpr double kFarDepth = 32.0;
  // Farther the map is a line under the horizon, and its tiles would be those of whole regions.
  static constexpr double kMaxFarDepth = 256.0;
  // The share of the chase view from which it is the chase view in full, see GetChaseCloseness().
  static constexpr double kChaseHeightsShare = 0.25;
  double GetFarDepth() const { return m_farDepth; }
  /// The distance of a point of the map from the eye along the sight, in the distances of the lower side of the
  /// viewport; 1 on the flat map. It is a linear function of the point.
  double GetDepth(m2::PointD const & globalPt) const;
  /// What is seen of the map: the corners of the lower side of the viewport, left and right, then of the upper
  /// side or of the end of the map under the sky, right and left.
  std::array<m2::PointD, 4> GetVisibleGround() const;
  /// The part of a rect of the viewport under the sky and its soft edge: what is placed in a viewport,
  /// is placed in it.
  m2::RectD ClipBySky(m2::RectD const & pixelRect) const;
  /// The height of the soft edge of the sky, in the height of the viewport.
  static constexpr double kSkyFade = 0.035;

  double CalculateFarDepth() const;
  double CalculateScale3d(double rotationAngle) const;
  m2::RectD CalculatePixelRect(double scale) const;
  double CalculatePerspectiveAngle(double scale) const;

  Matrix3dT GetModelView() const;
  Matrix3dT GetModelView(m2::PointD const & pivot, double scalar) const;

  static double CalculateAutoPerspectiveAngle(double scale);
  static double GetStartPerspectiveScale();

  /// Compute arbitrary pixel transformation, that translates the (oldPt1, oldPt2) -> (newPt1,
  /// newPt2)
  static MatrixT CalcTransform(m2::PointD const & oldPt1, m2::PointD const & oldPt2, m2::PointD const & newPt1,
                               m2::PointD const & newPt2, bool allowRotate, bool allowScale);

  /// Setting GtoP matrix extracts the Angle and m_Org parameters, leaving PixelRect intact
  void SetGtoPMatrix(MatrixT const & m);

  /// Extracting parameters from matrix, that is supposed to represent GtoP transformation
  static void ExtractGtoPParams(MatrixT const & m, double & a, double & s, double & dx, double & dy);

  bool operator!=(ScreenBase const & src) const { return !(*this == src); }

  bool operator==(ScreenBase const & src) const { return (m_GtoP == src.m_GtoP) && (m_PtoG == src.m_PtoG); }

private:
  static double constexpr kNoManualTilt = -1.0;

  void UpdateHeightParameters();
  /// @param z Normalized height over the map plane, positive is up.
  m2::PointD P3dtoPOverPlane(m2::PointD const & pt, double z) const;
  m2::PointD P3dtoPOverPlane(m2::PointD const & pt, double z, double horizonMargin) const;

  // Used when initializing m_GlobalRect.
  m2::PointD m_Org;

protected:
  // Update dependent parameters from base parameters.
  // Must be called when base parameters changed.
  void UpdateDependentParameters();

  /// @group Dependent parameters
  /// Global to Pixel conversion matrix.
  ///             |a11 a12 0|
  /// |x, y, 1| * |a21 a22 0| = |x', y', 1|
  ///             |a31 a32 1|
  /// @{
  MatrixT m_GtoP;

  /// Pixel to Global conversion matrix. Inverted GtoP matrix.
  MatrixT m_PtoG;

  /// Global Rect
  m2::AnyRectD m_GlobalRect;

  /// X-axis aligned global rect used for clipping
  m2::RectD m_ClipRect;

  /// @}

  Matrix3dT m_Pto3d;
  Matrix3dT m_3dtoP;

private:
  m2::RectD m_ViewportRect;
  m2::RectD m_PixelRect;

  double m_Scale;
  ang::AngleD m_Angle;

  double m_3dFOV;
  double m_farDepth = kFarDepth;
  double m_3dNearZ;
  double m_3dFarZ;
  double m_3dAngleX;
  double m_3dMaxAngleX;
  double m_3dScale;
  // The normalized height of the viewport where the map ends, kNoHorizon when it fills the viewport.
  static constexpr double kNoHorizon = 1.0e9;
  double m_3dHorizonY;
  bool m_isPerspective;
  bool m_isAutoPerspective;
  TiltShares m_autoTilt;
  double m_manualTilt = kNoManualTilt;

  std::shared_ptr<m2::HeightField const> m_heights;
  double m_heightExaggeration = 1.0;
  double m_buildingsScale = 1.0;
  std::optional<m2::PointD> m_heightAnchor;
  bool m_isHeightAnchorOnRoad = false;
  double m_refHeight = 0.0;
  double m_heightToZ = 0.0;
};

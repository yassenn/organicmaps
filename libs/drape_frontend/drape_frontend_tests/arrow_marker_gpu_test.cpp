#include "testing/testing.hpp"

#include "drape_frontend/arrow3d.hpp"
#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/drape_engine_params.hpp"
#include "drape_frontend/drape_frontend_tests/shape_test_fixture.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/screenbase.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/map_style_reader.hpp"

#include "base/math.hpp"
#include "base/scope_guard.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <string>

// Draws the position marker through the real GL pipeline, as the app does, and looks at the pixels.
namespace arrow_marker_gpu_test
{
uint32_t constexpr kSize = 600;

struct View
{
  double m_azimuth = 0.0;  // Degrees.
  double m_mapAngle = 0.0;
  double m_tilt = 0.0;
  double m_zoom = 17.0;
  bool m_routing = false;
  bool m_obsolete = false;
};

struct Drawn
{
  bool m_hasGpu = false;
  size_t m_fill = 0;       // Pixels of the marker's own colour.
  double m_width = 0.0;
  double m_height = 0.0;
  m2::PointD m_tip;  // Where the marker points: away from its broad side, where most of its area is.
};

bool IsNear(QColor const & c, dp::Color const & color, int tolerance)
{
  return std::abs(c.red() - color.GetRed()) <= tolerance && std::abs(c.green() - color.GetGreen()) <= tolerance &&
         std::abs(c.blue() - color.GetBlue()) <= tolerance;
}

Drawn Draw(std::string const & name, View const & view)
{
  classificator::Load();  // The colours are in the map style.
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);

  ScreenBase screen;
  screen.OnSize(0, 0, kSize, kSize);
  m2::PointD const pos(1.0, 1.0);
  screen.SetFromParams(pos, math::DegToRad(view.m_mapAngle), df::GetScreenScale(view.m_zoom));
  if (view.m_tilt > 0.0)
    screen.ApplyPerspective(math::DegToRad(view.m_tilt), math::DegToRad(view.m_tilt), math::pi / 3.0);
  screen.MatchGandP3d(pos, {kSize * 0.5, kSize * 0.6});

  df::test_support::ShapeTestFixture fixture;
  dp::Color fill;
  fixture.Render(name.c_str(), kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    df::Arrow3dCustomDecl decl;
    decl.m_arrowMeshPath = "arrow2d.obj";
    decl.m_shadowMeshPath = "arrow_shadow.obj";
    decl.m_loadFromDefaultResourceFolder = true;
    decl.m_enableOutline = true;
    auto arrow = std::make_shared<df::Arrow3d>(f.GetContext(), f.GetTextureManager(),
                                               df::Arrow3d::PreloadMesh(decl, f.GetTextureManager()));
    TEST(arrow->IsValid(), ());
    TEST(arrow->IsFlat(), ());
    arrow->SetPosition(pos);
    arrow->SetAzimuth(math::DegToRad(view.m_azimuth));
    arrow->SetPositionObsolete(view.m_obsolete);
    fill = df::GetColorConstant(view.m_obsolete ? "Arrow3DObsolete" : "Arrow3D");
    f.AddDrawing([arrow, screen, routing = view.m_routing](auto context, auto programs)
    { arrow->Render(context, programs, screen, routing); });
  });

  Drawn res;
  QImage const & img = fixture.GetLastImage();
  if (img.isNull())
    return res;  // No usable GL here.
  res.m_hasGpu = true;
  if (char const * dir = std::getenv("ARROW_TEST_IMAGES"))
    img.convertToFormat(QImage::Format_RGB32).save(QString::fromStdString(std::string(dir) + "/" + name + ".png"));

  // The obsolete colour is translucent and lies on the white outline.
  double const a = fill.GetAlphaF();
  auto const over = [a](uint8_t c) { return static_cast<uint8_t>(std::lround(c * a + 255.0 * (1.0 - a))); };
  dp::Color const seen(over(fill.GetRed()), over(fill.GetGreen()), over(fill.GetBlue()), 255);

  m2::RectD box;
  std::vector<m2::PointD> points;
  for (int y = 0; y < img.height(); ++y)
    for (int x = 0; x < img.width(); ++x)
      if (IsNear(img.pixelColor(x, y), seen, 3))
      {
        points.emplace_back(x, y);
        box.Add(points.back());
      }
  res.m_fill = points.size();
  if (points.empty())
  {
    LOG(LINFO, (name, "nothing of the marker's colour", seen));
    return res;
  }
  res.m_width = box.SizeX();
  res.m_height = box.SizeY();
  m2::PointD sum(0.0, 0.0);
  for (auto const & p : points)
    sum += p;
  res.m_tip = box.Center() - sum / static_cast<double>(points.size());
  LOG(LINFO, (name, "fill", res.m_fill, "size", res.m_width, res.m_height, "tip", res.m_tip));
  return res;
}

UNIT_TEST(ArrowMarker_FlatInEveryView)
{
  SCOPE_GUARD(reset, [] { df::VisualParams::Init(1.0, 1024); });

  auto const plain = Draw("arrow-2d", {});
  if (!plain.m_hasGpu)
    return;

  TEST_GREATER(plain.m_fill, 1000, ());
  // Points up.
  TEST_LESS(plain.m_tip.y, -5.0, ());
  TEST_LESS(std::fabs(plain.m_tip.x), 2.0, ());

  // One size at every zoom level and in both modes, on the flat and on the tilted map.
  for (double const tilt : {0.0, 45.0})
  {
    auto const first = Draw("arrow-size-" + std::to_string(int(tilt)), {.m_tilt = tilt, .m_zoom = 15.0});
    for (double const zoom : {16.0, 18.0, 20.0})
      for (bool const routing : {false, true})
      {
        auto const other = Draw("arrow-size", {.m_tilt = tilt, .m_zoom = zoom, .m_routing = routing});
        TEST_ALMOST_EQUAL_ABS(first.m_width, other.m_width, 2.0, (tilt, zoom, routing));
        TEST_ALMOST_EQUAL_ABS(first.m_height, other.m_height, 2.0, (tilt, zoom, routing));
      }
    // Neither lost nor blown up by the tilt.
    TEST_GREATER(first.m_width, plain.m_width * 0.8, (tilt));
    TEST_LESS(first.m_width, plain.m_width * 1.6, (tilt));
  }

  // The direction is that on the map: turning the map by an angle turns the marker with it.
  auto const east = Draw("arrow-east", {.m_azimuth = 90.0});
  TEST_GREATER(east.m_tip.x, 5.0, ());
  TEST_LESS(std::fabs(east.m_tip.y), 2.0, ());
  auto const courseUp = Draw("arrow-course-up", {.m_azimuth = 90.0, .m_mapAngle = -90.0, .m_tilt = 45.0});
  TEST_LESS(courseUp.m_tip.y, -3.0, ("The map is turned so that the course is up"));
}

UNIT_TEST(ArrowMarker_ScaleGrowsSmoothlyWithTilt)
{
  auto const scale = [](double degrees) { return df::Arrow3d::GetFlatScale(math::DegToRad(degrees)); };
  TEST_ALMOST_EQUAL_ABS(scale(0.0), 1.0, 1e-9, ());
  for (double const degrees : {15.0, 30.0, 45.0, 70.0})
    TEST_ALMOST_EQUAL_ABS(scale(degrees), 1.5, 1e-9, (degrees));

  double constexpr kStep = 0.1;
  for (double degrees = 0.0; degrees < 20.0; degrees += kStep)
  {
    double const step = scale(degrees + kStep) - scale(degrees);
    TEST_GREATER_OR_EQUAL(step, 0.0, (degrees));
    TEST_LESS(step, 0.006, (degrees));
  }
}

UNIT_TEST(ArrowMarker_NoSizeStepWhenTiltingByHand)
{
  SCOPE_GUARD(reset, [] { df::VisualParams::Init(1.0, 1024); });

  auto previous = Draw("arrow-tilt", {});
  if (!previous.m_hasGpu)
    return;
  // The first angle is the smallest one that makes the map perspective.
  for (double const tilt : {0.1, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0, 11.0, 12.0, 13.0, 14.0, 15.0, 16.0,
                            17.0, 18.0, 19.0, 20.0})
  {
    auto const next = Draw("arrow-tilt", {.m_tilt = tilt});
    TEST_LESS(std::fabs(next.m_width - previous.m_width), previous.m_width * 0.08, (tilt));
    TEST_LESS(std::fabs(next.m_height - previous.m_height), previous.m_height * 0.08, (tilt));
    previous = next;
  }
}

UNIT_TEST(ArrowMarker_GreyWhenPositionIsLost)
{
  SCOPE_GUARD(reset, [] { df::VisualParams::Init(1.0, 1024); });
  for (double const tilt : {0.0, 45.0})
  {
    auto const lost = Draw("arrow-lost-" + std::to_string(int(tilt)), {.m_tilt = tilt, .m_obsolete = true});
    if (!lost.m_hasGpu)
      return;
    TEST_GREATER(lost.m_fill, 1000, (tilt));
  }
}
}  // namespace arrow_marker_gpu_test

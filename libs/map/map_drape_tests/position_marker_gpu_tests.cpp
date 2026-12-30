#include "testing/testing.hpp"

#include "map/position_marker.hpp"

#include "drape_frontend/arrow3d.hpp"
#include "drape_frontend/drape_frontend_tests/shape_test_fixture.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape/static_texture.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/drawing_rules.hpp"
#include "indexer/map_style_reader.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"
#include "coding/serdes_json.hpp"

#include "geometry/angles.hpp"
#include "geometry/screenbase.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/scope_guard.hpp"
#include "base/visitor.hpp"

#include <QtGui/QPainter>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <vector>

// Draws the arrow and the cars through the real GL pipeline. The app runs on Vulkan, which aborts when a render state
// has a texture its program does not know (TextureState::ApplyTextures); GL does not mind. So that rule is checked here
// against the list of textures of the Vulkan shaders, the same file the app reads it from.
namespace position_marker_gpu_tests
{
uint32_t constexpr kSize = 600;

struct TextureReflection
{
  std::string m_name;
  DECLARE_VISITOR(visitor(m_name, "name"))
};

struct InfoReflection
{
  std::vector<TextureReflection> m_textures;
  DECLARE_VISITOR(visitor(m_textures, "tex"))
};

struct ProgramReflection
{
  int32_t m_program = -1;
  InfoReflection m_info;
  DECLARE_VISITOR(visitor(m_program, "prg"), visitor(m_info, "info"))
};

struct Reflection
{
  std::vector<ProgramReflection> m_programs;
  DECLARE_VISITOR(visitor(m_programs))
};

using ProgramTextures = std::map<gpu::Program, std::set<std::string>>;

ProgramTextures ReadVulkanProgramTextures()
{
  std::string json;
  ReaderPtr<Reader>(GetPlatform().GetReader("vulkan_shaders/reflection.json")).ReadAsString(json);
  Reflection reflection;
  coding::DeserializerJson des(json);
  des(reflection);

  ProgramTextures res;
  for (auto const & program : reflection.m_programs)
  {
    auto & names = res[static_cast<gpu::Program>(program.m_program)];
    for (auto const & texture : program.m_info.m_textures)
      names.insert(texture.m_name);
  }
  return res;
}

struct Marker
{
  std::string m_name;
  df::Arrow3dCustomDecl m_decl;
};

std::vector<Marker> GetMarkers()
{
  std::vector<Marker> res = {{"arrow", position_marker::GetArrowDecl()}};
  for (auto const & car : position_marker::kCars)
    res.push_back({std::string(car.m_id), position_marker::GetCarDecl(car)});
  return res;
}

// Both steps of the app, see BackendRenderer (Arrow3dRecache) and FrontendRenderer (MapShapes).
df::Arrow3d::PreloadedData LoadOnBackend(df::test_support::ShapeTestFixture & f, df::Arrow3dCustomDecl const & decl)
{
  f.GetTextureManager()->InvalidateArrowTexture(f.GetContext(), decl.m_arrowMeshTexturePath,
                                                decl.m_loadFromDefaultResourceFolder);
  return df::Arrow3d::PreloadMesh(decl, f.GetTextureManager());
}

std::shared_ptr<df::Arrow3d> TakeOverOnRender(df::test_support::ShapeTestFixture & f,
                                              df::Arrow3d::PreloadedData && data)
{
  f.GetTextureManager()->ApplyInvalidatedStaticTextures();
  return std::make_shared<df::Arrow3d>(f.GetContext(), f.GetTextureManager(), std::move(data));
}

std::string ProgramName(df::Arrow3d::Pass const & pass)
{
  return std::string(DebugPrint(pass.m_program));
}

// The arrow, and every car as it is, with a halo in another size and in the other views.
std::vector<Marker> GetMarkersAndHalos()
{
  auto res = GetMarkers();
  for (auto const & car : position_marker::kCars)
  {
    res.push_back({std::string(car.m_id) + "-halo",
                   position_marker::GetCarDecl(car, {dp::Color(0x1E, 0x96, 0xF0, 0xFF), 150 /* m_size */})});
    res.push_back({std::string(car.m_id) + "-camera",
                   position_marker::GetCarDecl(car, {std::nullopt, 250, df::Arrow3dView::Camera})});
    res.push_back({std::string(car.m_id) + "-low",
                   position_marker::GetCarDecl(car, {dp::Color(0x1E, 0x96, 0xF0, 0xFF), 250, df::Arrow3dView::Low})});
  }
  return res;
}

bool HasHalo(Marker const & marker)
{
  return marker.m_decl.m_haloColor.has_value();
}

size_t CheckPasses(df::Arrow3d & marker, ProgramTextures const & programs, std::string const & what)
{
  size_t count = 0;
  for (bool const obsolete : {false, true})
  {
    marker.SetPositionObsolete(obsolete);
    for (bool const perspective : {false, true})
    {
      // Navigation starts: the same marker, the next frame.
      for (bool const routing : {false, true})
      {
        auto const passes = marker.GetPasses(perspective, routing);
        TEST(!passes.empty(), (what));
        for (auto const & pass : passes)
        {
          auto const & known = programs.at(pass.m_program);
          auto const & given = marker.GetState(pass).GetTextures();
          for (auto const & [name, texture] : given)
          {
            TEST(known.contains(name), (what, name, "is not in the program", ProgramName(pass), perspective, routing));
            ref_ptr<dp::StaticTexture> const t = texture;
            TEST(t != nullptr && t->IsLoadingCorrect(), (what, "Vulkan also aborts on a texture without an image"));
          }
          for (auto const & name : known)
            TEST(given.contains(name), (what, name, "is missing for the program", ProgramName(pass)));
          ++count;
        }
      }
    }
  }
  marker.SetPositionObsolete(false);
  return count;
}

void SetStyle(MapStyle style)
{
  classificator::EnsureStyleLoaded(style);
  GetStyleReader().SetCurrentStyle(style);
}

void ResetAfterTest()
{
  GetStyleReader().SetCurrentStyle(kDefaultMapStyle);
  df::VisualParams::Init(1.0, 1024);
}

std::vector<MapStyle> const kStyles = {MapStyleVehicleLight, MapStyleVehicleDay3d, MapStyleVehicleDark,
                                       MapStyleVehicleNight3d};

ScreenBase MakeScreen(m2::PointD const & pos, double tilt, double zoom = 17.0)
{
  ScreenBase screen;
  screen.OnSize(0, 0, kSize, kSize);
  screen.SetFromParams(pos, 0.0 /* angle */, df::GetScreenScale(zoom));
  if (tilt > 0.0)
    screen.ApplyPerspective(math::DegToRad(tilt), math::DegToRad(tilt), math::pi / 3.0);
  screen.MatchGandP3d(pos, {kSize * 0.5, kSize * 0.6});
  return screen;
}

UNIT_TEST(PositionMarkerGpu_StatesFitTheVulkanPrograms)
{
  auto const programs = ReadVulkanProgramTextures();
  // The very pairing that aborted the app when navigation started.
  TEST(programs.at(gpu::Program::Arrow3dShadow).empty(), ());
  TEST(programs.at(gpu::Program::Arrow3dOutline).empty(), ());
  TEST(programs.at(gpu::Program::Arrow3d).empty(), ());
  TEST_EQUAL(programs.at(gpu::Program::Arrow3dTextured).size(), 1, ());

  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  bool drawn = false;
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-states", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    drawn = true;
    // From every marker to every other one, as the setting does.
    for (auto const & from : GetMarkersAndHalos())
    {
      for (auto const & to : GetMarkersAndHalos())
      {
        for (auto const & marker : {from, to})
        {
          auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
          TEST(shape->IsValid(), (marker.m_name));
          bool const isCar = marker.m_name != "arrow";
          TEST_EQUAL(shape->IsFlat(), !isCar, (marker.m_name));
          // The look or day and night change under a marker which stays.
          for (auto const style : kStyles)
          {
            SetStyle(style);
            CheckPasses(*shape, programs, marker.m_name + " " + DebugPrint(style));
            // A car: outline or halo, at two or three heights when tilted, and the body twice; the same outside
            // navigation.
            // The arrow: outline and fill.
            for (bool const routing : {false, true})
            {
              TEST_EQUAL(shape->GetPasses(true /* isPerspective */, routing).size(),
                         isCar ? (HasHalo(marker) ? 5 : 4) : 2, (marker.m_name));
              TEST_EQUAL(shape->GetPasses(false /* isPerspective */, routing).size(), isCar ? 3 : 2, (marker.m_name));
              for (bool const perspective : {false, true})
              {
                for (auto const & pass : shape->GetPasses(perspective, routing))
                {
                  // No car has a shadow, and there is either the halo or the outline.
                  TEST_EQUAL(pass.m_program == gpu::Program::Arrow3dShadow, pass.m_isHalo, (marker.m_name));
                  if (pass.m_isShadowMesh && isCar)
                    TEST_EQUAL(pass.m_isHalo, HasHalo(marker), (marker.m_name));
                }
              }
            }
            auto const last = shape->GetPasses(false, false).back();
            TEST(last.m_program == (isCar ? gpu::Program::Arrow3dTextured : gpu::Program::Arrow3dOutline), ());
          }
        }
      }
    }
  });
  if (!drawn)
    LOG(LWARNING, ("No GL here, the render states were not checked"));
}

UNIT_TEST(PositionMarkerGpu_SwitchedTwiceBeforeTheRenderThreadCatchesUp)
{
  auto const programs = ReadVulkanProgramTextures();
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-switch", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    for (auto const & first : GetMarkersAndHalos())
    {
      for (auto const & second : GetMarkersAndHalos())
      {
        auto const what = first.m_name + ", then at once " + second.m_name;
        auto firstData = LoadOnBackend(f, first.m_decl);
        auto secondData = LoadOnBackend(f, second.m_decl);
        // The texture is already that of the second one, and the arrow has none.
        auto const firstShape = TakeOverOnRender(f, std::move(firstData));
        CheckPasses(*firstShape, programs, what);
        auto const secondShape = TakeOverOnRender(f, std::move(secondData));
        CheckPasses(*secondShape, programs, what);
        if (second.m_name != "arrow")
          TEST(secondShape->GetPasses(false, false).back().m_program == gpu::Program::Arrow3dTextured, (what));
      }
    }
  });
}

double Contrast(dp::Color const & a, dp::Color const & b)
{
  auto const luminance = [](dp::Color const & c)
  {
    auto const linear = [](double v) { return v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4); };
    return 0.2126 * linear(c.GetRedF()) + 0.7152 * linear(c.GetGreenF()) + 0.0722 * linear(c.GetBlueF());
  };
  double const la = luminance(a);
  double const lb = luminance(b);
  return (std::max(la, lb) + 0.05) / (std::min(la, lb) + 0.05);
}

// The rim of a marker is what tells it from the map: walks from every side to the first pixel that is not the ground,
// skips the soft edge and compares.
double RimContrast(QImage const & img, dp::Color const & ground)
{
  auto const color = [&img](int x, int y)
  {
    QColor const c = img.pixelColor(x, y);
    return dp::Color(c.red(), c.green(), c.blue(), 255);
  };
  std::vector<double> best;
  int const cy = static_cast<int>(kSize * 0.6);
  for (int y = cy - 30; y <= cy + 20; y += 5)
  {
    for (int const dir : {1, -1})
    {
      int x = dir > 0 ? 0 : img.width() - 1;
      while (x >= 0 && x < img.width() && Contrast(color(x, y), ground) < 1.05)
        x += dir;
      double c = 0.0;
      for (int i = 0; i < 12 && x >= 0 && x < img.width(); ++i, x += dir)
        c = std::max(c, Contrast(color(x, y), ground));
      best.push_back(c);
    }
  }
  std::ranges::sort(best);
  return best[best.size() / 4];  // Not the few lucky places.
}

void CheckStandsOut(MapStyle style)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  SetStyle(style);
  dp::Color const ground(drule::GetCurrentRules().GetBgColor(17), 255);
  for (auto const & marker : GetMarkersAndHalos())
  {
    for (double const tilt : {0.0, 45.0})
    {
      for (bool const routing : {false, true})
      {
        auto const name =
            marker.m_name + "-" + DebugPrint(style) + (tilt > 0 ? "-3d" : "-2d") + (routing ? "-navigation" : "");
        m2::PointD const pos(1.0, 1.0);
        auto const screen = MakeScreen(pos, tilt);
        df::test_support::ShapeTestFixture fixture;
        fixture.Render(name.c_str(), kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
        {
          f.SetBackground(ground);
          auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
          shape->SetPosition(pos);
          shape->SetAzimuth(0.0);
          f.AddDrawing([shape, screen, routing](auto context, auto programs)
          { shape->Render(context, programs, screen, routing); });
        });
        QImage const & img = fixture.GetLastImage();
        if (img.isNull())
          return;  // No usable GL here.
        if (char const * dir = std::getenv("ARROW_TEST_IMAGES"))
          img.convertToFormat(QImage::Format_RGB32)
              .save(QString::fromStdString(std::string(dir) + "/" + name + ".png"));

        double const contrast = RimContrast(img, ground);
        LOG(LINFO, (name, "contrast with the ground", contrast));
        // 3 is the WCAG minimum for graphics. The arrow is as it was, blue with its white outline. The halo has the
        // colour the user wants.
        if (!HasHalo(marker))
          TEST_GREATER(contrast, marker.m_name == "arrow" ? 1.5 : 3.0, (name));
      }
    }
  }
}

// One test a style: each picture sets up GL anew, so this lets them run side by side.
UNIT_TEST(PositionMarkerGpu_StandsOut_Day)
{
  CheckStandsOut(MapStyleVehicleLight);
}

UNIT_TEST(PositionMarkerGpu_StandsOut_Day3d)
{
  CheckStandsOut(MapStyleVehicleDay3d);
}

UNIT_TEST(PositionMarkerGpu_StandsOut_Night)
{
  CheckStandsOut(MapStyleVehicleDark);
}

UNIT_TEST(PositionMarkerGpu_StandsOut_Night3d)
{
  CheckStandsOut(MapStyleVehicleNight3d);
}

// Not a check: pictures to look at, with ARROW_TEST_IMAGES only.
UNIT_TEST(PositionMarkerGpu_Pictures)
{
  char const * dir = std::getenv("ARROW_TEST_IMAGES");
  if (dir == nullptr)
    return;
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  m2::PointD const pos(1.0, 1.0);
  auto const screen = MakeScreen(pos, 45.0, 19.0);
  auto const draw = [&](std::string const & name, dp::Color const & ground, df::Arrow3dCustomDecl const & decl)
  {
    df::test_support::ShapeTestFixture fixture;
    fixture.Render(name.c_str(), kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
    {
      f.SetBackground(ground);
      auto const shape = TakeOverOnRender(f, LoadOnBackend(f, decl));
      shape->SetPosition(pos);
      shape->SetAzimuth(0.0);
      f.AddDrawing([shape, screen](auto context, auto programs)
      { shape->Render(context, programs, screen, true /* routingMode */); });
    });
    if (!fixture.GetLastImage().isNull())
      fixture.GetLastImage()
          .convertToFormat(QImage::Format_RGB32)
          .save(QString::fromStdString(std::string(dir) + "/" + name + ".png"));
  };

  std::vector<std::pair<std::string, dp::Color>> const halos = {
      {"white", dp::Color(255, 255, 255, 255)},    {"blue", dp::Color(0x1E, 0x96, 0xF0, 255)},
      {"green", dp::Color(0x43, 0xC0, 0x59, 255)}, {"orange", dp::Color(0xFB, 0x8C, 0x00, 255)},
      {"red", dp::Color(0xE5, 0x39, 0x35, 255)},   {"purple", dp::Color(0x8E, 0x44, 0xE0, 255)}};
  for (auto const style : {MapStyleVehicleDay3d, MapStyleVehicleNight3d})
  {
    SetStyle(style);
    dp::Color const ground(drule::GetCurrentRules().GetBgColor(17), 255);
    for (auto const & car : position_marker::kCars)
    {
      auto const name = "picture-" + std::string(car.m_id) + "-" + DebugPrint(style);
      for (int const size : {50, 100, 250})
        draw(name + "-" + std::to_string(size), ground, position_marker::GetCarDecl(car, {std::nullopt, size}));
      for (auto const & [colorName, color] : halos)
        draw(name + "-" + colorName, ground, position_marker::GetCarDecl(car, {color, 100}));
    }
  }
}

// Width in pixels on a plain ground, without the soft shadow. 0 without GL.
int GetWidth(Marker const & marker, double tilt, double zoom)
{
  dp::Color const ground = dp::Color::White();
  m2::PointD const pos(1.0, 1.0);
  auto const screen = MakeScreen(pos, tilt, zoom);
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-size", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    f.SetBackground(ground);
    auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
    shape->SetPosition(pos);
    shape->SetAzimuth(0.0);
    f.AddDrawing([shape, screen](auto context, auto programs)
    { shape->Render(context, programs, screen, false /* routingMode */); });
  });
  QImage const & img = fixture.GetLastImage();
  int left = img.width();
  int right = -1;
  for (int y = 0; y < img.height(); ++y)
  {
    for (int x = 0; x < img.width(); ++x)
    {
      QColor const c = img.pixelColor(x, y);
      if (Contrast(dp::Color(c.red(), c.green(), c.blue(), 255), ground) < 2.0)
        continue;
      left = std::min(left, x);
      right = std::max(right, x);
    }
  }
  return std::max(0, right - left + 1);
}

// The larger size of the tilted flat arrow is not for the cars.
UNIT_TEST(PositionMarkerGpu_OnlyTheArrowHasTheFlatScale)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleLight);

  double constexpr kZoom = 16.0;  // A car begins to grow from here.
  for (double const degrees : {0.0, 1.0, 10.0, 45.0})
    TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetVolumeScale(math::DegToRad(degrees), 0.0), 1.0, 1e-9, (degrees));

  for (auto const & marker : GetMarkers())
  {
    int const flat = GetWidth(marker, 0.0, kZoom);
    if (flat == 0)
      return;  // No usable GL here.
    double const growth = static_cast<double>(GetWidth(marker, 45.0, kZoom)) / flat;
    LOG(LINFO, (marker.m_name, "is wider when tilted by", growth));
    if (marker.m_name == "arrow")
      TEST_GREATER(growth, 1.1, ());
    else
      TEST_LESS(growth, 1.1, (marker.m_name));
  }
}

UNIT_TEST(PositionMarkerGpu_CarHasNoSizeStepWhenTiltingByHand)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleLight);

  // Navigation keeps the size it had.
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetVolumeScale(math::DegToRad(15.0), 1.0), 2.2, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetVolumeScale(math::DegToRad(45.0), 0.5), 1.6, 1e-9, ());

  auto const car = GetMarkers().back();
  double constexpr kZoom = 19.0;
  int const flat = GetWidth(car, 0.0, kZoom);
  if (flat == 0)
    return;
  int previous = flat;
  // The first angle is the smallest one that makes the map perspective.
  for (double const tilt : {0.1, 2.0, 4.0, 6.0, 8.0, 10.0, 12.0, 15.0})
  {
    int const width = GetWidth(car, tilt, kZoom);
    TEST_LESS(std::abs(width - previous), flat * 0.2, (tilt, previous, width));
    if (tilt == 0.1)
      TEST_LESS(std::abs(width - flat), flat * 0.1, ("Only the perspective of its upper parts", flat, width));
    previous = width;
  }
  TEST_GREATER(previous, flat * 1.3, ("It does grow", flat, previous));
}

// Where the map or a mesh of the marker has this point, on the screen: from -1 to 1, up is positive.
glm::vec3 GetOnScreen(df::Arrow3d const & marker, ScreenBase const & screen, df::Arrow3d::Pass const & pass,
                      glm::vec3 const & point)
{
  auto const matrix = marker.CalculateTransform(screen, pass, dp::ApiVersion::OpenGLES3).first;
  auto const res = matrix * glm::vec4(point, 1.0f);
  return glm::vec3(res) / res.w;
}

// How the camera sees a marker: all of it is taken from the matrix the marker is drawn with.
struct Sight
{
  // Radians between the line of sight and the up of the marker, 0 is straight from above.
  double m_fromAbove = 0.0;
  // Where the camera is around the marker: 0 is in front of it, pi behind it.
  double m_around = 0.0;
  // Its width and height, 1 if they are as true as its length is, and how far it is from rectangular.
  double m_width = 0.0;
  double m_height = 0.0;
  double m_skew = 0.0;
};

/// @param stands Where the marker is on the screen, from -1 to 1. It is drawn as in the middle and moved there.
Sight GetSight(df::Arrow3d const & marker, ScreenBase const & screen, df::Arrow3d::Pass const & pass,
               glm::dvec2 const & stands)
{
  auto const m = glm::transpose(glm::dmat4(marker.CalculateTransform(screen, pass, dp::ApiVersion::OpenGLES3).first));
  // In pixels: the camera is as far from the screen as its angle and the height of the viewport tell.
  m2::RectD const & viewport = screen.PixelRectIn3d();
  double const distance = 0.5 * viewport.SizeY() / std::tan(0.5 * screen.GetAngleFOV());
  glm::dvec4 const rows[] = {(m[0] - m[3] * stands.x) * (0.5 * viewport.SizeX() / distance),
                             (m[1] - m[3] * stands.y) * (0.5 * viewport.SizeY() / distance), m[3]};
  auto const toCamera = glm::transpose(glm::dmat3(glm::dvec3(rows[0]), glm::dvec3(rows[1]), glm::dvec3(rows[2])));
  auto const & x = toCamera[0];
  auto const & y = toCamera[1];
  auto const & z = toCamera[2];
  double const unit = glm::length(y);
  glm::dvec3 const camera = -(glm::inverse(toCamera) * glm::dvec3(rows[0].w, rows[1].w, rows[2].w));

  Sight res;
  res.m_fromAbove = std::acos(-camera.z / glm::length(camera));
  res.m_around = std::fabs(std::atan2(camera.x, camera.y));
  res.m_width = glm::length(x) / unit;
  res.m_height = glm::length(z) / unit;
  res.m_skew =
      std::max({std::fabs(glm::dot(x, y)), std::fabs(glm::dot(x, z)), std::fabs(glm::dot(y, z))}) / (unit * unit);
  return res;
}

glm::dvec2 GetPlace(ScreenBase const & screen, m2::PointD const & pos)
{
  m2::PointD const p = screen.PtoP3d(screen.GtoP(pos));
  m2::RectD const & viewport = screen.PixelRectIn3d();
  return {2.0 * p.x / viewport.SizeX() - 1.0, 1.0 - 2.0 * p.y / viewport.SizeY()};
}

m2::PointD GetPixel(ScreenBase const & screen, glm::vec3 const & onScreen)
{
  m2::RectD const & viewport = screen.PixelRectIn3d();
  return {(onScreen.x + 1.0) * 0.5 * viewport.SizeX(), (1.0 - onScreen.y) * 0.5 * viewport.SizeY()};
}

/// \returns radians on the screen between the marker and the road to |azimuth| under it.
double GetTurnFromRoad(df::Arrow3d const & marker, ScreenBase const & screen, df::Arrow3d::Pass const & pass,
                       m2::PointD const & pos, double azimuth)
{
  auto const rear = GetPixel(screen, GetOnScreen(marker, screen, pass, {0.0f, -0.05f, 0.0f}));
  auto const front = GetPixel(screen, GetOnScreen(marker, screen, pass, {0.0f, 0.05f, 0.0f}));
  m2::PointD const step = m2::PointD(std::sin(azimuth), std::cos(azimuth)) * (4.0 * screen.GetScale());
  auto const roadRear = screen.PtoP3d(screen.GtoP(pos - step));
  auto const roadFront = screen.PtoP3d(screen.GtoP(pos + step));
  double const turn = ang::AngleTo(rear, front) - ang::AngleTo(roadRear, roadFront);
  return std::fabs(std::remainder(turn, 2.0 * math::pi));
}

// The map tilted by hand, with |pos| in this pixel of the viewport.
ScreenBase MakeTiltedScreen(m2::PointD const & pos, double tilt, m2::RectI const & size, m2::PointD const & pixel,
                            double zoom = 18.0, double angle = 0.0)
{
  ScreenBase screen;
  screen.OnSize(size);
  screen.SetFromParams(pos, angle, df::GetScreenScale(zoom));
  if (tilt > 0.0)
    screen.ApplyPerspective(tilt, tilt, math::pi / 3.0);
  screen.MatchGandP3d(pos, pixel);
  return screen;
}

// The largest one is the most that the map can be tilted by hand.
std::vector<double> GetTilts()
{
  std::vector<double> res;
  for (double const degrees : {0.0, 10.0, 20.0, 30.0, 40.0})
    res.push_back(math::DegToRad(degrees));
  res.push_back(ScreenBase::GetMaxManualTilt());
  return res;
}

// The marker on a map that is only squares and a road along it.
QImage DrawOnRoad(ScreenBase const & screen, m2::PointD const & pos, double azimuth, df::Arrow3dCustomDecl const & decl,
                  double roadWidth)
{
  dp::Color const bg(drule::GetCurrentRules().GetBgColor(17), 255);
  QColor const ground(bg.GetRed(), bg.GetGreen(), bg.GetBlue());
  bool const isDark = ground.lightness() < 128;
  int const width = static_cast<int>(screen.PixelRectIn3d().SizeX());
  int const height = static_cast<int>(screen.PixelRectIn3d().SizeY());
  QImage map(width, height, QImage::Format_RGB32);
  map.fill(ground);
  QPainter painter(&map);
  painter.setRenderHint(QPainter::Antialiasing);

  // Pixels of the map plane along the road and to its right-hand side.
  m2::PointD const along = m2::PointD(std::sin(azimuth), std::cos(azimuth)) * screen.GetScale();
  m2::PointD const right(along.y, -along.x);
  // Close to the horizon the lines are endless.
  auto const isSeen = [&](double x, double y)
  {
    m2::PointD const plane = screen.GtoP(pos + right * x + along * y);
    m2::PointD const p = screen.PtoP3d(plane);
    return !screen.IsReverseProjection3d(plane) && std::fabs(p.x) < 4.0 * width && std::fabs(p.y) < 4.0 * height;
  };
  auto const at = [&](double x, double y)
  {
    m2::PointD const p = screen.PtoP3d(screen.GtoP(pos + right * x + along * y));
    return QPointF(p.x, p.y);
  };
  double constexpr kStep = 50.0;
  int constexpr kCount = 24;
  for (int k = -kCount; k < kCount; ++k)
  {
    if (!isSeen(-0.5 * roadWidth, k * kStep) || !isSeen(0.5 * roadWidth, k * kStep) ||
        !isSeen(-0.5 * roadWidth, (k + 1) * kStep) || !isSeen(0.5 * roadWidth, (k + 1) * kStep))
      continue;
    painter.setPen(Qt::NoPen);
    painter.setBrush(isDark ? QColor(70, 84, 110) : QColor(190, 198, 208));
    QPointF const road[] = {at(-0.5 * roadWidth, k * kStep), at(0.5 * roadWidth, k * kStep),
                            at(0.5 * roadWidth, (k + 1) * kStep), at(-0.5 * roadWidth, (k + 1) * kStep)};
    painter.drawPolygon(road, 4);
  }
  painter.setPen(QPen(isDark ? QColor(110, 122, 140) : QColor(128, 140, 150), 1.5));
  for (int i = -kCount; i <= kCount; ++i)
  {
    for (int k = -kCount; k < kCount; ++k)
    {
      if (isSeen(i * kStep, k * kStep) && isSeen(i * kStep, (k + 1) * kStep))
        painter.drawLine(at(i * kStep, k * kStep), at(i * kStep, (k + 1) * kStep));
      if (isSeen(k * kStep, i * kStep) && isSeen((k + 1) * kStep, i * kStep))
        painter.drawLine(at(k * kStep, i * kStep), at((k + 1) * kStep, i * kStep));
    }
  }
  painter.end();

  QImage drawn[2];
  for (int i : {0, 1})
  {
    df::test_support::ShapeTestFixture fixture;
    fixture.Render("marker-on-road", width, height, [&](df::test_support::ShapeTestFixture & f)
    {
      f.SetBackground(i == 0 ? dp::Color::Black() : dp::Color::White());
      auto const shape = TakeOverOnRender(f, LoadOnBackend(f, decl));
      shape->SetPosition(pos);
      shape->SetAzimuth(azimuth);
      f.AddDrawing([shape, screen](auto context, auto programs)
      { shape->Render(context, programs, screen, true /* routingMode */); });
      if (i == 0 && screen.isPerspective())
      {
        auto const body = shape->GetPasses(true, true).back();
        auto const sight = GetSight(*shape, screen, body, GetPlace(screen, pos));
        LOG(LINFO,
            ("Map", math::RadToDeg(screen.GetRotationAngle()), "car seen from", math::RadToDeg(sight.m_fromAbove),
             "around", math::RadToDeg(sight.m_around), "height", sight.m_height, "width", sight.m_width,
             "turned from the road", math::RadToDeg(GetTurnFromRoad(*shape, screen, body, pos, azimuth))));
      }
    });
    drawn[i] = fixture.GetLastImage().convertToFormat(QImage::Format_RGB32);
  }
  if (drawn[0].isNull())
    return {};  // No usable GL here.
  // How much of the ground shows through is what differs between the two.
  for (int y = 0; y < height; ++y)
  {
    for (int x = 0; x < width; ++x)
    {
      QColor const black = drawn[0].pixelColor(x, y);
      double const through = (drawn[1].pixelColor(x, y).green() - black.green()) / 255.0;
      if (through >= 1.0)
        continue;
      QColor const under = map.pixelColor(x, y);
      auto const mix = [&](int over, int below)
      { return math::Clamp(static_cast<int>(over + through * below), 0, 255); };
      map.setPixelColor(
          x, y,
          QColor(mix(black.red(), under.red()), mix(black.green(), under.green()), mix(black.blue(), under.blue())));
    }
  }
  return map;
}

// How far off its top a marker is to be seen, in radians.
double GetWantedAngle(df::Arrow3dView view, ScreenBase const & screen, m2::PointD const & pixel)
{
  double const tilt = screen.GetRotationAngle();
  switch (view)
  {
  case df::Arrow3dView::MapTilt: return tilt;
  case df::Arrow3dView::Low: return 1.28 * tilt;
  case df::Arrow3dView::Camera: break;
  }
  // The angle between the line of sight through this pixel and the normal of the map.
  m2::RectD const & viewport = screen.PixelRectIn3d();
  glm::dvec3 const toCamera(viewport.Center().x - pixel.x, pixel.y - viewport.Center().y,
                            0.5 * viewport.SizeY() / std::tan(0.5 * screen.GetAngleFOV()));
  return std::acos(glm::dot(glm::normalize(toCamera), glm::dvec3(0.0, std::sin(tilt), std::cos(tilt))));
}

UNIT_TEST(PositionMarkerGpu_CarIsSeenAsTheMapIsTilted)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleDay3d);

  double constexpr kAngleEps = math::DegToRad(0.1);
  m2::PointD const pos(1.0, 40.0);
  auto tilts = GetTilts();
  tilts.insert(tilts.begin() + 1, {math::DegToRad(0.2), math::DegToRad(2.0)});
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-tilt", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    for (auto const & marker : GetMarkersAndHalos())
    {
      auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
      auto const view = marker.m_decl.m_view;
      bool const isByCamera = view == df::Arrow3dView::Camera;
      shape->SetPosition(pos);
      for (auto const & size : {m2::RectI(0, 0, 1080, 2400), {0, 0, 2400, 1080}, {0, 0, 1920, 720}})
      {
        // The last but one is where the car is in navigation.
        for (auto const & place : {m2::PointD(0.5, 0.5), {0.5, 0.3}, {0.2, 0.6}, {0.85, 0.7}, {0.5, 0.85}, {0.1, 0.9}})
        {
          m2::PointD const pixel(place.x * size.SizeX(), place.y * size.SizeY());
          for (double const mapAngle : {0.0, 0.7})
          {
            std::map<int, std::vector<m2::PointD>> flat;  // For every heading.
            for (double const tilt : tilts)
            {
              auto const screen = MakeTiltedScreen(pos, tilt, size, pixel, 18.0, mapAngle);
              auto const stands = screen.PtoP3d(screen.GtoP(pos));
              for (int degrees = 0; degrees < 360; degrees += 45)
              {
                double const onScreen = math::DegToRad(degrees);
                double const azimuth = onScreen - mapAngle;
                shape->SetAzimuth(azimuth);
                auto const passes = shape->GetPasses(screen.isPerspective(), true /* routingMode */);
                auto const what = marker.m_name + " " + DebugPrint(size) + " " + DebugPrint(place) + " tilt " +
                                  std::to_string(math::RadToDeg(tilt)) + " heading " + std::to_string(degrees);

                // It stands where the position is, and goes along its road.
                auto const & body = passes.back();
                auto const center = GetPixel(screen, GetOnScreen(*shape, screen, body, {0.0f, 0.0f, 0.0f}));
                TEST_LESS(center.Length(stands), 0.1, (what));
                TEST_LESS(GetTurnFromRoad(*shape, screen, body, pos, azimuth), math::DegToRad(0.5), (what));

                if (shape->IsFlat())
                {
                  // The arrow lies on the map.
                  auto const onMap = [&](glm::vec3 const & point)
                  {
                    return screen.P3dtoP(GetPixel(screen, GetOnScreen(*shape, screen, body, point))) - screen.GtoP(pos);
                  };
                  auto const front = onMap({0.0f, 1.0f, 0.0f});
                  auto const right = onMap({1.0f, 0.0f, 0.0f});
                  TEST_ALMOST_EQUAL_ABS(front.Length() / right.Length(), 1.0, 0.01, (what));
                  TEST_LESS(std::fabs(m2::DotProduct(front.Normalize(), right.Normalize())), 0.01, (what));
                  continue;
                }

                // Straight from above, and no jump from the flat map, which has no perspective, to the first tilt:
                // neither of the ends nor of the sides nor of the roof.
                glm::vec3 const points[] = {{0.0f, 1.7f, 0.0f},
                                            {0.0f, -1.1f, 0.0f},
                                            {0.6f, 0.0f, 0.0f},
                                            {-0.6f, 0.0f, 0.0f},
                                            {0.0f, 0.0f, -1.0f}};
                if (tilt == 0.0)
                {
                  for (auto const & point : points)
                    flat[degrees].push_back(GetPixel(screen, GetOnScreen(*shape, screen, body, point)) - stands);
                }
                else if (tilt < math::DegToRad(1.0) && !isByCamera)
                {
                  for (size_t i = 0; i < std::size(points); ++i)
                  {
                    auto const now = GetPixel(screen, GetOnScreen(*shape, screen, body, points[i])) - stands;
                    TEST_LESS(now.Length(flat[degrees][i]), 2.0, (what, i, now, flat[degrees][i]));
                  }
                }
                if (tilt == 0.0)
                  continue;

                for (auto const & pass : passes)
                {
                  auto const sight =
                      GetSight(*shape, screen, pass, isByCamera ? glm::dvec2(0.0, 0.0) : GetPlace(screen, pos));
                  TEST_ALMOST_EQUAL_ABS(sight.m_width, 1.0, 0.005, (what));
                  TEST_ALMOST_EQUAL_ABS(sight.m_height, 1.0, 0.005, (what));
                  TEST_LESS(sight.m_skew, 0.005, (what));
                  // No part of it is cut off by the near or the far plane.
                  for (float const x : {-0.9f, 0.9f})
                  {
                    for (float const y : {-1.6f, 2.1f})
                    {
                      for (float const z : {-1.4f, 0.0f})
                      {
                        auto const depth = GetOnScreen(*shape, screen, pass, {x, y, z}).z;
                        TEST_GREATER(depth, 0.0f, (what));
                        TEST_LESS(depth, 0.99f, (what));
                      }
                    }
                  }
                  // The outline and the halo are also drawn higher up, where the sight line is another one.
                  if (pass.m_lift == 0.0f)
                    TEST_ALMOST_EQUAL_ABS(sight.m_fromAbove, GetWantedAngle(view, screen, stands), kAngleEps, (what));
                  // The camera of the map does see the front of what is low on the screen.
                  if (isByCamera)
                    continue;
                  // Never the front of a car that drives away.
                  if (degrees == 0 && tilt > math::DegToRad(1.0))
                    TEST_GREATER(sight.m_around, math::pi2, (what));
                  if (degrees == 180 && tilt > math::DegToRad(1.0))
                    TEST_LESS(sight.m_around, math::pi2, (what));
                }
              }
            }
          }
        }
      }
    }
  });
}

// The largest cars, seen from as close as possible, at every place and leaning.
UNIT_TEST(PositionMarkerGpu_CarIsNeverCutOrInsideOut)
{
  classificator::Load();
  SCOPE_GUARD(reset, &ResetAfterTest);

  m2::PointD const pos(1.0, 40.0);
  struct Display
  {
    m2::RectI m_size;
    double m_visualScale;
  };
  for (auto const & display :
       {Display{{0, 0, 1080, 2400}, 3.0}, {{0, 0, 2400, 1080}, 3.0}, {{0, 0, 1920, 720}, 1.5}, {{0, 0, 800, 480}, 1.0}})
  {
    df::VisualParams::Init(display.m_visualScale, 1024 /* tileSize */);
    SetStyle(MapStyleVehicleDay3d);
    df::test_support::ShapeTestFixture fixture;
    fixture.Render("marker-cut", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
    {
      for (auto const view : {df::Arrow3dView::Camera, df::Arrow3dView::MapTilt, df::Arrow3dView::Low})
      {
        position_marker::CarLook const look{dp::Color(0x1E, 0x96, 0xF0, 0xFF), position_marker::kMaxCarSize, view};
        auto const shape =
            TakeOverOnRender(f, LoadOnBackend(f, position_marker::GetCarDecl(position_marker::kCars[0], look)));
        shape->SetPosition(pos);
        auto const passes = shape->GetPasses(true /* isPerspective */, true /* routingMode */);
        for (double const zoom : {17.0, 21.0})
        {
          for (double const tilt : GetTilts())
          {
            if (tilt == 0.0)
              continue;
            for (auto const & place : {m2::PointD(0.5, 0.05), {0.1, 0.1}, {0.5, 0.5}, {0.9, 0.7}, {0.5, 0.93}})
            {
              m2::PointD const pixel(place.x * display.m_size.SizeX(), place.y * display.m_size.SizeY());
              auto const screen = MakeTiltedScreen(pos, tilt, display.m_size, pixel, zoom);
              for (int degrees = 0; degrees < 360; degrees += 45)
              {
                shape->SetAzimuth(math::DegToRad(degrees));
                for (double const pitch : {-0.2, 0.0, 0.2})
                {
                  shape->SetPitch(pitch);
                  auto const what = DebugPrint(display.m_size) + " view " + std::to_string(static_cast<int>(view)) +
                                    " zoom " + std::to_string(zoom) + " tilt " + std::to_string(math::RadToDeg(tilt)) +
                                    " " + DebugPrint(place) + " heading " + std::to_string(degrees) + " pitch " +
                                    std::to_string(pitch);
                  for (auto const & pass : passes)
                  {
                    auto const [transform, normals] =
                        shape->CalculateTransform(screen, pass, dp::ApiVersion::OpenGLES3);
                    for (float const x : {-0.9f, 0.9f})
                    {
                      for (float const y : {-1.6f, 2.1f})
                      {
                        for (float const z : {-1.4f, 0.0f})
                        {
                          auto const p = transform * glm::vec4(x, y, z, 1.0f);
                          TEST_GREATER(p.z, 0.0f, (what));
                          TEST_LESS(p.z, p.w, (what));
                        }
                      }
                    }

                    // The light and the soft edges need the true direction to the camera, else the car is not drawn.
                    auto const rows = glm::transpose(glm::dmat4(transform));
                    auto const toScreen =
                        glm::transpose(glm::dmat3(glm::dvec3(rows[0]), glm::dvec3(rows[1]), glm::dvec3(rows[3])));
                    glm::dvec3 const camera = -(glm::inverse(toScreen) * glm::dvec3(rows[0].w, rows[1].w, rows[3].w));
                    glm::dvec3 const wanted = glm::normalize(glm::dmat3(glm::dmat4(normals)) * camera);
                    TEST_GREATER(glm::dot(wanted, glm::normalize(glm::dvec3(normals[3]))), 0.999, (what));
                  }
                }
              }
            }
          }
        }
      }
    });
  }
}

UNIT_TEST(PositionMarkerGpu_CarLeansCalmlyOnSteepRoad)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleDay3d);

  m2::PointD const pos(1.0, 40.0);
  m2::RectI const size(0, 0, 1080, 2400);
  m2::PointD const pixel(540.0, 2040.0);
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-lean", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    for (auto const & marker : GetMarkersAndHalos())
    {
      auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
      if (shape->IsFlat())
        continue;
      auto const view = marker.m_decl.m_view;
      shape->SetPosition(pos);
      shape->SetAzimuth(0.0);
      auto const body = shape->GetPasses(true, true).back();
      for (double const tilt : GetTilts())
      {
        if (tilt == 0.0)
          continue;
        for (double const grade : {0.0, 0.05, 0.4, -0.05, -0.4})
        {
          shape->SetPitch(df::Arrow3d::GetPitchForGrade(grade));
          auto const screen = MakeTiltedScreen(pos, tilt, size, pixel);
          auto const sight = GetSight(*shape, screen, body,
                                      view == df::Arrow3dView::Camera ? glm::dvec2(0.0, 0.0) : GetPlace(screen, pos));
          auto const what =
              marker.m_name + " " + std::to_string(grade) + " tilt " + std::to_string(math::RadToDeg(tilt));
          TEST_ALMOST_EQUAL_ABS(sight.m_height, 1.0, 0.005, (what));
          if (view == df::Arrow3dView::Camera)
            continue;
          // From behind on every slope, a bit more from above uphill and a bit less downhill.
          double const wanted = GetWantedAngle(view, screen, pixel);
          TEST_GREATER(sight.m_around, 0.75 * math::pi, (what));
          TEST_GREATER(sight.m_fromAbove, 0.74 * wanted, (what));
          TEST_LESS(sight.m_fromAbove, 1.27 * wanted, (what));
          TEST_LESS(sight.m_fromAbove, math::DegToRad(85.0), (what));
          if (grade != 0.0)
            TEST_EQUAL(sight.m_fromAbove < wanted, grade > 0.0, (what));
        }
      }
    }
  });
}

// Not a check: pictures to look at, with ARROW_TEST_IMAGES only.
UNIT_TEST(PositionMarkerGpu_TiltPictures)
{
  char const * dir = std::getenv("ARROW_TEST_IMAGES");
  if (dir == nullptr)
    return;
  classificator::Load();
  SCOPE_GUARD(reset, &ResetAfterTest);

  m2::PointD const pos(1.0, 40.0);
  dp::Color const halo(0x1E, 0x96, 0xF0, 0xFF);
  auto const draw = [&](std::string const & name, double tilt, m2::RectI const & size, m2::PointD const & pixel,
                        double azimuth, int percent, position_marker::Car const & car,
                        df::Arrow3dView view = df::Arrow3dView::MapTilt)
  {
    // Every picture takes seconds: ARROW_TEST_NAMES is the beginning of the names to draw.
    if (char const * names = std::getenv("ARROW_TEST_NAMES"); names != nullptr && !name.starts_with(names))
      return;
    auto const screen = MakeTiltedScreen(pos, tilt, size, pixel);
    auto const decl = position_marker::GetCarDecl(car, {halo, percent, view});
    double const roadWidth = df::VisualParams::Instance().GetVisualScale() * 0.45 * std::max(percent, 100);
    LOG(LINFO, (name));
    DrawOnRoad(screen, pos, math::DegToRad(azimuth), decl, roadWidth)
        .save(QString::fromStdString(std::string(dir) + "/tilt-" + name + ".png"));
  };
  auto const degrees = [](double tilt) { return std::to_string(math::iround(math::RadToDeg(tilt))); };

  // Where the car is in navigation: over the bar at the bottom of a phone, and on the screen of a car.
  m2::RectI const phone(0, 0, 1080, 2400);
  m2::PointD const onPhone(540.0, 2400.0 - 360.0);
  m2::RectI const wide(0, 0, 1920, 720);
  m2::PointD const onWide(960.0, 720.0 - 156.0);
  double const maxTilt = ScreenBase::GetMaxManualTilt();
  auto const & peugeot = position_marker::kCars[0];

  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SetStyle(MapStyleVehicleDay3d);
  for (double const tilt : GetTilts())
    for (int const percent : {100, 250})
      draw("away-" + std::to_string(percent) + "-" + degrees(tilt), tilt, phone, onPhone, 0.0, percent, peugeot);
  for (auto const & [name, view] : {std::pair("camera", df::Arrow3dView::Camera),
                                    {"tilt", df::Arrow3dView::MapTilt},
                                    {"low", df::Arrow3dView::Low}})
  {
    auto const prefix = std::string("view-") + name + "-";
    for (double const tilt : {0.0, math::DegToRad(20.0), math::DegToRad(40.0), maxTilt})
      draw(prefix + degrees(tilt), tilt, phone, onPhone, 0.0, 250, peugeot, view);
    for (int const azimuth : {90, 180})
      draw(prefix + "turned-" + std::to_string(azimuth), maxTilt, phone, onPhone, azimuth, 250, peugeot, view);
  }
  for (double const tilt : {math::DegToRad(30.0), maxTilt})
    for (int const azimuth : {45, 90, 180})
      draw("turned-" + std::to_string(azimuth) + "-" + degrees(tilt), tilt, phone, onPhone, azimuth, 250, peugeot);
  for (auto const & car : position_marker::kCars)
    draw("car-" + std::string(car.m_id), maxTilt, phone, onPhone, 0.0, 250, car);
  SetStyle(MapStyleVehicleNight3d);
  for (auto const & car : position_marker::kCars)
    draw("night-" + std::string(car.m_id), maxTilt, phone, onPhone, 0.0, 250, car);

  df::VisualParams::Init(1.5 /* visualScale */, 1024 /* tileSize */);
  SetStyle(MapStyleVehicleDay3d);
  for (double const tilt : {math::DegToRad(30.0), maxTilt})
    for (int const percent : {100, 250})
      draw("wide-" + std::to_string(percent) + "-" + degrees(tilt), tilt, wide, onWide, 0.0, percent, peugeot);
}

UNIT_TEST(PositionMarkerGpu_OnlyCarsAreTurnedByTheSlope)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleDay3d);

  double constexpr kClimb = math::DegToRad(12.0);
  m2::PointD const pos(1.0, 1.0);
  auto const flat = MakeScreen(pos, 0.0);
  auto const tilted = MakeScreen(pos, 45.0);
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-slope", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    for (auto const & marker : GetMarkersAndHalos())
    {
      bool const isCar = marker.m_name != "arrow";
      auto const shape = TakeOverOnRender(f, LoadOnBackend(f, marker.m_decl));
      shape->SetPosition(pos);
      shape->SetAzimuth(0.0);

      for (auto const & screen : {flat, tilted})
      {
        for (auto const & pass : shape->GetPasses(screen.isPerspective(), true /* routingMode */))
        {
          // The front bumper, a rear wheel and the roof.
          for (glm::vec3 const & point : {glm::vec3{0.0f, 1.9f, 0.0f}, {0.5f, -1.0f, 0.0f}, {0.0f, 0.0f, -1.0f}})
          {
            shape->SetPitch(0.0);
            auto const level = GetOnScreen(*shape, screen, pass, point);
            shape->SetPitch(kClimb);
            auto const climb = GetOnScreen(*shape, screen, pass, point);
            // The halo leans with the car, the outline does not.
            bool const isTurned =
                isCar && screen.isPerspective() && (HasHalo(marker) || pass.m_program != gpu::Program::Arrow3dShadow);
            TEST_EQUAL(level != climb, isTurned, (marker.m_name, screen.isPerspective(), ProgramName(pass)));
          }
        }
      }
      if (!isCar)
        continue;

      auto const body = shape->GetPasses(true /* isPerspective */, true /* routingMode */).back();
      auto const getHeightOnScreen = [&](double pitch, glm::vec3 const & point)
      {
        shape->SetPitch(pitch);
        return GetOnScreen(*shape, tilted, body, point).y;
      };
      glm::vec3 const front{0.0f, 1.9f, 0.0f};
      glm::vec3 const rear{0.0f, -0.84f, 0.0f};  // The rear wheels.
      float const levelFront = getHeightOnScreen(0.0, front);
      float const levelRear = getHeightOnScreen(0.0, rear);
      float const kEps = 0.02f * std::max(1.0f, marker.m_decl.m_scale.x);
      // Climbing the front goes up, descending the rear does. The other end stays on the map and does not sink.
      TEST_GREATER(getHeightOnScreen(kClimb, front), levelFront + 0.01, (marker.m_name));
      TEST_GREATER_OR_EQUAL(getHeightOnScreen(kClimb, rear), levelRear, (marker.m_name));
      TEST_LESS(getHeightOnScreen(kClimb, rear), levelRear + kEps, (marker.m_name));
      TEST_GREATER(getHeightOnScreen(-kClimb, rear), levelRear + 0.01, (marker.m_name));
      TEST_LESS(std::fabs(getHeightOnScreen(-kClimb, front) - levelFront), kEps, (marker.m_name));
    }
  });
}

UNIT_TEST(PositionMarkerGpu_CarOnASlope)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  SetStyle(MapStyleVehicleDay3d);
  dp::Color const ground(drule::GetCurrentRules().GetBgColor(17), 255);
  m2::PointD const pos(1.0, 1.0);
  // The tilt of the map while driving.
  auto const screen = MakeScreen(pos, 40.0, 18.0);
  auto const car = GetMarkers().back();
  for (double const azimuth : {0.0, 60.0})
  {
    std::map<std::string, QImage> images;
    for (auto const & [what, grade] : {std::make_pair("level", 0.0), {"climb", 0.08}, {"descent", -0.08}})
    {
      auto const name = "car-slope-" + std::string(what) + (azimuth > 0.0 ? "-from-the-side" : "");
      df::test_support::ShapeTestFixture fixture;
      fixture.Render(name.c_str(), kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
      {
        f.SetBackground(ground);
        auto const shape = TakeOverOnRender(f, LoadOnBackend(f, car.m_decl));
        shape->SetPosition(pos);
        shape->SetAzimuth(math::DegToRad(azimuth));
        shape->SetPitch(df::Arrow3d::GetPitchForGrade(grade));
        f.AddDrawing([shape, screen](auto context, auto programs)
        { shape->Render(context, programs, screen, true /* routingMode */); });
      });
      QImage const & img = fixture.GetLastImage();
      if (img.isNull())
        return;  // No usable GL here.
      if (char const * dir = std::getenv("ARROW_TEST_IMAGES"))
        img.convertToFormat(QImage::Format_RGB32).save(QString::fromStdString(std::string(dir) + "/" + name + ".png"));
      images[what] = img;
    }
    TEST(images["level"] != images["climb"], ());
    TEST(images["level"] != images["descent"], ());
    TEST(images["climb"] != images["descent"], ());
  }
}
}  // namespace position_marker_gpu_tests

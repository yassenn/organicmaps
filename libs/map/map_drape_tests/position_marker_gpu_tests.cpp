#include "testing/testing.hpp"

#include "map/position_marker.hpp"

#include "drape_frontend/arrow3d.hpp"
#include "drape_frontend/drape_frontend_tests/shape_test_fixture.hpp"
#include "drape_frontend/terrain/terrain_patch.hpp"
#include "drape_frontend/terrain/terrain_renderer.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape/static_texture.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/drawing_rules.hpp"
#include "indexer/map_style_reader.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"
#include "coding/serdes_json.hpp"

#include "geometry/height_field.hpp"
#include "geometry/mercator.hpp"
#include "geometry/screenbase.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/scope_guard.hpp"
#include "base/visitor.hpp"

#include <QtGui/QPainter>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <functional>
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

// The arrow, and every car as it is and with a halo in another size.
std::vector<Marker> GetMarkersAndHalos()
{
  auto res = GetMarkers();
  for (auto const & car : position_marker::kCars)
  {
    res.push_back({std::string(car.m_id) + "-halo",
                   position_marker::GetCarDecl(car, {dp::Color(0x1E, 0x96, 0xF0, 0xFF), 150 /* m_size */})});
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
      // Climbing the front goes up, descending the rear does. The other end stays on the map and does not sink.
      TEST_GREATER(getHeightOnScreen(kClimb, front), levelFront + 0.01, (marker.m_name));
      TEST_GREATER_OR_EQUAL(getHeightOnScreen(kClimb, rear), levelRear, (marker.m_name));
      TEST_LESS(getHeightOnScreen(kClimb, rear), levelRear + 0.02, (marker.m_name));
      TEST_GREATER(getHeightOnScreen(-kClimb, rear), levelRear + 0.01, (marker.m_name));
      TEST_LESS(std::fabs(getHeightOnScreen(-kClimb, front) - levelFront), 0.02, (marker.m_name));
    }
  });
}

// Ground that is as steep everywhere, 500 m high at |pos|, with a level road through it if there is a tunnel.
class PlaneField : public m2::HeightField
{
public:
  PlaneField(m2::PointD const & pos, double eastGrade, double northGrade, bool hasTunnel = false)
    : m_pos(pos)
    , m_grade(eastGrade, northGrade)
    , m_hasTunnel(hasTunnel)
  {}

  double GetHeight(m2::PointD const & pt, double direction) const override
  {
    if (m_hasTunnel && direction >= 0.0)
      return 400.0;
    // Metres of the mercator plane: as ScreenBase takes them at the anchor.
    double const cosLat = std::cos(math::DegToRad(mercator::YToLat(m_pos.y)));
    m2::PointD const d = (pt - m_pos) * (cosLat / mercator::Bounds::kDegreesInMeter);
    return 500.0 + d.x * m_grade.x + d.y * m_grade.y;
  }

private:
  m2::PointD const m_pos;
  m2::PointD const m_grade;
  bool const m_hasTunnel;
};

// Any ground: metres to the east and to the north of |pos|, and whether it is for a road to the north.
class AnyField : public m2::HeightField
{
public:
  using Function = std::function<double(m2::PointD const & metres, bool isRoad)>;
  AnyField(m2::PointD const & pos, Function && function) : m_pos(pos), m_function(std::move(function)) {}

  double GetHeight(m2::PointD const & pt, double direction) const override
  {
    double const cosLat = std::cos(math::DegToRad(mercator::YToLat(m_pos.y)));
    return m_function((pt - m_pos) * (cosLat / mercator::Bounds::kDegreesInMeter), direction >= 0.0);
  }

private:
  m2::PointD const m_pos;
  Function const m_function;
};

// The marker is kept in one place on the screen, as in navigation.
ScreenBase MakeTerrainScreen(std::shared_ptr<m2::HeightField const> heights, m2::PointD const & pos, double tilt,
                             double exaggeration, m2::RectI const & size = {0, 0, kSize, kSize}, double zoom = 17.0)
{
  ScreenBase screen;
  screen.OnSize(size);
  screen.SetFromParams(pos, 0.0 /* angle */, df::GetScreenScale(zoom));
  screen.ApplyPerspective(math::DegToRad(tilt), math::DegToRad(tilt), math::pi / 3.0);
  m2::PointD const anchor(size.SizeX() * 0.5, size.SizeY() * 0.6);
  screen.MatchGandP3d(pos, anchor);
  screen.SetHeightAnchor(anchor, true /* isOnRoad */);
  screen.SetHeights(std::move(heights), exaggeration);
  return screen;
}

UNIT_TEST(PositionMarkerGpu_CarStandsOnTheTerrain)
{
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);
  SetStyle(MapStyleVehicleDay3d);

  m2::PointD const pos(1.0, 40.0);
  df::test_support::ShapeTestFixture fixture;
  fixture.Render("marker-terrain", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
  {
    for (auto const & car : position_marker::kCars)
    {
      for (int const size : {50, 100, 250})
      {
        position_marker::CarLook const look{dp::Color(0x1E, 0x96, 0xF0, 0xFF), size};
        auto const shape = TakeOverOnRender(f, LoadOnBackend(f, position_marker::GetCarDecl(car, look)));
        shape->SetPosition(pos);
        // It comes from the grade of the road, and must not be added to the lean of the ground.
        shape->SetPitch(math::DegToRad(10.0));

        for (double const azimuth : {0.0, math::DegToRad(60.0), math::DegToRad(200.0)})
        {
          shape->SetAzimuth(azimuth);
          for (auto const & grade : {m2::PointD(0.0, 0.15), {0.0, -0.15}, {0.12, 0.0}, {-0.1, 0.1}})
          {
            for (double const exaggeration : {1.0, 2.0})
            {
              auto const heights = std::make_shared<PlaneField>(pos, grade.x, grade.y);
              for (auto const & rect : {m2::RectI(0, 0, kSize, 2 * kSize), m2::RectI(0, 0, 2 * kSize, kSize)})
              {
                auto const screen = MakeTerrainScreen(heights, pos, 45.0, exaggeration, rect);
                TEST(screen.GetHeightToZ() != 0.0, ());
                auto const passes = shape->GetPasses(true /* isPerspective */, true /* routingMode */);
                TEST(passes.front().m_isHalo && passes.front().m_lift == 0.0f, ());
                for (auto const & pass : {passes.front(), passes.back()})  // The halo and the body.
                {
                  // Without the perspective: normalized z, up is negative.
                  glm::mat4 const view = glm::make_mat4x4(screen.Pto3dMatrix().m_data);
                  auto const toMap =
                      glm::inverse(view) * shape->CalculateTransform(screen, pass, dp::ApiVersion::OpenGLES3).first;
                  // The middle, both ends and the wheels.
                  for (glm::vec2 const & point :
                       {glm::vec2{0.0f, 0.0f}, {0.0f, 0.8f}, {0.0f, -0.8f}, {0.35f, 0.6f}, {-0.35f, -0.6f}})
                  {
                    glm::vec4 const q = toMap * glm::vec4(point, 0.0f, 1.0f);
                    m2::PointD const pixel((q.x / q.w + 1.0) * 0.5 * screen.PixelRect().SizeX(),
                                           (1.0 - q.y / q.w) * 0.5 * screen.PixelRect().SizeY());
                    double const over = screen.GetGroundZ(screen.PtoG(pixel)) - q.z / q.w;
                    // In pixels: neither over the ground nor in it.
                    TEST_LESS(std::fabs(over) * 0.5 * screen.PixelRectIn3d().SizeY(), 1.0,
                              (std::string(car.m_id), size, azimuth, grade, exaggeration, point.x, point.y));
                  }
                }
              }
            }
          }
        }

        // In a tunnel through a steep mountain the road is level, and so is the car.
        shape->SetAzimuth(0.0);
        auto const tunnel =
            MakeTerrainScreen(std::make_shared<PlaneField>(pos, 0.3, 0.3, true /* hasTunnel */), pos, 45.0, 1.0);
        ScreenBase level = tunnel;
        level.SetHeights(nullptr, 1.0);
        shape->SetPitch(0.0);
        auto const body = shape->GetPasses(true, true).back();
        for (glm::vec3 const & point : {glm::vec3{0.0f, 0.8f, 0.0f}, {0.35f, -0.6f, 0.0f}, {0.0f, 0.0f, -0.4f}})
        {
          auto const diff = GetOnScreen(*shape, tunnel, body, point) - GetOnScreen(*shape, level, body, point);
          TEST_LESS(glm::length(diff), 1e-3f, (std::string(car.m_id), size, point.y));
        }
      }
    }

    // A narrow tunnel with a mountain over it, a short bridge, a valley, a ridge and a wall.
    for (int const size : {100, 250})
    {
      auto const shape = TakeOverOnRender(
          f, LoadOnBackend(f, position_marker::GetCarDecl(position_marker::kCars[0], {std::nullopt, size})));
      shape->SetPosition(pos);
      shape->SetAzimuth(0.0);
      auto const body = shape->GetPasses(true, true).back();
      // Pixels of the map plane that a point is higher than without heights.
      auto const getRise = [&](ScreenBase const & screen, glm::vec2 const & point)
      {
        glm::mat4 const view = glm::make_mat4x4(screen.Pto3dMatrix().m_data);
        auto const q = glm::inverse(view) * shape->CalculateTransform(screen, body, dp::ApiVersion::OpenGLES3).first *
                       glm::vec4(point, 0.0f, 1.0f);
        return -q.z / q.w * 0.5 * screen.PixelRectIn3d().SizeY();
      };
      glm::vec2 const front{0.0f, 0.8f};
      glm::vec2 const rear{0.0f, -0.8f};
      glm::vec2 const right{0.35f, 0.0f};
      // The very heights of the app, with the soft edge of a tunnel. The mountain is on the right-hand side only.
      for (double const zoom : {15.0, 16.0, 17.0})
      {
        for (double const radius : {1.0e9, 400.0, 200.0})
        {
          for (double const shift : {0.0, 0.3, 0.7})  // Of a texel.
          {
            auto screen = MakeTerrainScreen(nullptr, pos, 45.0, 1.0, {0, 0, 1080, 2400}, zoom);
            auto const request = df::TerrainRenderer::CalculatePatch(screen);
            double const texel = request.m_texelSize;
            uint32_t constexpr kSide = df::TerrainPatch::kSide;
            m2::PointD const origin = request.m_origin + m2::PointD(shift, shift) * texel;
            std::vector<float> heights(kSide * kSide);
            for (uint32_t i = 0; i < heights.size(); ++i)
              heights[i] = origin.x + (i % kSide + 0.5) * texel > pos.x ? 700.0f : 390.0f;
            df::TerrainStructure tunnel;
            double const metre = mercator::Bounds::kDegreesInMeter / std::cos(math::DegToRad(mercator::YToLat(pos.y)));
            for (double y = -150.0; y <= 150.0; y += 10.0)
            {
              tunnel.m_points.push_back(pos + m2::PointD(y * y / (2.0 * radius), y) * metre);
              tunnel.m_heights.push_back(400.0f);
            }
            screen.SetHeights(std::make_shared<df::TerrainPatch>(origin, texel, heights, std::vector{tunnel}), 1.0);
            for (auto const & point : {front, rear, right})
              TEST_LESS(std::fabs(getRise(screen, point)), 3.0, (size, zoom, radius, shift, point.x, point.y));
          }
        }
      }

      auto const sloping = MakeTerrainScreen(std::make_shared<AnyField>(pos, [](m2::PointD const & m, bool isRoad)
      { return isRoad && std::fabs(m.x) < 5.0 ? 400.0 + 0.1 * m.y : 700.0; }),
                                             pos, 45.0, 1.0);
      TEST_ALMOST_EQUAL_ABS(getRise(sloping, front), -getRise(sloping, rear), 1.0, (size));
      TEST_GREATER(getRise(sloping, front), 2.0, (size));

      // Along a tunnel that climbs by 2%, seen from close: it does not nod on the steps of the heights.
      {
        double constexpr kZoom = 18.0;
        m2::RectI const rect(0, 0, 1080, 2400);
        double const metre = mercator::Bounds::kDegreesInMeter / std::cos(math::DegToRad(mercator::YToLat(pos.y)));
        auto const getClimb = [&](ScreenBase const & screen) { return getRise(screen, front) - getRise(screen, rear); };
        double const exact = getClimb(MakeTerrainScreen(
            std::make_shared<AnyField>(pos, [](m2::PointD const & m, bool) { return 400.0 + 0.02 * m.y; }), pos, 45.0,
            1.0, rect, kZoom));
        TEST_GREATER(exact, 0.5, (size));

        auto screen = MakeTerrainScreen(nullptr, pos, 45.0, 1.0, rect, kZoom);
        auto const request = df::TerrainRenderer::CalculatePatch(screen);
        std::vector<float> const heights(df::TerrainPatch::kSide * df::TerrainPatch::kSide, 700.0f);
        df::TerrainStructure tunnel;
        for (double const y : {-150.0, 150.0})
        {
          tunnel.m_points.push_back(pos + m2::PointD(0.0, y) * metre);
          tunnel.m_heights.push_back(static_cast<float>(400.0 + 0.02 * y));
        }
        screen.SetHeights(
            std::make_shared<df::TerrainPatch>(request.m_origin, request.m_texelSize, heights, std::vector{tunnel}),
            1.0);
        for (double y = -30.0; y <= 30.0; y += 1.0)
        {
          shape->SetPosition(pos + m2::PointD(0.0, y) * metre);
          TEST_GREATER(getClimb(screen), 0.5 * exact, (size, y));
          TEST_LESS(getClimb(screen), 2.0 * exact, (size, y));
        }
        shape->SetPosition(pos);
      }

      // A bridge shorter than the car, on a road that climbs.
      auto const bridge = MakeTerrainScreen(std::make_shared<AnyField>(pos, [](m2::PointD const & m, bool isRoad)
      { return 500.0 + 0.1 * m.y - (!isRoad && std::fabs(m.y) < 10.0 ? 30.0 : 0.0); }),
                                            pos, 45.0, 1.0);
      TEST_ALMOST_EQUAL_ABS(getRise(bridge, front), getRise(sloping, front), 1.0, (size));

      // On the map of a country it stays at its place in the valley.
      auto const wideValley = [](m2::PointD const & m, bool) { return 500.0 + 0.15 * std::fabs(m.y); };
      auto const zoomedOut =
          MakeTerrainScreen(std::make_shared<AnyField>(pos, wideValley), pos, 45.0, 1.0, {0, 0, kSize, kSize}, 9.0);
      TEST_LESS(getRise(zoomedOut, {0.0f, 0.0f}), size * 0.08, (size));

      // Across the bottom of a valley it stands on both ends, on a ridge on its middle.
      auto const valley = [](m2::PointD const & m, bool) { return 500.0 + 0.1 * std::fabs(m.y); };
      auto const ridge = [](m2::PointD const & m, bool) { return 500.0 - 0.1 * std::fabs(m.y); };
      auto const inValley = MakeTerrainScreen(std::make_shared<AnyField>(pos, valley), pos, 45.0, 1.0);
      TEST_GREATER(getRise(inValley, {0.0f, 0.0f}), 1.0, (size));
      // No end of it is in the slopes, which rise by 0.1.
      double const pixelsInUnit = [&]
      {
        glm::mat4 const view = glm::make_mat4x4(inValley.Pto3dMatrix().m_data);
        auto const m = glm::inverse(view) * shape->CalculateTransform(inValley, body, dp::ApiVersion::OpenGLES3).first;
        auto const f = m * glm::vec4(front, 0.0f, 1.0f);
        auto const b = m * glm::vec4(rear, 0.0f, 1.0f);
        return (f.y / f.w - b.y / b.w) * 0.5 * inValley.PixelRect().SizeY() / (front.y - rear.y);
      }();
      for (auto const & end : {front, rear})
      {
        double const slope = 0.1 * std::fabs(end.y) * pixelsInUnit;
        TEST_GREATER(getRise(inValley, end), slope - 0.5, (size, end.y));
        TEST_LESS(getRise(inValley, end), 2.0 * slope, (size, end.y));
      }
      auto const onRidge = MakeTerrainScreen(std::make_shared<AnyField>(pos, ridge), pos, 45.0, 1.0);
      TEST_LESS(std::fabs(getRise(onRidge, {0.0f, 0.0f})), 0.1, (size));

      // A wall in front of it is not a road: 0.4 is the most.
      auto const wall = MakeTerrainScreen(
          std::make_shared<AnyField>(pos, [](m2::PointD const & m, bool) { return 500.0 + 3.0 * m.y; }), pos, 45.0,
          1.0);
      auto const steep = MakeTerrainScreen(
          std::make_shared<AnyField>(pos, [](m2::PointD const & m, bool) { return 500.0 + 0.4 * m.y; }), pos, 45.0,
          1.0);
      TEST_ALMOST_EQUAL_ABS(getRise(wall, front), getRise(steep, front), 1.0, (size));
    }

    // The arrow is where the ground is, and does not lean.
    auto const arrow = TakeOverOnRender(f, LoadOnBackend(f, GetMarkers().front().m_decl));
    arrow->SetPosition(pos);
    arrow->SetAzimuth(0.0);
    auto const slope = MakeTerrainScreen(std::make_shared<PlaneField>(pos, 0.1, 0.2), pos, 45.0, 1.0);
    ScreenBase level = slope;
    level.SetHeights(nullptr, 1.0);
    auto const pass = arrow->GetPasses(true, true).back();
    for (glm::vec3 const & point : {glm::vec3{0.0f, 0.8f, 0.0f}, {0.35f, -0.6f, 0.0f}})
      TEST_LESS(glm::length(GetOnScreen(*arrow, slope, pass, point) - GetOnScreen(*arrow, level, pass, point)), 1e-4f,
                ());
  });
}

// Not a check: a car with a halo on a slope of the 3D terrain, with ARROW_TEST_IMAGES only.
UNIT_TEST(PositionMarkerGpu_TerrainPictures)
{
  char const * dir = std::getenv("ARROW_TEST_IMAGES");
  if (dir == nullptr)
    return;
  classificator::Load();
  df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
  SCOPE_GUARD(reset, &ResetAfterTest);

  m2::PointD const pos(1.0, 40.0);
  for (auto const style : {MapStyleVehicleDay3d, MapStyleVehicleNight3d})
  {
    SetStyle(style);
    dp::Color const ground(drule::GetCurrentRules().GetBgColor(17), 255);
    for (auto const & [what, grade] : {std::make_pair("climb", m2::PointD(0.0, 0.2)), {"side", {0.2, 0.05}}})
    {
      for (int const size : {100, 250})
      {
        auto const screen =
            MakeTerrainScreen(std::make_shared<PlaneField>(pos, grade.x, grade.y), pos, 50.0, 1.0 /* exaggeration */);
        // The map plane as squares, as the shaders lift it.
        QImage map(kSize, kSize, QImage::Format_RGB32);
        map.fill(QColor(ground.GetRed(), ground.GetGreen(), ground.GetBlue()));
        QPainter painter(&map);
        painter.setRenderHint(QPainter::Antialiasing);
        painter.setPen(QPen(QColor(128, 140, 150), 1));
        double const step = 40.0 * screen.GetScale();
        for (int i = -12; i <= 12; ++i)
        {
          for (int k = -12; k < 12; ++k)
          {
            auto const at = [&](int x, int y)
            {
              m2::PointD const p = screen.PtoP3d(screen.GtoP(pos + m2::PointD(x * step, y * step)));
              return QPointF(p.x, p.y);
            };
            painter.drawLine(at(i, k), at(i, k + 1));
            painter.drawLine(at(k, i), at(k + 1, i));
          }
        }
        painter.end();

        position_marker::CarLook const look{dp::Color(0x1E, 0x96, 0xF0, 0xFF), size};
        auto const decl = position_marker::GetCarDecl(position_marker::kCars[0], look);
        QImage drawn[2];
        for (int i : {0, 1})
        {
          df::test_support::ShapeTestFixture fixture;
          fixture.Render("marker-terrain-picture", kSize, kSize, [&](df::test_support::ShapeTestFixture & f)
          {
            f.SetBackground(i == 0 ? dp::Color::Black() : dp::Color::White());
            auto const shape = TakeOverOnRender(f, LoadOnBackend(f, decl));
            shape->SetPosition(pos);
            shape->SetAzimuth(0.0);
            f.AddDrawing([shape, screen](auto context, auto programs)
            { shape->Render(context, programs, screen, true /* routingMode */); });
          });
          drawn[i] = fixture.GetLastImage().convertToFormat(QImage::Format_RGB32);
        }
        if (drawn[0].isNull())
          return;  // No usable GL here.
        // How much of the ground shows through is what differs between the two.
        for (int y = 0; y < kSize; ++y)
        {
          for (int x = 0; x < kSize; ++x)
          {
            QColor const black = drawn[0].pixelColor(x, y);
            double const through = (drawn[1].pixelColor(x, y).green() - black.green()) / 255.0;
            QColor const under = map.pixelColor(x, y);
            auto const mix = [&](int over, int below)
            { return math::Clamp(static_cast<int>(over + through * below), 0, 255); };
            map.setPixelColor(x, y,
                              QColor(mix(black.red(), under.red()), mix(black.green(), under.green()),
                                     mix(black.blue(), under.blue())));
          }
        }
        map.save(QString::fromStdString(std::string(dir) + "/terrain-" + what + "-" + std::to_string(size) + "-" +
                                        DebugPrint(style) + ".png"));
      }
    }
  }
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

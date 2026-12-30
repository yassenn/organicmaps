#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/night3d_look.hpp"
#include "map/position_marker.hpp"

#include "indexer/map_style_reader.hpp"

#include "platform/platform.hpp"
#include "platform/settings.hpp"

#include "base/file_name_utils.hpp"
#include "base/scope_guard.hpp"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstdint>
#include <memory>
#include <string>

// The implementation is compiled in drape_frontend/arrow3d.cpp.
#include "3party/fast_obj/fast_obj.h"

namespace position_marker_tests
{
using position_marker::Kind;

std::string const kPeugeot = "car-peugeot-208-ii";
std::string const kRenault = "car-renault-megane-iv";
std::string const kFord = "car-ford-kuga-iii";

void ResetSettings()
{
  for (auto const key :
       {"PositionMarker", "PositionMarkerCar", "PositionMarkerConnectedCar", "PositionMarkerUseConnectedCar",
        "PositionMarkerHalo", "PositionMarkerHaloColor", "PositionMarkerCarSize", "PositionMarkerCarFollowsTilt",
        "PositionMarkerCarLowView", "Night3dLook", "Allow3d", "Buildings3d"})
    settings::Delete(key);
  GetStyleReader().SetCurrentStyle(kDefaultMapStyle);
}

std::string CarId()
{
  return std::string(position_marker::GetCar().m_id);
}

UNIT_TEST(PositionMarker_ArrowByDefault)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  TEST(position_marker::GetKind() == Kind::Arrow, ());
  TEST_EQUAL(position_marker::GetDecl().m_arrowMeshPath, "arrow2d.obj", ());

  // Those who had turned the 3D look on, which said it shows a car, stay on the arrow after the update too.
  settings::Set("Night3dLook", true);
  TEST(night3d_look::IsEnabled(), ());
  TEST(position_marker::GetKind() == Kind::Arrow, ());

  // Garbage is the arrow.
  settings::Set("PositionMarker", std::string("Boat"));
  TEST(position_marker::GetKind() == Kind::Arrow, ());

  // The first car is preselected but not shown.
  TEST_EQUAL(CarId(), kPeugeot, ());
  TEST(position_marker::GetPickedCarId().empty(), ());
}

UNIT_TEST(PositionMarker_SameInEveryLook)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  Framework framework({}, false /* loadMaps */);
  for (auto const kind : {Kind::Arrow, Kind::Car})
  {
    position_marker::SetKind(kind);
    std::string const mesh = kind == Kind::Car ? kPeugeot + ".obj" : "arrow2d.obj";
    for (bool const look3d : {false, true})
    {
      framework.SetNight3dLook(look3d);
      for (auto const style : {MapStyleDefaultLight, MapStyleDefaultDark, MapStyleVehicleLight, MapStyleVehicleDark,
                               MapStyleOutdoorsLight, MapStyleOutdoorsDark})
      {
        framework.SetMapStyle(style);
        TEST_EQUAL(position_marker::GetDecl().m_arrowMeshPath, mesh, (style, look3d));
        TEST(position_marker::GetKind() == kind, (style, look3d));
      }
    }
    framework.UpdatePositionMarker();  // Harmless without the drape engine.
  }
}

UNIT_TEST(PositionMarker_PickedCarWins)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  // Nothing known: the first one.
  TEST_EQUAL(CarId(), kPeugeot, ());

  TEST(position_marker::SetConnectedCarId(kFord), ());
  TEST_EQUAL(CarId(), kFord, ("The connected car"));
  TEST_EQUAL(position_marker::GetConnectedCarId(), kFord, ("Remembered"));

  TEST(position_marker::SetPickedCarId(kRenault), ());
  TEST_EQUAL(CarId(), kRenault, ("The user's pick wins"));
  TEST(position_marker::SetConnectedCarId(kPeugeot), ());
  TEST_EQUAL(CarId(), kRenault, ("Also over a car connected later"));

  TEST(!position_marker::IsConnectedCarUsed(), ());

  position_marker::UseConnectedCar(true);
  TEST_EQUAL(CarId(), kPeugeot, ("The connected car again"));
  TEST(position_marker::SetConnectedCarId(kFord), ());
  TEST_EQUAL(CarId(), kFord, ());

  TEST(position_marker::SetConnectedCarId({}), ("Connected to a car we do not have"));
  TEST_EQUAL(CarId(), kRenault, ("The user's pick is still known"));

  position_marker::UseConnectedCar(false);
  TEST_EQUAL(CarId(), kRenault, ());

  TEST(!position_marker::SetPickedCarId("car-unknown"), ());
  TEST(!position_marker::SetPickedCarId({}), ());
  TEST(!position_marker::SetConnectedCarId("car-unknown"), ());
  TEST_EQUAL(position_marker::GetPickedCarId(), kRenault, ());

  // A car that was taken out of the app does not stay picked.
  settings::Set("PositionMarkerCar", std::string("car-unknown"));
  TEST(position_marker::GetPickedCarId().empty(), ());
  TEST_EQUAL(CarId(), kPeugeot, ());
}

UNIT_TEST(PositionMarker_HaloAndSizeOfTheCar)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);
  position_marker::SetKind(Kind::Car);

  // As the car always was, but no shadow.
  auto decl = position_marker::GetDecl();
  TEST(!decl.m_enableShadow && !decl.m_haloColor && decl.m_outlineColor, ());
  TEST_EQUAL(decl.m_scale.x, 1.0f, ());
  TEST_EQUAL(position_marker::GetExtraRoom(), 0.0, ());

  // The colour is remembered while the halo is off.
  position_marker::SetHaloColor(0xE53935);
  TEST(!position_marker::GetDecl().m_haloColor, ());
  position_marker::EnableHalo(true);
  TEST(position_marker::GetDecl().m_haloColor == dp::Color(0xE5, 0x39, 0x35, 0xFF), ());
  position_marker::EnableHalo(false);
  TEST(!position_marker::GetDecl().m_haloColor, ());
  position_marker::EnableHalo(true);

  position_marker::SetCarSize(250);
  decl = position_marker::GetDecl();
  TEST(decl.m_scale.x == 2.5f && decl.m_scale.y == 2.5f && decl.m_scale.z == 2.5f, ());
  TEST_ALMOST_EQUAL_ABS(position_marker::GetExtraRoom(), 1.5, 1e-9, ());
  position_marker::SetCarSize(50);
  TEST_EQUAL(position_marker::GetDecl().m_scale.x, 0.5f, ());
  TEST_EQUAL(position_marker::GetExtraRoom(), 0.0, ());
  position_marker::SetCarSize(1000);
  TEST_EQUAL(position_marker::GetCarSize(), position_marker::kMaxCarSize, ());
  position_marker::SetCarSize(-5);
  TEST_EQUAL(position_marker::GetCarSize(), position_marker::kMinCarSize, ());

  // Broken settings.
  settings::Set("PositionMarkerCarSize", std::string("big"));
  settings::Set("PositionMarkerHaloColor", std::string("red"));
  TEST_EQUAL(position_marker::GetCarSize(), 100, ());
  TEST(position_marker::GetHaloColor() == dp::Color(0x1E, 0x96, 0xF0, 0xFF), ());

  // Nothing of it is for the arrow.
  position_marker::SetCarSize(250);
  position_marker::SetKind(Kind::Arrow);
  decl = position_marker::GetDecl();
  TEST(!decl.m_haloColor, ());
  TEST_EQUAL(decl.m_scale.x, 1.0f, ());
  TEST_EQUAL(position_marker::GetExtraRoom(), 0.0, ());
}

UNIT_TEST(PositionMarker_ViewOfTheCar)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);
  position_marker::SetKind(Kind::Car);

  TEST(position_marker::IsTiltFollowed() && !position_marker::IsLowViewEnabled(), ());
  TEST(position_marker::GetDecl().m_view == df::Arrow3dView::MapTilt, ());

  // As the app reads them at its start.
  for (bool const follow : {false, true})
  {
    for (bool const low : {false, true})
    {
      settings::Set("PositionMarkerCarFollowsTilt", follow);
      settings::Set("PositionMarkerCarLowView", low);
      auto const wanted = !follow ? df::Arrow3dView::Camera : low ? df::Arrow3dView::Low : df::Arrow3dView::MapTilt;
      TEST(position_marker::GetDecl().m_view == wanted, (follow, low));
      TEST_EQUAL(position_marker::IsTiltFollowed(), follow, ());
      TEST_EQUAL(position_marker::IsLowViewEnabled(), low, ());
    }
  }

  // The low view is remembered while the tilt is not followed.
  position_marker::EnableLowView(true);
  position_marker::FollowTilt(false);
  TEST(position_marker::IsLowViewEnabled(), ());
  TEST(position_marker::GetView() == df::Arrow3dView::Camera, ());
  position_marker::FollowTilt(true);
  TEST(position_marker::GetView() == df::Arrow3dView::Low, ());

  // Broken settings.
  settings::Set("PositionMarkerCarFollowsTilt", std::string("maybe"));
  settings::Set("PositionMarkerCarLowView", std::string("maybe"));
  TEST(position_marker::GetView() == df::Arrow3dView::MapTilt, ());
}

using MeshPtr = std::unique_ptr<fastObjMesh, decltype(&fast_obj_destroy)>;

MeshPtr LoadBundledMesh(std::string const & name)
{
  auto const path = base::JoinPath(GetPlatform().ResourcesDir(), "symbols", "default", name);
  return {fast_obj_read(path.c_str()), &fast_obj_destroy};
}

UNIT_TEST(PositionMarker_CarMeshesAreValid)
{
  TEST_EQUAL(position_marker::kCars.front().m_id, kPeugeot, ());
  for (auto const & car : position_marker::kCars)
  {
    auto const decl = position_marker::GetCarDecl(car);
    TEST(decl.m_loadFromDefaultResourceFolder && decl.m_enableOutline && decl.m_outlineColor, (car.m_id));
    // Debug builds abort on a texture with another size, see StaticTexture. Both are in the first chunk of a PNG.
    std::string png;
    GetStyleReader().GetDefaultResourceReader(decl.m_arrowMeshTexturePath).ReadAsString(png);
    TEST_GREATER(png.size(), 24, (car.m_id));
    for (size_t const at : {16, 20})
    {
      uint32_t size = 0;
      for (size_t i = 0; i < 4; ++i)
        size = size << 8 | static_cast<uint8_t>(png[at + i]);
      TEST(std::has_single_bit(size), (car.m_id, size));
    }

    for (auto const & name : {decl.m_arrowMeshPath, decl.m_shadowMeshPath})
    {
      auto const mesh = LoadBundledMesh(name);
      TEST(mesh != nullptr, (name));
      TEST_GREATER(mesh->face_count, 0, (name));
      TEST_EQUAL(mesh->index_count, mesh->face_count * 3, (name, "Only triangles are drawn"));
      // It is drawn twice every frame, and 20000 triangles take 2 MB of the graphics memory.
      TEST_LESS(mesh->face_count, 20000, (name));
      // Index 0 is a dummy; without texture coordinates the shadow is dropped and the car is not textured.
      TEST_GREATER(mesh->position_count, 1, (name));
      TEST_GREATER(mesh->normal_count, 1, (name));
      TEST_GREATER(mesh->texcoord_count, 1, (name));

      float minX = 100, maxX = -100, minY = 100, maxY = -100, minZ = 100, maxZ = -100;
      for (uint32_t i = 0; i < mesh->index_count; ++i)
      {
        auto const & index = mesh->indices[i];
        TEST(index.p > 0 && index.p < mesh->position_count, (name, i));
        TEST(index.n > 0 && index.n < mesh->normal_count, (name, i));
        TEST(index.t > 0 && index.t < mesh->texcoord_count, (name, i));
        float const * p = mesh->positions + index.p * 3;
        TEST(std::isfinite(p[0]) && std::isfinite(p[1]) && std::isfinite(p[2]), (name, i));
        minX = std::min(minX, p[0]);
        maxX = std::max(maxX, p[0]);
        minY = std::min(minY, p[1]);
        maxY = std::max(maxY, p[1]);
        minZ = std::min(minZ, p[2]);
        maxZ = std::max(maxZ, p[2]);
      }

      // Symmetric, longer than wide, more of it ahead of the position (y is the heading), standing on the ground
      // (-z is up) and, without the halo, about as big as the default 2.4 x 3 arrow.
      TEST_ALMOST_EQUAL_ABS(minX, -maxX, 0.02f, (name));
      TEST_GREATER(maxY - minY, 1.5f * (maxX - minX), (name));
      TEST_GREATER(maxY, -minY, (name));
      TEST_LESS(maxY - minY, 4.0f, (name));
      TEST_LESS_OR_EQUAL(maxZ, 0.02f, (name));
      TEST_GREATER(minZ, -1.5f, (name));
    }
  }
}

UNIT_TEST(PositionMarker_FlatArrowMeshIsValid)
{
  auto const decl = position_marker::GetArrowDecl();
  TEST(!decl.m_enableShadow && decl.m_enableOutline, ());
  TEST(!decl.m_outlineColor, ("The arrow keeps the outline of the map style"));
  TEST(decl.m_arrowMeshTexturePath.empty(), ());
  auto const mesh = LoadBundledMesh(decl.m_arrowMeshPath);
  TEST(mesh != nullptr, ());
  TEST_EQUAL(mesh->face_count, 4, ());
  TEST_GREATER(mesh->normal_count, 1, ("The engine refuses a mesh without normals"));
  // Flat: every point lies on the map plane.
  for (uint32_t i = 1; i < mesh->position_count; ++i)
    TEST_EQUAL(mesh->positions[i * 3 + 2], 0.0f, (i));
  TEST(LoadBundledMesh(decl.m_shadowMeshPath) != nullptr, ());
}
}  // namespace position_marker_tests

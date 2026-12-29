#pragma once

#include "drape_frontend/drape_engine_params.hpp"

#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>

// What marks the driver's position on the map: the flat 2D arrow or a small model of a car. A setting of its own,
// the same in day and night mode, with and without the 3D look, on the phone and on Android Auto.
namespace position_marker
{
enum class Kind
{
  Arrow,
  Car
};

/// The files of a car are data/symbols/default/<m_id>.obj, <m_id>-shadow.obj and <m_id>.png, made by
/// tools/python/night3d/generate_cars.py. Replacing them replaces the car.
struct Car
{
  std::string_view m_id;
  /// Of the line around the car: light for a dark car, dark for a light one, so that it stands out on every map.
  /// The halo replaces it.
  dp::Color m_outline;
};

/// In the order of the picker, the first one is the default.
extern std::array<Car, 3> const kCars;

Kind GetKind();
void SetKind(Kind kind);

/// The car to draw: the connected one if it is used and known, else the one picked by the user, else the first.
Car const & GetCar();

/// Empty when the user has not picked a car.
std::string GetPickedCarId();
/// The pick wins over the connected car from now on. Returns false and changes nothing if there is no such car.
bool SetPickedCarId(std::string const & id);

/// Whether the connected car is drawn when it is known. On until the user picks a car or turns it off.
bool IsConnectedCarUsed();
/// Keeps the user's pick, it is drawn when the connected car is not known.
void UseConnectedCar(bool use);

/// The last car told by Android Auto that is one of ours; it is remembered after the car is disconnected.
std::string GetConnectedCarId();
/// Empty |id|: the connected car is none of ours.
bool SetConnectedCarId(std::string const & id);

/// A soft glow around the car, off until the user turns it on. Its colour is remembered while it is off.
uint32_t constexpr kDefaultHaloColor = 0x1E96F0;
bool IsHaloEnabled();
void EnableHalo(bool enable);
dp::Color GetHaloColor();
/// |rgb| is 0xRRGGBB.
void SetHaloColor(uint32_t rgb);

/// Of the car and its halo, in percent. The arrow keeps its size.
int constexpr kMinCarSize = 50;
int constexpr kDefaultCarSize = 100;
int constexpr kMaxCarSize = 250;
int GetCarSize();
/// Limited to the sizes above.
void SetCarSize(int percent);

/// Whether the car is seen as far off its top as the map is tilted. Else by the camera of the map, more from above. On
/// until the user turns it off.
bool IsTiltFollowed();
void FollowTilt(bool follow);
/// Whether the car is seen from even lower on a tilted map. Off until the user turns it on, remembered while the tilt
/// is not followed, but not used then.
bool IsLowViewEnabled();
void EnableLowView(bool enable);
df::Arrow3dView GetView();

/// How much more room than usual the marker needs behind the position: 0.5 for a car of 150%, 0 for a small one.
double GetExtraRoom();

struct CarLook
{
  std::optional<dp::Color> m_halo;
  int m_size = kDefaultCarSize;
  df::Arrow3dView m_view = df::Arrow3dView::MapTilt;
};

df::Arrow3dCustomDecl GetArrowDecl();
df::Arrow3dCustomDecl GetCarDecl(Car const & car, CarLook const & look = {});
/// The marker to draw now.
df::Arrow3dCustomDecl GetDecl();
}  // namespace position_marker

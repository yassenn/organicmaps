#pragma once

#include "drape_frontend/drape_engine_params.hpp"

#include <array>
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

df::Arrow3dCustomDecl GetArrowDecl();
df::Arrow3dCustomDecl GetCarDecl(Car const & car);
/// The marker to draw now.
df::Arrow3dCustomDecl GetDecl();
}  // namespace position_marker

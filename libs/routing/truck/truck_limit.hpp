#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace routing::truck
{
/// In the order of hazard-service's truck/tags.py and of LimitKind in the Android app.
enum class LimitKind : uint8_t
{
  Height,
  Weight,
  Axle,
  Length,
  Width,
  Ban,
  Unsuitable,
  UnknownHeight,
  UnsignedHeight,
  Count
};

/// What a road says about trucks.
struct Limit
{
  LimitKind m_kind = LimitKind::Height;
  /// Centimetres, 10 kg, or for a ban the weight it starts above (0 = every truck).
  uint32_t m_value = 0;
  /// 0 both ways, 1 along the line, 2 against it.
  uint8_t m_direction = 0;
  bool m_atCertainTimes = false;
  /// Trucks with a destination there may pass.
  bool m_exceptDestination = false;
};

/// The driver's truck in centimetres and units of 10 kg; nullopt = not entered, so limits of that kind can't be
/// checked.
struct Profile
{
  std::optional<uint32_t> m_height;
  std::optional<uint32_t> m_weight;
  std::optional<uint32_t> m_length;
  std::optional<uint32_t> m_width;
  std::optional<uint32_t> m_axle;

  bool operator==(Profile const &) const = default;

  /// Whether |limit| is one this truck may not pass. The same rule as TruckProfile.isStoppedBy in the Android app;
  /// data/test_data/trucks/stopped_by.txt holds both to it.
  bool IsStoppedBy(Limit const & limit) const;

  /// Whether routes go around |limit|. Limits at certain times and mere advice are only warned about.
  bool IsAvoiding(Limit const & limit) const;

  /// nullopt while the truck limits are switched off.
  static std::optional<Profile> LoadFromSettings();
  static void SaveToSettings(std::optional<Profile> const & profile);

  std::string ToString() const;
  static std::optional<Profile> FromString(std::string const & s);
};

std::string DebugPrint(LimitKind kind);
std::string DebugPrint(Limit const & limit);
std::string DebugPrint(Profile const & profile);
}  // namespace routing::truck

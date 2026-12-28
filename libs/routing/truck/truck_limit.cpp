#include "routing/truck/truck_limit.hpp"

#include "platform/settings.hpp"

#include "base/assert.hpp"
#include "base/string_utils.hpp"

#include <array>
#include <sstream>
#include <string_view>

namespace routing::truck
{
namespace
{
std::string_view constexpr kTruckProfileKey = "TruckProfileForRouting";
}  // namespace

bool Profile::IsStoppedBy(Limit const & limit) const
{
  auto const exceeds = [&limit](std::optional<uint32_t> const & own) { return own && *own > limit.m_value; };
  switch (limit.m_kind)
  {
  case LimitKind::Height: return exceeds(m_height);
  case LimitKind::Weight: return exceeds(m_weight);
  case LimitKind::Axle: return exceeds(m_axle);
  case LimitKind::Length: return exceeds(m_length);
  case LimitKind::Width: return exceeds(m_width);
  // Some bans start above a weight: without the truck's weight it may be meant.
  case LimitKind::Ban: return !m_weight || limit.m_value == 0 || *m_weight > limit.m_value;
  case LimitKind::Unsuitable: return true;
  case LimitKind::UnknownHeight:
  case LimitKind::UnsignedHeight: return false;
  case LimitKind::Count: break;
  }
  UNREACHABLE();
}

bool Profile::IsAvoiding(Limit const & limit) const
{
  return !limit.m_atCertainTimes && limit.m_kind != LimitKind::Unsuitable && IsStoppedBy(limit);
}

// static
std::optional<Profile> Profile::LoadFromSettings()
{
  std::string s;
  if (!settings::Get(kTruckProfileKey, s))
    return {};
  return FromString(s);
}

// static
void Profile::SaveToSettings(std::optional<Profile> const & profile)
{
  settings::Set(kTruckProfileKey, profile ? profile->ToString() : std::string());
}

std::string Profile::ToString() const
{
  std::ostringstream out;
  for (auto const * value : {&m_height, &m_weight, &m_length, &m_width, &m_axle})
    out << value->value_or(0) << ';';
  return out.str();
}

// static
std::optional<Profile> Profile::FromString(std::string const & s)
{
  Profile p;
  std::array const values = {&p.m_height, &p.m_weight, &p.m_length, &p.m_width, &p.m_axle};
  size_t count = 0;
  bool isValid = true;
  strings::Tokenize(s, ";", [&](std::string_view token)
  {
    uint32_t value = 0;
    if (count >= values.size() || !strings::to_uint(token, value))
    {
      isValid = false;
      return;
    }
    if (value > 0)
      *values[count] = value;
    ++count;
  });
  if (!isValid || count != values.size())
    return {};
  return p;
}

std::string DebugPrint(LimitKind kind)
{
  switch (kind)
  {
  case LimitKind::Height: return "Height";
  case LimitKind::Weight: return "Weight";
  case LimitKind::Axle: return "Axle";
  case LimitKind::Length: return "Length";
  case LimitKind::Width: return "Width";
  case LimitKind::Ban: return "Ban";
  case LimitKind::Unsuitable: return "Unsuitable";
  case LimitKind::UnknownHeight: return "UnknownHeight";
  case LimitKind::UnsignedHeight: return "UnsignedHeight";
  case LimitKind::Count: return "Count";
  }
  UNREACHABLE();
}

std::string DebugPrint(Limit const & limit)
{
  std::ostringstream out;
  out << DebugPrint(limit.m_kind) << ' ' << limit.m_value << " direction " << static_cast<int>(limit.m_direction);
  if (limit.m_atCertainTimes)
    out << " at certain times";
  if (limit.m_exceptDestination)
    out << " except destination";
  return out.str();
}

std::string DebugPrint(Profile const & profile)
{
  return "truck::Profile [" + profile.ToString() + "]";
}
}  // namespace routing::truck

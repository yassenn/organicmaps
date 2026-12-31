#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_meta.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"
#include "geometry/rect2d.hpp"

#include "opening_hours/opening_hours.hpp"

#include <algorithm>
#include <array>
#include <ctime>
#include <string>
#include <utility>
#include <vector>

namespace
{
// Order matches OfflinePois.KIND_* bits on the Java side.
constexpr std::array<std::string_view, 12> kKinds = {"fuel",       "hospital",  "clinic",           "pharmacy",
                                                     "police",     "parking",   "charging_station", "restaurant",
                                                     "fast_food",  "cafe",      "services",         "rest_area"};
// The last ones are highway=*, the others amenity=*.
constexpr size_t kFirstHighwayKind = 10;
constexpr size_t kFieldsPerPoi = 8;

struct Poi
{
  double m_distance;
  std::array<std::string, kFieldsPerPoi> m_fields;
};

std::string OpenState(std::string const & hours)
{
  if (hours.empty())
    return "unknown";
  osmoh::OpeningHours const oh(hours);
  if (!oh.IsValid())
    return "unknown";
  time_t const now = time(nullptr);
  if (oh.IsOpen(now))
    return "open";
  if (oh.IsClosed(now))
    return "closed";
  return "unknown";
}
/// A parking nobody else may use, or a charging point for bicycles, is no place to stop at with a car.
bool IsForCars(Classificator const & c, uint32_t type)
{
  auto const name = c.GetReadableObjectName(type);
  return !name.ends_with("-private") && !name.ends_with("-no-access") && !name.ends_with("-bicycle");
}
}  // namespace

extern "C"
{
// Returns kFieldsPerPoi strings per place: kind, lat, lon, name, phone, opening hours, brand, open state.
// Nearest to the centre of the box first. Reads the downloaded maps only.
JNIEXPORT jobjectArray Java_app_organicmaps_sdk_scar_OfflinePois_nativeFind(JNIEnv * env, jclass, jdouble minLat,
                                                                             jdouble minLon, jdouble maxLat,
                                                                             jdouble maxLon, jint kindsMask, jint limit)
{
  std::vector<Poi> found;
  // A screen restored before the map engine is up must get an empty answer, not a crash.
  if (!g_framework || limit <= 0 || minLat >= maxLat || minLon >= maxLon)
    return jni::ToJavaStringArray(env, std::vector<std::string>());

  auto const & c = classif();
  std::array<uint32_t, kKinds.size()> types{};
  for (size_t i = 0; i < kKinds.size(); ++i)
    types[i] = c.GetTypeByPath(std::vector<std::string_view>{i < kFirstHighwayKind ? "amenity" : "highway", kKinds[i]});

  m2::RectD const rect(mercator::FromLatLon(minLat, minLon), mercator::FromLatLon(maxLat, maxLon));
  m2::PointD const center = rect.Center();

  frm()->GetDataSource().ForEachInRect([&](FeatureType & ft)
  {
    int kind = -1;
    ft.ForEachType([&](uint32_t const fullType)
    {
      uint32_t type = fullType;
      ftype::TruncValue(type, 2);
      for (size_t i = 0; i < types.size(); ++i)
        if (kind < 0 && type == types[i] && (kindsMask & (1 << i)) != 0 && IsForCars(c, fullType))
          kind = static_cast<int>(i);
    });
    if (kind < 0)
      return;

    m2::PointD const point = feature::GetCenter(ft);
    if (!rect.IsPointInside(point))
      return;

    std::string const hours(ft.GetMetadata(feature::Metadata::FMD_OPEN_HOURS));
    std::string brand(ft.GetMetadata(feature::Metadata::FMD_BRAND));
    if (brand.empty())
      brand = std::string(ft.GetMetadata(feature::Metadata::FMD_OPERATOR));

    Poi poi;
    poi.m_distance = point.SquaredLength(center);
    poi.m_fields = {std::string(kKinds[kind]),
                    std::to_string(mercator::YToLat(point.y)),
                    std::to_string(mercator::XToLon(point.x)),
                    std::string(ft.GetReadableName()),
                    std::string(ft.GetMetadata(feature::Metadata::FMD_PHONE_NUMBER)),
                    hours,
                    std::move(brand),
                    OpenState(hours)};
    found.push_back(std::move(poi));
  }, rect, scales::GetUpperScale());

  std::sort(found.begin(), found.end(), [](Poi const & a, Poi const & b) { return a.m_distance < b.m_distance; });
  if (found.size() > static_cast<size_t>(limit))
    found.resize(static_cast<size_t>(limit));

  std::vector<std::string> flat;
  flat.reserve(found.size() * kFieldsPerPoi);
  for (auto & poi : found)
    for (auto & field : poi.m_fields)
      flat.push_back(std::move(field));
  return jni::ToJavaStringArray(env, flat);
}
}  // extern "C"

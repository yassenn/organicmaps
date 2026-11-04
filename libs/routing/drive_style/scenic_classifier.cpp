#include "routing/drive_style/scenic_classifier.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature_data.hpp"

#include "base/small_map.hpp"

#include <initializer_list>
#include <string_view>
#include <vector>

namespace routing
{
namespace drivestyle
{
namespace
{
using MaskMap = base::SmallMap<uint32_t, ScenicMask>;

/// OSM type paths that make a road scenic, grouped by the flag they set. Only the first two
/// components are keyed, so landuse=forest|coniferous and leisure=park share their parent's flag.
MaskMap BuildMaskMap()
{
  Classificator const & c = classif();
  MaskMap m;
  auto const add = [&](std::initializer_list<std::string_view> path, ScenicMask mask)
  {
    std::vector<std::string_view> const v(path);
    uint32_t const type = c.GetTypeByPathSafe(v);
    if (type != Classificator::INVALID_TYPE)
      m.Insert(type, mask);
  };

  add({"tourism", "viewpoint"}, kScenicViewpoint);
  add({"tourism", "attraction"}, kScenicViewpoint);
  add({"tourism", "camp_site"}, kScenicViewpoint);

  add({"leisure", "park"}, kScenicPark);
  add({"leisure", "garden"}, kScenicPark);
  add({"leisure", "common"}, kScenicPark);

  add({"landuse", "forest"}, kScenicForest);
  add({"natural", "wood"}, kScenicForest);

  add({"natural", "water"}, kScenicWater);
  add({"natural", "bay"}, kScenicWater);
  add({"natural", "beach"}, kScenicWater);
  add({"natural", "coastline"}, kScenicWater);
  add({"waterway", "riverbank"}, kScenicWater);

  add({"leisure", "nature_reserve"}, kScenicProtected);
  add({"boundary", "protected_area"}, kScenicProtected);

  add({"natural", "peak"}, kScenicRidge);
  add({"natural", "bare_rock"}, kScenicRidge);
  add({"natural", "scrub"}, kScenicRidge);
  add({"natural", "wetland"}, kScenicRidge);
  add({"natural", "spring"}, kScenicRidge);

  m.FinishBuilding();
  return m;
}

MaskMap const & GetMaskMap()
{
  static MaskMap const instance = BuildMaskMap();
  return instance;
}
}  // namespace

ScenicMask ClassifyScenic(feature::TypesHolder const & types)
{
  MaskMap const & map = GetMaskMap();
  ScenicMask mask = kScenicNone;
  for (uint32_t const type : types)
  {
    uint32_t t = type;
    ftype::TruncValue(t, 2);
    if (auto const * res = map.Find(t))
      mask |= *res;
  }
  return mask;
}

}  // namespace drivestyle
}  // namespace routing

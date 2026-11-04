#pragma once

#include "routing/drive_style/drive_style.hpp"

namespace feature
{
class TypesHolder;
}  // namespace feature

namespace routing
{
namespace drivestyle
{
/// Maps a feature's OSM types (highway class is ignored here; scenic tags only) to a ScenicMask,
/// using a fixed classification table built once on first use. Types that do not carry any scenic
/// meaning return kScenicNone. The table uses 2-component types, matching RoutingOptionsClassifier.
ScenicMask ClassifyScenic(feature::TypesHolder const & types);

}  // namespace drivestyle
}  // namespace routing

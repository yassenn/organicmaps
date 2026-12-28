#include "testing/testing.hpp"

#include "routing/routing_integration_tests/routing_test_tools.hpp"

#include "routing/checkpoints.hpp"
#include "routing/index_router.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/vehicle_mask.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/timer.hpp"

#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace travel_time_real_maps_tests
{
// Times of car routes on real maps, to compare with measured ones. SCAR_MAPS names the folder with the maps
// (World.mwm included), SCAR_TRIPS a file with a trip per line: "label unixTime fromLat fromLon toLat toLon".
// Writes "label unixTime km minutes buildMs" next to it, into <SCAR_TRIPS>.out.
UNIT_TEST(TravelTime_RealMaps)
{
  char const * maps = std::getenv("SCAR_MAPS");
  char const * trips = std::getenv("SCAR_TRIPS");
  if (!maps || !trips)
    return;

  std::vector<platform::LocalCountryFile> files;
  for (auto const & entry : std::filesystem::directory_iterator(maps))
  {
    if (entry.path().extension() != ".mwm" || entry.path().stem() == "WorldCoasts")
      continue;
    platform::LocalCountryFile file(maps, platform::CountryFile(entry.path().stem().string()), 260714);
    file.SyncWithDisk();
    files.push_back(std::move(file));
  }
  integration::VehicleRouterComponents components(files, routing::VehicleType::Car);
  auto & router = static_cast<routing::IndexRouter &>(components.GetRouter());

  std::ifstream in(trips);
  std::ofstream out(std::string(trips) + ".out");
  std::string label;
  int64_t departure = 0;
  double fromLat = 0.0, fromLon = 0.0, toLat = 0.0, toLon = 0.0;
  while (in >> label >> departure >> fromLat >> fromLon >> toLat >> toLon)
  {
    LOG(LINFO, ("Trip", label));
    router.SetCurrentTimeGetter([departure] { return static_cast<time_t>(departure); });
    routing::RouterDelegate delegate;
    routing::RoutesResult result("travel_time", 0 /* routes id */);
    base::Timer const timer;
    auto const code = router.CalculateRoute(
        routing::Checkpoints(mercator::FromLatLon(fromLat, fromLon), mercator::FromLatLon(toLat, toLon)),
        m2::PointD::Zero(), false /* adjust */, false /* needAlternatives */, delegate, result);
    if (code != routing::RouterResultCode::NoError || !result.IsValid())
    {
      out << label << "\tfailed " << routing::ToString(code) << std::endl;
      continue;
    }
    auto const & segments = result.GetActive().GetRouteSegments();
    out << label << '\t' << departure << '\t' << segments.back().GetDistFromBeginningMeters() / 1000.0 << '\t'
        << result.GetActive().GetTotalTimeSec() / 60.0 << '\t' << timer.ElapsedMilliseconds() << std::endl;
  }
}
}  // namespace travel_time_real_maps_tests

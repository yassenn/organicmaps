#pragma once

#include "routing/regions_decl.hpp"
#include "routing/router_delegate.hpp"

#include "base/thread.hpp"

#include <functional>
#include <memory>
#include <set>
#include <string>

namespace routing
{
using LocalFileCheckerFn = std::function<bool(std::string const &)>;

// Encapsulates generation of mwm names of absent regions needed for building the route between
// |checkpoints|. For this purpose the new thread is used.
class AbsentRegionsFinder
{
public:
  AbsentRegionsFinder(CountryFileGetterFn countryFileGetter, LocalFileCheckerFn localFileChecker,
                      std::shared_ptr<NumMwmIds> numMwmIds, DataSource & dataSource);
  ~AbsentRegionsFinder();

  // Creates new thread |m_routerThread| and starts routing in it.
  RouterResultCode GenerateAbsentRegions(Checkpoints const & checkpoints, RouterDelegate const & delegate);

  using RegionsSetT = std::set<std::string>;

  // Waits for the routing thread |m_routerThread| to finish and returns results from it.
  // |pathM| gets the length of the way through them, see RegionsRouter::GetPathLengthM().
  RegionsSetT GetAllRegions(double * pathM = nullptr);
  // Waits for the results from GetAllRegions() and returns only regions absent on the device.
  // |foundRouteM| is the length of the route already found without them, 0 when there is none.
  RegionsSetT GetAbsentRegions(double foundRouteM = 0.0);

  // The graph of the regions knows no ferries: across a strait it goes round the whole sea, through
  // dozens of maps. They are of no use when the found route is much shorter.
  static bool IsBetterRoutePossible(double foundRouteM, double regionsPathM);

private:
  CountryFileGetterFn const m_countryFileGetterFn;
  LocalFileCheckerFn const m_localFileCheckerFn;

  RegionsSetT m_absentRegions;
  // From checkpoint to checkpoint in straight lines.
  double m_directM = 0.0;

  std::shared_ptr<NumMwmIds> m_numMwmIds;
  DataSource & m_dataSource;

  std::unique_ptr<threads::Thread> m_routerThread;
};
}  // namespace routing

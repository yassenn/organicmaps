#include "routing/absent_regions_finder.hpp"
#include "routing/regions_router.hpp"

#include "geometry/mercator.hpp"

namespace routing
{
AbsentRegionsFinder::AbsentRegionsFinder(CountryFileGetterFn countryFileGetter, LocalFileCheckerFn localFileChecker,
                                         std::shared_ptr<NumMwmIds> numMwmIds, DataSource & dataSource)
  : m_countryFileGetterFn(std::move(countryFileGetter))
  , m_localFileCheckerFn(std::move(localFileChecker))
  , m_numMwmIds(std::move(numMwmIds))
  , m_dataSource(dataSource)
{
  CHECK(m_countryFileGetterFn, ());
  CHECK(m_localFileCheckerFn, ());
}

AbsentRegionsFinder::~AbsentRegionsFinder()
{
  // Make sure the routing thread does not outlive the RouterDelegate it references via
  // RegionsRouter::m_delegate. Otherwise the detached thread may call IsCancelled() on
  // an already-destroyed Cancellable::m_mutex and abort.
  if (m_routerThread)
    m_routerThread->Cancel();
}

RouterResultCode AbsentRegionsFinder::GenerateAbsentRegions(Checkpoints const & checkpoints,
                                                            RouterDelegate const & delegate)
{
  m_absentRegions.clear();
  m_directM = 0.0;
  if (m_routerThread)
  {
    m_routerThread->Cancel();
    m_routerThread.reset();
  }

  std::string currCountry, prevCountry;
  bool differentRegions = false;

  auto const & points = checkpoints.GetPoints();
  for (size_t i = 0; i < points.size(); ++i)
  {
    auto const & checkpoint = points[i];
    currCountry = m_countryFileGetterFn(checkpoint);
    if (currCountry.empty())
    {
      // Mostly a point in the open sea: no road is near it, and the user can pick another one.
      /// @todo We can move checkpoint to the nearest Region's polygon here.
      LOG(LWARNING, ("For point", mercator::ToLatLon(checkpoint),
                     "CountryInfoGetter returns empty. It happens when checkpoint is put at gaps between MWMs."));
      m_absentRegions.clear();
      if (i == 0)
        return RouterResultCode::StartPointNotFound;
      return i + 1 == points.size() ? RouterResultCode::EndPointNotFound : RouterResultCode::IntermediatePointNotFound;
    }

    if (i > 0)
      m_directM += mercator::DistanceOnEarth(points[i - 1], checkpoint);

    if (!m_localFileCheckerFn(currCountry))
      m_absentRegions.insert(currCountry);

    if (!prevCountry.empty() && prevCountry != currCountry)
      differentRegions = true;

    prevCountry.swap(currCountry);
  }

  if (differentRegions)
  {
    auto router =
        std::make_unique<RegionsRouter>(m_countryFileGetterFn, m_numMwmIds, m_dataSource, delegate, checkpoints);

    // iOS can't reuse threads. So we need to recreate the thread.
    m_routerThread = std::make_unique<threads::Thread>();
    m_routerThread->Create(std::move(router));
  }

  return (!m_absentRegions.empty() ? RouterResultCode::NeedMoreMaps : RouterResultCode::NoError);
}

AbsentRegionsFinder::RegionsSetT AbsentRegionsFinder::GetAbsentRegions(double foundRouteM /* = 0.0 */)
{
  double regionsPathM = 0.0;
  auto regions = GetAllRegions(&regionsPathM);
  // Without the maps of the ends nothing is calculated yet. They are offered alone when the way round is far
  // longer than the direct one: there may be a ferry. If there is none, the next search offers the others.
  double constexpr kGuessedDetour = 2.5;
  if (foundRouteM <= 0.0 && !m_absentRegions.empty())
    foundRouteM = m_directM * kGuessedDetour;
  if (!IsBetterRoutePossible(foundRouteM, regionsPathM))
  {
    LOG(LINFO, ("The way through the absent regions is too long:", regionsPathM, "m, found:", foundRouteM, "m"));
    regions.clear();
  }

  for (auto i = regions.begin(); i != regions.end();)
    if (m_localFileCheckerFn(*i))
      i = regions.erase(i);
    else
      ++i;

  for (auto & country : m_absentRegions)
    regions.insert(std::move(country));
  m_absentRegions.clear();

  return regions;
}

// static
bool AbsentRegionsFinder::IsBetterRoutePossible(double foundRouteM, double regionsPathM)
{
  // The path is measured in straight lines, the road is longer still. Up to twice the way it may be faster.
  double constexpr kMaxDetour = 2.0;
  return foundRouteM <= 0.0 || regionsPathM <= foundRouteM * kMaxDetour;
}

AbsentRegionsFinder::RegionsSetT AbsentRegionsFinder::GetAllRegions(double * pathM /* = nullptr */)
{
  if (!m_routerThread)
    return {};

  m_routerThread->Join();

  auto * router = m_routerThread->GetRoutineAs<RegionsRouter>();
  if (pathM)
    *pathM = router->GetPathLengthM();
  RegionsSetT result = router->MoveMwmNames();

  m_routerThread.reset();

  return result;
}

}  // namespace routing

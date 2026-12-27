#include "testing/testing.hpp"

#include "timetable/planner.hpp"

#include "base/logging.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <sstream>
#include <string>
#include <vector>

// Trips in real timetables. They are not in the repository: set SCAR_TIMETABLES to the folder with the .sctt files
// and SCAR_TIMETABLES_DATE to a date (a UTC second) that they cover. Without that the tests do nothing.
namespace timetable_tests
{
using namespace timetable;

namespace
{
Planner const * GetPlanner()
{
  static auto const planner = []() -> std::unique_ptr<Planner>
  {
    char const * const folder = std::getenv("SCAR_TIMETABLES");
    if (!folder || !std::getenv("SCAR_TIMETABLES_DATE"))
      return nullptr;
    Planner::Files files;
    base::Timer timer;
    for (auto const & entry : std::filesystem::directory_iterator(folder))
      if (entry.path().extension() == ".sctt")
        files.push_back(std::make_shared<Timetable const>(entry.path().string()));
    auto result = std::make_unique<Planner>(std::move(files));
    LOG(LINFO, ("Opened in", timer.ElapsedMilliseconds(), "ms"));
    return result;
  }();
  return planner.get();
}

std::string Clock(Planner const & planner, StopId stop, int64_t time)
{
  time_t const local = time + planner.GetClockOffset(stop, time);
  char text[32];
  std::strftime(text, sizeof(text), "%a %H:%M", std::gmtime(&local));
  return text;
}

std::string Describe(Planner const & planner, Journey const & journey)
{
  std::ostringstream out;
  for (auto const & leg : journey.m_legs)
  {
    if (leg.m_isWalk)
    {
      out << "\n    walk " << (leg.m_end - leg.m_start) / 60 << " min";
      continue;
    }
    auto const & file = *planner.GetFiles()[leg.m_file];
    auto const & line = file.m_lines[file.m_patterns[leg.m_pattern].m_line];
    out << "\n    " << Clock(planner, leg.m_from, leg.m_start) << " " << planner.GetStopName(leg.m_from) << " -> "
        << Clock(planner, leg.m_to, leg.m_end) << " " << planner.GetStopName(leg.m_to) << " | "
        << file.GetString(line.m_shortName) << " " << file.GetString(file.m_trips[leg.m_trip].m_name) << " | "
        << file.GetString(file.m_agencies[line.m_agency].m_name) << " | "
        << file.GetPath(leg.m_pattern, leg.m_board, leg.m_alight).size() << " points";
  }
  return out.str();
}

Result FindTrip(char const * name, ms::LatLon const & from, ms::LatLon const & to, int hour)
{
  auto const & planner = *GetPlanner();
  Query query;
  query.m_from = from;
  query.m_to = to;
  query.m_time = std::atoll(std::getenv("SCAR_TIMETABLES_DATE")) / 86400 * 86400 + hour * 3600;
  base::Timer timer;
  auto const result = planner.Find(query);
  LOG(LINFO, (name, DebugPrint(result.m_status), "in", timer.ElapsedMilliseconds(), "ms"));
  for (auto const & journey : result.m_journeys)
    LOG(LINFO,
        ("  ", (journey.m_end - journey.m_start) / 60, "min,", journey.m_rides, "rides", Describe(planner, journey)));
  return result;
}

bool HasRide(Result const & result, Kind kind)
{
  auto const & planner = *GetPlanner();
  return std::any_of(result.m_journeys.begin(), result.m_journeys.end(), [&](Journey const & journey)
  {
    return std::any_of(journey.m_legs.begin(), journey.m_legs.end(), [&](Leg const & leg)
    {
      if (leg.m_isWalk)
        return false;
      auto const & file = *planner.GetFiles()[leg.m_file];
      return static_cast<Kind>(file.m_lines[file.m_patterns[leg.m_pattern].m_line].m_kind) == kind;
    });
  });
}
}  // namespace

UNIT_TEST(RealTrips_BarcelonaMadrid)
{
  if (!GetPlanner())
    return;
  auto const result = FindTrip("Barcelona Sants - Madrid Atocha", {41.3792, 2.1403}, {40.4066, -3.6906}, 8);
  TEST_EQUAL(result.m_status, Status::Ok, ());
  TEST(HasRide(result, Kind::Rail), ());
  auto const & best =
      *std::min_element(result.m_journeys.begin(), result.m_journeys.end(),
                        [](auto const & a, auto const & b) { return a.m_end - a.m_start < b.m_end - b.m_start; });
  TEST_LESS(best.m_end - best.m_start, 4 * 3600, ());
}

UNIT_TEST(RealTrips_CasablancaRabat)
{
  if (!GetPlanner())
    return;
  auto const result = FindTrip("Casa Voyageurs - Rabat Agdal", {33.5897, -7.5907}, {34.0020, -6.8560}, 8);
  TEST_EQUAL(result.m_status, Status::Ok, ());
  TEST(HasRide(result, Kind::Rail), ());
  TEST_LESS(result.m_journeys[0].m_end - result.m_journeys[0].m_start, 3 * 3600, ());
}

UNIT_TEST(RealTrips_SevillaBus)
{
  if (!GetPlanner())
    return;
  auto const result =
      FindTrip("Sevilla Macarena - Hospital Virgen del Rocio", {37.4026, -5.9893}, {37.3616, -5.9800}, 9);
  TEST_EQUAL(result.m_status, Status::Ok, ());
  TEST(HasRide(result, Kind::Bus), ());
  TEST_LESS(result.m_journeys[0].m_end - result.m_journeys[0].m_start, 90 * 60, ());
}

/// There is no open timetable of the ferries that is up to date, so this one says what happens without it.
UNIT_TEST(RealTrips_AlgecirasTangier)
{
  if (!GetPlanner())
    return;
  auto const ceuta = FindTrip("Algeciras - Ceuta", {36.1307, -5.4377}, {35.8948, -5.3213}, 8);
  auto const tangier = FindTrip("Algeciras - Tanger Med", {36.1307, -5.4377}, {35.8777, -5.5217}, 8);
  if (ceuta.m_status == Status::Ok)
    TEST(HasRide(ceuta, Kind::Ferry), ());
  if (tangier.m_status == Status::Ok)
    TEST(HasRide(tangier, Kind::Ferry), ());
}

UNIT_TEST(RealTrips_LongWithChanges)
{
  if (!GetPlanner())
    return;
  // Cercanias to the long-distance trains, and a city bus at the other end.
  FindTrip("Terrassa - Algeciras", {41.5640, 2.0110}, {36.1307, -5.4377}, 5);
  FindTrip("Terrassa - Sevilla Macarena", {41.5640, 2.0110}, {37.4026, -5.9893}, 5);
}
}  // namespace timetable_tests

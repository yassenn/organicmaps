#include "testing/testing.hpp"

#include "timetable/timetable_tests/test_file.hpp"

#include <algorithm>
#include <limits>
#include <random>
#include <vector>

namespace timetable_tests
{
using namespace timetable;

namespace
{
std::vector<uint32_t> const kEveryDay = []
{
  std::vector<uint32_t> days(31);
  std::iota(days.begin(), days.end(), 0);
  return days;
}();

Query MakeQuery(ms::LatLon const & from, ms::LatLon const & to, int64_t time, bool isArriveBy = false)
{
  Query query;
  query.m_from = from;
  query.m_to = to;
  query.m_time = time;
  query.m_isArriveBy = isArriveBy;
  return query;
}

/// Checks that the legs fit together and follow the timetable.
void CheckJourney(Planner const & planner, Query const & query, Journey const & journey)
{
  TEST(!journey.m_legs.empty(), ());
  TEST_EQUAL(journey.m_legs.front().m_from, kStart, ());
  TEST_EQUAL(journey.m_legs.back().m_to, kFinish, ());
  TEST_EQUAL(journey.m_start, journey.m_legs.front().m_start, ());
  TEST_EQUAL(journey.m_end, journey.m_legs.back().m_end, ());
  if (query.m_isArriveBy)
    TEST_LESS_OR_EQUAL(journey.m_end, query.m_time, ());
  else
    TEST_GREATER_OR_EQUAL(journey.m_start, query.m_time, ());
  for (size_t i = 0; i < journey.m_legs.size(); ++i)
  {
    auto const & leg = journey.m_legs[i];
    TEST_LESS_OR_EQUAL(leg.m_start, leg.m_end, ());
    if (i > 0)
    {
      TEST_EQUAL(leg.m_from, journey.m_legs[i - 1].m_to, ());
      TEST_LESS_OR_EQUAL(journey.m_legs[i - 1].m_end, leg.m_start, ());
    }
    if (leg.m_isWalk)
      continue;
    auto const & file = *planner.GetFiles()[leg.m_file];
    auto const & trip = file.m_trips[leg.m_trip];
    TEST(file.IsActive(trip, leg.m_day), ());
    TEST_LESS(leg.m_board, leg.m_alight, ());
    int64_t const origin = file.GetDayOrigin(file.GetPatternZone(file.m_patterns[leg.m_pattern]), leg.m_day);
    TEST_EQUAL(leg.m_start, (origin + file.GetDeparture(trip, leg.m_board)) * 60, ());
    TEST_EQUAL(leg.m_end, (origin + file.GetArrival(trip, leg.m_alight)) * 60, ());
  }
}

/// The same question answered by trying every ride of every trip: earliest arrival with up to n rides, in minutes.
std::vector<int64_t> BruteForce(Timetable const & file, ms::LatLon const & from, ms::LatLon const & to, int64_t minute)
{
  int64_t constexpr kNever = std::numeric_limits<int64_t>::max() / 2;
  size_t const stops = file.m_stops.size();
  auto const access = [&](ms::LatLon const & point, size_t stop) -> int64_t
  {
    double const meters = Timetable::QuickDistance(point, file.GetPoint(stop));
    return meters <= Planner::kAccessM ? Planner::EstimateWalkMinutes(meters) : kNever;
  };
  std::vector<int64_t> ready(stops), result;
  for (size_t s = 0; s < stops; ++s)
    ready[s] = std::min(kNever, minute + access(from, s));
  int64_t best = kNever;
  for (size_t round = 1; round <= Planner::kMaxRides; ++round)
  {
    std::vector<int64_t> arrived(stops, kNever);
    for (auto const & pattern : file.m_patterns)
      for (auto const & trip : file.m_trips.subspan(pattern.m_firstTrip, pattern.m_trips))
        for (uint32_t day = 0; day < file.GetDays(); ++day)
          if (file.IsActive(trip, day))
            for (uint32_t i = 0; i < pattern.m_calls; ++i)
            {
              uint32_t const a = file.m_calls[pattern.m_firstCall + i];
              int64_t const origin = file.GetDayOrigin(0, day);
              if ((a & Timetable::kNoBoarding) || ready[a & Timetable::kStopMask] > origin + file.GetDeparture(trip, i))
                continue;
              for (uint32_t j = i + 1; j < pattern.m_calls; ++j)
                if (uint32_t const b = file.m_calls[pattern.m_firstCall + j]; !(b & Timetable::kNoAlighting))
                  arrived[b & Timetable::kStopMask] =
                      std::min<int64_t>(arrived[b & Timetable::kStopMask], origin + file.GetArrival(trip, j));
            }
    for (size_t s = 0; s < stops; ++s)
      if (arrived[s] < kNever)
        best = std::min(best, arrived[s] + access(to, s));
    result.push_back(best);
    for (size_t a = 0; a < stops; ++a)
      for (size_t b = 0; b < stops && arrived[a] < kNever; ++b)
      {
        double const meters = Timetable::QuickDistance(file.GetPoint(a), file.GetPoint(b));
        if (a == b || meters <= Planner::kTransferM)
          ready[b] = std::min(ready[b], arrived[a] + Planner::EstimateWalkMinutes(meters) + Planner::kChangeMinutes);
      }
  }
  return result;
}
}  // namespace

UNIT_TEST(Planner_SameAsBruteForce)
{
  std::mt19937 random(7);
  auto const pick = [&random](uint32_t from, uint32_t to) { return from + random() % (to - from + 1); };
  size_t withTrips = 0, withChanges = 0;
  for (int test = 0; test < 400; ++test)
  {
    Builder builder;
    std::vector<ms::LatLon> points;
    uint32_t const count = pick(5, 12);
    for (uint32_t i = 0; i < count; ++i)
    {
      // Far from each other, or next to another stop. The finish is too far for walking all the way.
      if (i == 1)
        points.push_back({46.0, -3.0});
      else if (i > 2 && pick(0, 3) == 0)
        points.push_back({points[i - 1].m_lat + 0.003, points[i - 1].m_lon + 0.002});
      else
        points.push_back({40.0 + 0.1 * pick(0, 4), -3.0 + 0.1 * i});
      builder.AddStop(points[i].m_lat, points[i].m_lon);
    }
    for (uint32_t p = pick(3, 9); p > 0; --p)
    {
      std::vector<uint32_t> calls;
      for (uint32_t i = pick(2, 5); i > 0; --i)
        calls.push_back(pick(0, count - 1) | (pick(0, 9) == 0 ? Timetable::kNoBoarding : 0) |
                        (pick(0, 9) == 0 ? Timetable::kNoAlighting : 0));
      std::vector<Builder::TestTrip> trips;
      uint32_t start = pick(0, 600);
      std::vector<uint32_t> run(calls.size()), stay(calls.size());
      for (auto & r : run)
        r = pick(5, 200);
      for (auto & s : stay)
        s = pick(0, 10);
      for (uint32_t t = pick(1, 6); t > 0; --t)
      {
        Builder::TestTrip trip;
        uint32_t now = start;
        for (size_t i = 0; i < calls.size(); ++i)
        {
          trip.m_times.emplace_back(now, now + stay[i]);
          now += stay[i] + run[i];
        }
        for (uint32_t day = 0; day < 10; ++day)
          if (pick(0, 2) != 0)
            trip.m_days.push_back(day);
        trips.push_back(std::move(trip));
        start += pick(0, 300);  // Goes past midnight in many cases.
      }
      builder.AddPattern(Kind::Bus, calls, trips);
    }
    auto const file = builder.Open();
    Planner const planner(Planner::Files{file});
    auto const & from = points[0];
    auto const & to = points[1];
    int64_t const minute = At(4, 0, 0) / 60 + pick(0, 1439);

    auto query = MakeQuery(from, to, minute * 60);
    auto const result = planner.Find(query);
    auto const expected = BruteForce(*file, from, to, minute);
    int64_t const wait = Planner::kMaxWaitMinutes;
    if (result.m_journeys.empty())
    {
      // The planner gives up after waiting for a day and a half.
      TEST_GREATER(expected.back(), minute + wait, (test));
      continue;
    }
    ++withTrips;
    int64_t earliest = std::numeric_limits<int64_t>::max();
    for (auto const & journey : result.m_journeys)
    {
      CheckJourney(planner, query, journey);
      withChanges += journey.m_rides > 1;
      earliest = std::min(earliest, journey.m_end / 60);
      // Nobody can leave later and arrive as early without more changes.
      auto const later = BruteForce(*file, from, to, journey.m_start / 60 + 1);
      TEST_GREATER(later[journey.m_rides - 1], journey.m_end / 60, (test));
    }
    TEST_EQUAL(earliest, expected.back(), (test));

    // Backwards: arrive by the time found above. Nothing may leave later.
    query = MakeQuery(from, to, earliest * 60, true);
    auto const back = planner.Find(query);
    TEST(!back.m_journeys.empty(), (test));
    int64_t latest = 0;
    for (auto const & journey : back.m_journeys)
    {
      CheckJourney(planner, query, journey);
      latest = std::max(latest, journey.m_start / 60);
    }
    TEST_LESS_OR_EQUAL(BruteForce(*file, from, to, latest).back(), earliest, (test));
    TEST_GREATER(BruteForce(*file, from, to, latest + 1).back(), earliest, (test));
  }
  LOG(LINFO, ("Networks with a trip:", withTrips, "trips with changes:", withChanges));
  TEST_GREATER(withTrips, 150, ());
  TEST_GREATER(withChanges, 100, ());
}

UNIT_TEST(Planner_SeveralTrips)
{
  Builder builder;
  auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.5, -3.0);
  std::vector<Builder::TestTrip> trips;
  for (uint16_t start = 480; start < 1200; start += 60)
    trips.push_back(
        {{{start, start}, {static_cast<uint16_t>(start + 40), static_cast<uint16_t>(start + 40)}}, kEveryDay, ""});
  builder.AddPattern(Kind::Rail, {a, b}, trips);
  Planner const planner(Planner::Files{builder.Open()});

  auto result = planner.Find(MakeQuery({40.0, -3.0}, {40.5, -3.0}, At(1, 9, 30)));
  TEST_EQUAL(result.m_status, Status::Ok, ());
  TEST_EQUAL(result.m_journeys.size(), 5, ());
  TEST_EQUAL(result.m_journeys[0].m_start, At(1, 10, 0), ());
  TEST_EQUAL(result.m_journeys[4].m_start, At(1, 14, 0), ());
  TEST_EQUAL(result.m_journeys[0].m_validUntil, Builder::kFirstDay + 30, ());

  result = planner.Find(MakeQuery({40.0, -3.0}, {40.5, -3.0}, At(1, 12, 45), true));
  TEST_EQUAL(result.m_journeys.size(), 5, ());
  TEST_EQUAL(result.m_journeys.back().m_end, At(1, 12, 40), ());

  // After the last train of the day the first one of the next day follows.
  result = planner.Find(MakeQuery({40.0, -3.0}, {40.5, -3.0}, At(1, 23, 0)));
  TEST_EQUAL(result.m_journeys[0].m_start, At(2, 8, 0), ());
}

UNIT_TEST(Planner_NightBusOfTheDayBefore)
{
  Builder builder;
  auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.5, -3.0);
  builder.AddPattern(Kind::Bus, {a, b}, {{{{1470, 1470}, {1500, 1500}}, {1}, ""}});  // 24:30 on day 1.
  Planner const planner(Planner::Files{builder.Open()});
  auto const result = planner.Find(MakeQuery({40.0, -3.0}, {40.5, -3.0}, At(2, 0, 10)));
  TEST_EQUAL(result.m_journeys.size(), 1, ());
  TEST_EQUAL(result.m_journeys[0].m_start, At(2, 0, 30), ());
}

UNIT_TEST(Planner_FromOneFileToAnother)
{
  // A ferry of one region ends near a station of another, whose clock is an hour behind.
  Builder spain(3600), morocco(0);
  auto const port = spain.AddStop(36.13, -5.44, "Port"), other = spain.AddStop(35.80, -5.80, "Other port");
  spain.AddPattern(Kind::Ferry, {port, other}, {{{{600, 600}, {690, 690}}, kEveryDay, ""}});
  auto const station = morocco.AddStop(35.79, -5.80, "Station"), south = morocco.AddStop(34.0, -6.8, "South");
  std::vector<Builder::TestTrip> trips;
  for (uint16_t const start : {600, 660, 720})
    trips.push_back(
        {{{start, start}, {static_cast<uint16_t>(start + 100), static_cast<uint16_t>(start + 100)}}, kEveryDay, ""});
  morocco.AddPattern(Kind::Rail, {station, south}, trips);
  Planner const planner(Planner::Files{spain.Open(), morocco.Open()});

  auto const query = MakeQuery({36.13, -5.44}, {34.0, -6.8}, At(1, 6, 0));
  auto const result = planner.Find(query);
  TEST(!result.m_journeys.empty(), ());
  auto const & journey = result.m_journeys.front();
  CheckJourney(planner, query, journey);
  TEST_EQUAL(journey.m_rides, 2, ());
  // On board half an hour before 10:00 in Spain, which is 9:00 UTC. The ferry lands at 10:30 UTC.
  TEST_EQUAL(journey.m_start, At(1, 8, 30), ());
  TEST_EQUAL(journey.m_end, At(1, 11, 0) + 100 * 60, ());
  TEST_EQUAL(planner.GetClockOffset(journey.m_legs[0].m_from == kStart ? journey.m_legs[0].m_to : 0, At(1, 0, 0)), 3600,
             ());
  // There is no time to be on board half an hour earlier.
  TEST_EQUAL(planner.Find(MakeQuery({36.13, -5.44}, {35.80, -5.80}, At(1, 8, 40))).m_journeys[0].m_start, At(2, 8, 30),
             ());
}

UNIT_TEST(Planner_FerryWithoutClock)
{
  Builder builder;
  auto const city = builder.AddStop(36.5, -5.4, "City"), port = builder.AddStop(36.13, -5.44, "Port"),
             other = builder.AddStop(35.80, -5.80, "Other port"), south = builder.AddStop(34.0, -6.8, "South");
  builder.AddPattern(Kind::Rail, {city, port}, {{{{480, 480}, {540, 540}}, kEveryDay, ""}});
  std::vector<Builder::TestTrip> sailings, trains;
  for (uint16_t start = 360; start < 1380; start += 60)
  {
    uint16_t const end = start + 60;
    sailings.push_back({{{start, start}, {end, end}}, kEveryDay, "", Timetable::kNoClock});
    trains.push_back({{{start, start}, {end, end}}, kEveryDay, ""});
  }
  builder.AddPattern(Kind::Ferry, {port, other}, sailings);
  builder.AddPattern(Kind::Rail, {other, south}, trains);
  Planner const planner(Planner::Files{builder.Open()});

  auto result = planner.Find(MakeQuery({36.5, -5.4}, {34.0, -6.8}, At(1, 6, 0)));
  TEST(!result.m_journeys.empty(), ());
  auto const & journey = result.m_journeys[0];
  TEST_EQUAL(journey.m_rides, 3, ());
  TEST_EQUAL(journey.m_start, At(1, 8, 0), ());
  // The train to the port has its time, the ferry and everything after it don't.
  TEST_LESS(journey.m_firstUnknown, journey.m_legs.size(), ());
  TEST(planner.GetKind(journey.m_legs[journey.m_firstUnknown]) == Kind::Ferry, ());

  // The same crossing at every hour is one trip, not many.
  result = planner.Find(MakeQuery({36.13, -5.44}, {35.80, -5.80}, At(1, 6, 0)));
  TEST_EQUAL(result.m_journeys.size(), 1, ());

  // With a timetable for the crossing the one without a clock is not offered.
  builder.AddPattern(Kind::Ferry, {port, other}, {{{{720, 720}, {810, 810}}, kEveryDay, "Known"}});
  result = Planner(Planner::Files{builder.Open()}).Find(MakeQuery({36.13, -5.44}, {35.80, -5.80}, At(1, 6, 0)));
  TEST_EQUAL(result.m_status, Status::Ok, ());
  TEST_EQUAL(result.m_journeys[0].m_firstUnknown, result.m_journeys[0].m_legs.size(), ());
  TEST_EQUAL(result.m_journeys[0].m_start, At(1, 11, 30), ());
}

UNIT_TEST(Planner_ShortFerry)
{
  // Three kilometers over the water: nobody walks there, however long it takes to board.
  for (uint16_t const headway : {uint16_t{0}, Timetable::kNoClock})
  {
    Builder builder;
    auto const a = builder.AddStop(42.0, -8.0, "A"), b = builder.AddStop(42.027, -8.0, "B");
    builder.AddPattern(Kind::Ferry, {a, b}, {{{{720, 720}, {735, 735}}, kEveryDay, "", headway}});
    auto const result =
        Planner(Planner::Files{builder.Open()}).Find(MakeQuery({42.0, -8.0}, {42.027, -8.0}, At(1, 6, 0)));
    TEST_EQUAL(result.m_status, Status::Ok, (headway));
    // Without a timetable there is no date it would be valid until.
    TEST_EQUAL(result.m_journeys[0].m_validUntil == 0, headway == Timetable::kNoClock, ());
  }
}

UNIT_TEST(Planner_MeasuredWalks)
{
  Builder builder;
  auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.5, -3.0), c = builder.AddStop(40.503, -3.0),
             d = builder.AddStop(40.9, -3.0);
  builder.AddPattern(Kind::Bus, {a, b}, {{{{480, 480}, {500, 500}}, kEveryDay, ""}});
  builder.AddPattern(Kind::Bus, {c, d},
                     {{{{510, 510}, {530, 530}}, kEveryDay, ""}, {{{600, 600}, {620, 620}}, kEveryDay, ""}});
  Planner const planner(Planner::Files{builder.Open()});
  auto query = MakeQuery({40.0, -3.0}, {40.9, -3.0}, At(1, 7, 0));
  auto result = planner.Find(query);
  auto const & walk = result.m_journeys[0].m_legs[1];
  TEST(walk.m_isWalk || result.m_journeys[0].m_legs[2].m_isWalk, ());
  auto const it =
      std::find_if(result.m_journeys[0].m_legs.begin(), result.m_journeys[0].m_legs.end(),
                   [](Leg const & leg) { return leg.m_isWalk && leg.m_from != kStart && leg.m_to != kFinish; });
  TEST(it != result.m_journeys[0].m_legs.end(), ());
  TEST(it->m_isEstimate, ());
  TEST_EQUAL(result.m_journeys[0].m_end, At(1, 8, 50), ());

  // There is a river in between: the walk takes longer, so the next bus it is.
  std::pair const key(it->m_from, it->m_to);
  query.m_walks[key] = {true, 40};
  result = planner.Find(query);
  TEST_EQUAL(result.m_journeys[0].m_end, At(1, 10, 20), ());
  query.m_walks[key] = {false, 0};
  TEST_EQUAL(planner.Find(query).m_status, Status::NoTrips, ());
}

UNIT_TEST(Planner_TransfersOfTheTimetable)
{
  for (auto const & [minutes, type, end] : {std::tuple(0, 0, At(1, 8, 30)), {15, 2, At(1, 9, 30)}, {0, 3, int64_t{0}}})
  {
    Builder builder;
    auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.5, -3.0), c = builder.AddStop(40.9, -3.0);
    builder.AddPattern(Kind::Bus, {a, b}, {{{{480, 480}, {500, 500}}, kEveryDay, ""}});
    builder.AddPattern(Kind::Bus, {b, c},
                       {{{{505, 505}, {510, 510}}, kEveryDay, ""}, {{{560, 560}, {570, 570}}, kEveryDay, ""}});
    if (type != 0)
      builder.m_transfers.push_back({b, b, static_cast<uint16_t>(minutes), static_cast<uint16_t>(type)});
    auto const result =
        Planner(Planner::Files{builder.Open()}).Find(MakeQuery({40.0, -3.0}, {40.9, -3.0}, At(1, 7, 0)));
    TEST_EQUAL(result.m_journeys.empty(), end == 0, (type));
    if (end != 0)
      TEST_EQUAL(result.m_journeys[0].m_end, end, (type));
  }
}

UNIT_TEST(Planner_WhyThereIsNothing)
{
  Builder builder;
  auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.5, -3.0);
  builder.AddPattern(Kind::Bus, {a, b}, {{{{480, 480}, {500, 500}}, {0}, ""}});
  Planner const planner(Planner::Files{builder.Open()});
  ms::LatLon const from(40.0, -3.0), to(40.5, -3.0), nowhere(45.0, 5.0);
  TEST_EQUAL(planner.Find(MakeQuery(nowhere, to, At(0, 6, 0))).m_status, Status::NoStopsNearStart, ());
  TEST_EQUAL(planner.Find(MakeQuery(from, nowhere, At(0, 6, 0))).m_status, Status::NoStopsNearFinish, ());
  TEST_EQUAL(planner.Find(MakeQuery(from, to, At(35, 6, 0))).m_status, Status::OutOfDate, ());
  TEST_EQUAL(planner.Find(MakeQuery(from, to, At(5, 6, 0))).m_status, Status::NoTrips, ());
  TEST_EQUAL(planner.Find(MakeQuery(from, to, At(0, 6, 0))).m_status, Status::Ok, ());
  auto query = MakeQuery(from, to, At(0, 6, 0));
  query.m_isCancelled = [] { return true; };
  TEST_EQUAL(planner.Find(query).m_status, Status::Cancelled, ());
  TEST_EQUAL(Planner(Planner::Files{}).Find(query).m_status, Status::NoStopsNearStart, ());
}
}  // namespace timetable_tests

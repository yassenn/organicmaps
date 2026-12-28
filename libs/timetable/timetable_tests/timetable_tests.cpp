#include "testing/testing.hpp"

#include "timetable/timetable_tests/test_file.hpp"

#include <random>

namespace timetable_tests
{
using namespace timetable;

namespace
{
Builder MakeSimple()
{
  Builder builder(3600);
  auto const a = builder.AddStop(40.0, -3.0, "A"), b = builder.AddStop(40.1, -3.0, "B"),
             c = builder.AddStop(40.2, -3.0, "C");
  // From A to C with a bend after B: 4 points, zigzag varints of degrees * 1e5.
  std::vector<uint8_t> shape = {4};
  auto const add = [&shape](int32_t value)
  {
    uint32_t v = value >= 0 ? value * 2 : -value * 2 - 1;
    for (; v > 127; v >>= 7)
      shape.push_back(static_cast<uint8_t>(v & 127) | 128);
    shape.push_back(static_cast<uint8_t>(v));
  };
  for (int32_t const v : {4000000, -300000, 10000, 0, 5000, 2000, 5000, -2000})
    add(v);
  builder.AddPattern(Kind::Rail, {a, b, c}, {{{{480, 480}, {500, 502}, {530, 530}}, {0, 1, 2, 33}, "T1"}}, shape);
  return builder;
}
}  // namespace

UNIT_TEST(Timetable_Read)
{
  auto const file = MakeSimple().Open();
  TEST_EQUAL(file->GetRegion(), "t", ());
  TEST_EQUAL(file->m_stops.size(), 3, ());
  TEST_EQUAL(file->GetString(file->m_stops[1].m_name), "B", ());
  TEST_EQUAL(file->GetString(1000000), "", ());
  auto const & trip = file->m_trips[0];
  TEST_EQUAL(file->GetArrival(trip, 1), 500, ());
  TEST_EQUAL(file->GetDeparture(trip, 1), 502, ());
  TEST(file->IsActive(trip, 0) && file->IsActive(trip, 33) && !file->IsActive(trip, 3) && !file->IsActive(trip, 32),
       ());
  TEST_EQUAL(file->GetDayOrigin(0, 1), (Builder::kFirstDay + 1) * 1440 - 60, ());
  auto const feed = file->GetFeed(0);
  TEST_EQUAL(feed.m_name, "Feed", ());
  TEST_EQUAL(feed.m_credit, "Credit", ());
  TEST(feed.m_isUnofficial, ());

  size_t count = 0;
  file->ForEachStopNear({40.1005, -3.0}, 100, [&](uint32_t stop, double meters)
  {
    ++count;
    TEST_EQUAL(stop, 1, ());
    TEST_ALMOST_EQUAL_ABS(meters, 55.6, 0.5, ());
  });
  TEST_EQUAL(count, 1, ());
}

UNIT_TEST(Timetable_ClockChanges)
{
  Builder builder(3600);
  builder.m_changes.push_back({At(3, 2, 0), 0, 0});
  auto const a = builder.AddStop(34, -6), b = builder.AddStop(35, -6);
  builder.AddPattern(Kind::Rail, {a, b}, {{{{0, 0}, {10, 10}}, {0}, ""}});
  auto const file = builder.Open();
  TEST_EQUAL(file->GetClockOffset(0, At(3, 1, 59)), 3600, ());
  TEST_EQUAL(file->GetClockOffset(0, At(3, 2, 0)), 0, ());
}

UNIT_TEST(Timetable_Path)
{
  auto const file = MakeSimple().Open();
  auto const whole = file->GetPath(0, 0, 2);
  TEST_EQUAL(whole.size(), 4, ());
  TEST_ALMOST_EQUAL_ABS(whole[2].m_lon, -2.98, 1e-6, ());
  auto const half = file->GetPath(0, 0, 1);
  TEST_ALMOST_EQUAL_ABS(half.front().m_lat, 40.0, 1e-6, ());
  TEST_ALMOST_EQUAL_ABS(half.back().m_lat, 40.1, 1e-4, ());
  TEST_LESS(half.size(), 4, ());

  // A loop that ends where it starts goes all the way round.
  Builder builder;
  auto const a = builder.AddStop(40.0, -3.0), b = builder.AddStop(40.01, -3.0);
  builder.AddPattern(Kind::Bus, {a, b, a}, {{{{0, 0}, {5, 5}, {9, 9}}, {0}, ""}});
  TEST_EQUAL(builder.Open()->GetPath(0, 0, 2).size(), 3, ());  // No shape: straight between the stops.
}

UNIT_TEST(Timetable_UsefulUntil)
{
  auto builder = MakeSimple();
  TEST_EQUAL(builder.Open()->GetUsefulUntil(), Builder::kFirstDay + 30, ());
  // One operator that ends early is no reason for a new file, a quarter of them is.
  for (uint32_t const days : {3, 20, 10, 25, 28, 29, 27})
  {
    builder.m_feeds.push_back(builder.m_feeds[0]);
    builder.m_feeds.back().m_validUntil = Builder::kFirstDay + days;
  }
  TEST_EQUAL(builder.Open()->GetUsefulUntil(), Builder::kFirstDay + 10, ());
}

UNIT_TEST(Timetable_DamagedFiles)
{
  auto const good = MakeSimple().Build();
  auto const isBad = [](std::vector<uint8_t> data)
  {
    try
    {
      Builder::Open(std::move(data));
    }
    catch (Timetable::BadFile const &)
    {
      return true;
    }
    return false;
  };
  TEST(!isBad(good), ());
  TEST(isBad({}), ());
  TEST(isBad({good.begin(), good.begin() + 40}), ());
  TEST(isBad({good.begin(), good.end() - 8}), ());
  auto changed = good;
  changed[good.size() / 2] ^= 1;
  TEST(isBad(changed), ("The checksum has to notice it"));

  // A file made with bad intent has a right checksum. Whatever is in it, nothing outside of it may be read.
  std::mt19937 random(1);
  size_t accepted = 0;
  for (int i = 0; i < 20000; ++i)
  {
    auto data = good;
    for (int j = 0; j < 1 + i % 3; ++j)
      data[random() % data.size()] = static_cast<uint8_t>(i % 2 ? random() : 255);
    Builder::Seal(data);
    try
    {
      auto const file = Builder::Open(std::move(data));
      ++accepted;
      for (auto const & stop : file->m_stops)
        file->GetString(stop.m_name);
      file->GetPath(0, 0, file->m_patterns[0].m_calls - 1);
      Query query;
      query.m_from = {40.0, -3.0};
      query.m_to = {40.2, -3.0};
      query.m_time = At(1, 6, 0);
      query.m_isArriveBy = i % 5 == 0;
      Planner(Planner::Files{file}).Find(query);
    }
    catch (Timetable::BadFile const &)
    {}
  }
  TEST_GREATER(accepted, 1000, ());
}
}  // namespace timetable_tests

#include "testing/testing.hpp"

#include "indexer/road_shields_parser.hpp"

UNIT_TEST(RoadShields_Smoke)
{
  using namespace ftypes;

  auto shields = GetRoadShields("France", "D 116A");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Orange, ());

  shields = GetRoadShields("Belarus", "M1");  // latin letter M
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Red, ());

  shields = GetRoadShields("Belarus", "Е2");  // cyrillic letter Е
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Green, ());

  shields = GetRoadShields("Ukraine", "Р50");  // cyrillic letter Р
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Blue, ());

  shields = GetRoadShields("Malaysia", "AH7");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Blue, ());

  shields = GetRoadShields("Germany", "A 3;A 7");
  TEST_EQUAL(shields.size(), 2, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Blue, ());
  TEST_EQUAL(shields[1].m_type, RoadShieldType::Generic_Blue, ());

  shields = GetRoadShields("Germany", "blue/A 31;national/B 2R");
  TEST_EQUAL(shields.size(), 2, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Blue, ());
  TEST_EQUAL(shields[1].m_type, RoadShieldType::Generic_Orange, ());

  shields = GetRoadShields("Germany", "TMC 33388 (St 2047)");
  TEST_EQUAL(shields.size(), 0, ());

  shields = GetRoadShields("US", "US:IN");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Default, ());

  shields = GetRoadShields("US", "SR 38;US:IN");
  TEST_EQUAL(shields.size(), 2, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_White, ());
  TEST_EQUAL(shields[1].m_type, RoadShieldType::Default, ());

  shields = GetRoadShields("Switzerland", "e-road/E 67");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Green, ());

  shields = GetRoadShields("Estonia", "ee:national/27;ee:local/7841171");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Orange, ());

  shields = GetRoadShields("NZ", "SH 26");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Red, ());
  TEST_EQUAL(shields[0].m_name, "26", ());

  shields = GetRoadShields("New Zealand North_Auckland", "NZ:SH/26");
  TEST_EQUAL(shields.size(), 1, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Red, ());
  TEST_EQUAL(shields[0].m_name, "26", ());
}

UNIT_TEST(RoadShields_SpainPlateColours)
{
  using ftypes::RoadShieldType;
  auto const typeOf = [](std::string const & ref)
  {
    auto const shields = ftypes::GetRoadShields("Spain_Andalusia_Cadiz", ref);
    TEST_EQUAL(shields.size(), 1, (ref));
    TEST_EQUAL(shields[0].m_name, ref, ());
    return shields[0].m_type;
  };

  for (auto const * ref : {"A-7", "A-92", "AP-7", "AP-68", "M-30", "B-20", "SE-30", "MA-20", "Ma-19", "GC-1", "TF-5",
                           "C-32", "C-58", "CV-35", "R-3", "EX-A1", "AS-II"})
    TEST_EQUAL(typeOf(ref), RoadShieldType::Generic_Blue, (ref));

  for (auto const * ref : {"N-340", "N-340a", "N-VI", "N-2"})
    TEST_EQUAL(typeOf(ref), RoadShieldType::Generic_Red, (ref));

  for (auto const * ref : {"A-372", "A-4028", "C-55", "C-1413a", "CV-50", "BV-1462", "M-501", "Ma-10", "LZ-2", "AS-15"})
    TEST_EQUAL(typeOf(ref), RoadShieldType::Generic_Orange, (ref));

  TEST_EQUAL(typeOf("E 15"), RoadShieldType::Generic_Green, ());
  TEST_EQUAL(typeOf("Ronda"), RoadShieldType::Default, ());

  auto const shields = ftypes::GetRoadShields("Spain_Catalonia_Provincia de Barcelona", "AP-7;e-road/E 15");
  TEST_EQUAL(shields.size(), 2, ());
  TEST_EQUAL(shields[0].m_type, RoadShieldType::Generic_Blue, ());
  TEST_EQUAL(shields[1].m_type, RoadShieldType::Generic_Green, ());
}

UNIT_TEST(RoadShields_MoroccoPlateColours)
{
  using ftypes::RoadShieldType;
  auto const typeOf = [](std::string const & ref) { return ftypes::GetRoadShields("Morocco_Southern", ref)[0].m_type; };
  TEST_EQUAL(typeOf("A5"), RoadShieldType::Generic_Blue, ());
  TEST_EQUAL(typeOf("N1"), RoadShieldType::Generic_Red, ());
  TEST_EQUAL(typeOf("RN 6"), RoadShieldType::Generic_Red, ());
  TEST_EQUAL(typeOf("R401"), RoadShieldType::Generic_Orange, ());
  TEST_EQUAL(typeOf("RR 322"), RoadShieldType::Generic_Orange, ());
  TEST_EQUAL(typeOf("P4011"), RoadShieldType::Generic_White, ());
  TEST_EQUAL(typeOf("RP4011"), RoadShieldType::Generic_White, ());
}

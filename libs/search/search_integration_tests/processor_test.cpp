#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_mwm_builder.hpp"

#include "generator/feature_builder.hpp"

#include "search/search_tests_support/helpers.hpp"
#include "search/search_tests_support/test_results_matching.hpp"
#include "search/search_tests_support/test_search_request.hpp"

#include "search/cities_boundaries_table.hpp"
#include "search/features_layer_path_finder.hpp"
#include "search/mwm_context.hpp"
#include "search/retrieval.hpp"
#include "search/token_range.hpp"
#include "search/token_slice.hpp"

#include "indexer/feature_impl.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include "base/checked_cast.hpp"
#include "base/scope_guard.hpp"
#include "base/string_utils.hpp"

#include <string>
#include <tuple>
#include <vector>

namespace processor_test
{
using namespace feature;
using namespace generator::tests_support;
using namespace search;
using namespace search::tests_support;
using namespace std;

class TestAirport : public TestPOI
{
public:
  TestAirport(m2::PointD const & center, string const & name, string const & lang, string const & iata)
    : TestPOI(center, name, lang)
    , m_iata(iata)
  {
    SetTypes({{"aeroway", "aerodrome"}});
  }

  // TestPOI overrides:
  void Serialize(FeatureBuilder & fb) const override
  {
    TestPOI::Serialize(fb);

    auto & metadata = fb.GetMetadata();
    metadata.Set(Metadata::FMD_AIRPORT_IATA, m_iata);
  }

private:
  string m_iata;
};

class TestATM : public TestPOI
{
public:
  TestATM(m2::PointD const & center, string const & op, string const & lang)
    : TestPOI(center, {} /* name */, lang)
    , m_operator(op)
  {
    SetTypes({{"amenity", "atm"}});
  }

  // TestPOI overrides:
  void Serialize(FeatureBuilder & fb) const override
  {
    TestPOI::Serialize(fb);

    auto & metadata = fb.GetMetadata();
    metadata.Set(Metadata::FMD_OPERATOR, m_operator);
  }

private:
  string m_operator;
};

class TestBrandFeature : public TestCafe
{
public:
  TestBrandFeature(m2::PointD const & center, string const & brand, string const & lang)
    : TestCafe(center, {} /* name */, lang)
    , m_brand(brand)
  {}

  // TestPOI overrides:
  void Serialize(FeatureBuilder & fb) const override
  {
    TestCafe::Serialize(fb);

    auto & metadata = fb.GetMetadata();
    metadata.Set(Metadata::FMD_BRAND, m_brand);
  }

private:
  string m_brand;
};

class TestAddrInterpol : public TestStreet
{
public:
  TestAddrInterpol(vector<m2::PointD> const & points, feature::InterpolType interpol, string const & hnBeg,
                   string const & hnEnd, string_view const street = {})
    : TestStreet(points, {})
    , m_street(street)
  {
    SetRoadNumber(hnBeg + ":" + hnEnd);  // assigned as ref
    switch (interpol)
    {
    case feature::InterpolType::Odd: SetType({"addr:interpolation", "odd"}); break;
    case feature::InterpolType::Even: SetType({"addr:interpolation", "even"}); break;
    default: SetType({"addr:interpolation"}); break;
    }
  }

  // TestStreet overrides:
  void Serialize(FeatureBuilder & fb) const override
  {
    TestStreet::Serialize(fb);

    if (!m_street.empty())
      fb.GetParams().SetStreet(m_street);
  }

private:
  string m_street;
};

using ProcessorTest = SearchTest;

UNIT_CLASS_TEST(ProcessorTest, AddressSmoke)
{
  string const countryName = "Address";
  string const lang = "default";
  double constexpr coord = 0.01;
  string const streetName = "1st street";

  TestStreet street({{-coord, -coord}, {0, 0}, {coord, coord}}, streetName, lang);

  m2::PointD p1{-coord / 2, -coord / 2};
  m2::PointD p2{coord / 2, coord / 2};

  TestBuilding withRef(p1, {} /* name */, "20", streetName, lang);
  TestBuilding withoutRef(p2, {} /* name */, "40", lang);

  TestAddrInterpol even({p1, p2}, feature::InterpolType::Even, "20", "40", streetName);
  TestAddrInterpol odd({p1, p2}, feature::InterpolType::Odd, "21", "41", streetName);

  auto const wonderlandId = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(withRef);
    builder.Add(withoutRef);
    builder.Add(even);
    builder.Add(odd);
  });

  SetViewport(m2::RectD(-coord, -coord, coord, coord));
  TEST(ResultsMatch("20 1st", {ExactMatch(wonderlandId, withRef)}), ());
  // No street defined.
  // TEST(ResultsMatch("40 1st", {ExactMatch(wonderlandId, withoutRef)}), ());
  TEST(ResultsMatch("36 1st", {ExactMatch(wonderlandId, even)}), ());
  TEST(ResultsMatch("35 1st", {ExactMatch(wonderlandId, odd)}), ());
}

UNIT_CLASS_TEST(ProcessorTest, AddressPlaceSmoke)
{
  string const lang = "default";
  m2::PointD const sm(0.004, 0.004);  // ~ 0.5km

  // 1.
  TestVillage village1({0, 0}, "Баравая", lang, 0 /* rank */);
  TestBuilding bld1(village1.GetCenter() + sm, {} /* name */, "36", {} /* street */, lang);
  bld1.SetPlace(village1.GetName(lang));
  // No place for it.
  TestBuilding bld2(village1.GetCenter() - sm, {} /* name */, "36", {} /* street */, lang);

  // 2.
  TestCity city1({0.5, 0.5}, "Mannheim", lang, 0 /* rank */);
  TestSuburb suburb1(city1.GetCenter() + sm, "F2", lang);
  TestBuilding bld3(suburb1.GetCenter() + sm, {} /* name */, "4", {} /* street */, lang);
  bld3.SetPlace(suburb1.GetName(lang));

  // 3.
  TestCity city2({-0.5, -0.5}, "Brno", lang, 100 /* rank */);
  TestSuburb suburb2(city2.GetCenter() - sm, "Štýřice", lang);
  TestStreet street({city2.GetCenter() - sm, city2.GetCenter() + sm}, "Gallašova", lang);
  TestBuilding bld4(city2.GetCenter() + sm, {} /* name */, "54/11", street.GetName(lang), lang);
  bld4.SetPlace(suburb2.GetName(lang));

  // 4.
  TestCity city3(mercator::FromLatLon(55.9964233, 37.1985340), "Зеленоград", lang, 0 /* rank */);
  TestBuilding bld5(mercator::FromLatLon(55.9642412, 37.1897657), {} /* name */, "к2308А", {} /* street */, lang);
  bld5.SetPlace(city3.GetName(lang));
  // City that presents only in World to mix World and Country IDs.
  TestCity city4(mercator::FromLatLon(50, 30), "Dummy", lang, 0 /* rank */);

  // 5.
  TestVillage village2(mercator::FromLatLon(53.8041415, 27.6151914), "Пашковичи", lang, 0 /* rank */);
  village2.SetType({"place", "hamlet"});
  TestBuilding bld6(mercator::FromLatLon(53.8040029, 27.6091967), {} /* name */, "43А", {} /* street */, lang);
  bld6.SetPlace(village2.GetName(lang));
  TestBuilding bld7(mercator::FromLatLon(53.7956458, 27.6248433), "уч. 43", {} /* house number*/, {} /* street */,
                    lang);

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(city1);
    builder.Add(city2);
    builder.Add(city3);
    builder.Add(city4);
  });

  // Country name Czech is important for the conscription house matching.
  auto const wonderlandId = BuildCountry("Czech", [&](TestMwmBuilder & builder)
  {
    builder.Add(village1);
    builder.Add(bld1);
    builder.Add(bld2);

    builder.Add(city1);
    builder.Add(suburb1);
    builder.Add(bld3);

    builder.Add(city2);
    builder.Add(suburb2);
    builder.Add(street);
    builder.Add(bld4);

    builder.Add(city3);
    builder.Add(bld5);

    builder.Add(village2);
    builder.Add(bld6);
    builder.Add(bld7);
  });

  SetViewport({-1, -1, 1, 1});

  {
    TEST(ResultsMatch("Баравая 36", {ExactMatch(wonderlandId, bld1)}), ());
    TEST(ResultsMatch("Mannheim F2 4", {ExactMatch(wonderlandId, bld3)}), ());
    TEST(ResultsMatch("Зелегонрад к2308", {ExactMatch(wonderlandId, bld5)}), ());
  }

  {
    TEST(ResultsMatch("Brno Štýřice 54", {ExactMatch(wonderlandId, bld4)}), ());

    Rules rules = {ExactMatch(wonderlandId, bld4), ExactMatch(wonderlandId, street)};
    TEST(ResultsMatch("Brno Gallašova 11", rules), ());
    TEST(ResultsMatch("Brno Štýřice Gallašova 11", rules), ());

    // Now we don't distinguish addr:conscriptionnumber and addr:streetnumber
    TEST(ResultsMatch("Brno Štýřice 11", {ExactMatch(wonderlandId, bld4)}), ());
    TEST(ResultsMatch("Brno Gallašova 54", rules), ());
  }

  {
    /// @todo Should also match bld7 like: Building's name _near_ Place?
    /// Now "MatchBuildingsWithPlace" function works on exact house number match only ..
    TEST(ResultsMatch("Пашковичи 43", {ExactMatch(wonderlandId, bld6)}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, Smoke)
{
  string const countryName = "Wonderland";
  TestCountry wonderlandCountry({10, 10}, countryName, "en");

  TestCity losAlamosCity({10, 10}, "Los Alamos", "en", 100 /* rank */);
  TestCity mskCity({0, 0}, "Moscow", "en", 100 /* rank */);
  TestCity torontoCity({-10, -10}, "Toronto", "en", 100 /* rank */);

  TestVillage longPondVillage({15, 15}, "Long Pond Village", "en", 10 /* rank */);
  TestStreet feynmanStreet({{9.999, 9.999}, {10, 10}, {10.001, 10.001}}, "Feynman street", "en");
  TestStreet bohrStreet1({{9.999, 10.001}, {10, 10}, {10.001, 9.999}}, "Bohr street", "en");
  TestStreet bohrStreet2({{10.001, 9.999}, {10.002, 9.998}}, "Bohr street", "en");
  TestStreet bohrStreet3({{10.002, 9.998}, {10.003, 9.997}}, "Bohr street", "en");
  TestStreet firstAprilStreet({{14.998, 15}, {15.002, 15}}, "1st April street", "en");

  TestBuilding feynmanHouse({10, 10}, "Feynman house", "1 unit 1", feynmanStreet.GetName("en"), "en");
  TestBuilding bohrHouse({10, 10}, "Bohr house", "1 unit 1", bohrStreet1.GetName("en"), "en");
  TestBuilding hilbertHouse({10.0005, 10.0005, 10.0006, 10.0006}, "Hilbert house", "1 unit 2",
                            bohrStreet1.GetName("en"), "en");
  TestBuilding descartesHouse({10, 10}, "Descartes house", "2", "en");
  TestBuilding bornHouse({14.999, 15}, "Born house", "8", firstAprilStreet.GetName("en"), "en");

  TestPOI busStop({0, 0}, "Central bus stop", "en");
  TestPOI tramStop({0.0001, 0.0001}, "Tram stop", "en");
  TestPOI quantumTeleport1({0.0002, 0.0002}, "Quantum teleport 1", "en");

  TestPOI quantumTeleport2({10, 10}, "Quantum teleport 2", "en");
  quantumTeleport2.SetHouseNumber("3");
  quantumTeleport2.SetStreetName(feynmanStreet.GetName("en"));

  TestPOI quantumCafe({-0.0002, -0.0002}, "Quantum cafe", "en");
  TestPOI lantern1({10.0005, 10.0005}, "lantern 1", "en");
  TestPOI lantern2({10.0006, 10.0005}, "lantern 2", "en");

  // Was "Strada drive".
  TestStreet stradaDrive({{-10.001, -10.001}, {-10, -10}, {-9.999, -9.999}}, "Boulevard drive", "en");
  TestBuilding terranceHouse({-10, -10}, "", "155", stradaDrive.GetName("en"), "en");

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(wonderlandCountry);
    builder.Add(losAlamosCity);
    builder.Add(mskCity);
    builder.Add(torontoCity);
  });
  auto const wonderlandId = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(losAlamosCity);
    builder.Add(mskCity);
    builder.Add(torontoCity);
    builder.Add(longPondVillage);

    builder.Add(feynmanStreet);
    builder.Add(bohrStreet1);
    builder.Add(bohrStreet2);
    builder.Add(bohrStreet3);
    builder.Add(firstAprilStreet);

    builder.Add(feynmanHouse);
    builder.Add(bohrHouse);
    builder.Add(hilbertHouse);
    builder.Add(descartesHouse);
    builder.Add(bornHouse);

    builder.Add(busStop);
    builder.Add(tramStop);
    builder.Add(quantumTeleport1);
    builder.Add(quantumTeleport2);
    builder.Add(quantumCafe);
    builder.Add(lantern1);
    builder.Add(lantern2);

    builder.Add(stradaDrive);
    builder.Add(terranceHouse);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules rules = {};
    TEST(ResultsMatch("", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, bornHouse)};
    TEST(ResultsMatch("Born house 8 1st April st", rules), ());
    /// @todo "8 Born house 1st April st" (HN before building name) doesn't work yet —
    /// requires deeper refactoring of MatchPOIsAndBuildings to handle HN-first building groups.
  }
  {
    Rules rules = {ExactMatch(wonderlandId, busStop)};
    TEST(ResultsMatch("Central bus stop", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, quantumCafe), ExactMatch(wonderlandId, quantumTeleport1),
                   ExactMatch(wonderlandId, quantumTeleport2)};
    TEST(ResultsMatch("quantum", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, quantumCafe), ExactMatch(wonderlandId, quantumTeleport1)};
    TEST(ResultsMatch("quantum Moscow ", rules), ());
  }
  {
    TEST(ResultsMatch("     ", Rules()), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, quantumTeleport2)};
    TEST(ResultsMatch("teleport feynman street", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, quantumTeleport2)};
    TEST(ResultsMatch("feynman street 3", rules), ());
  }
  {
    // Here we expect to find feynmanHouse (building next to Feynman street with housenumber '1 unit 1')
    // but not lantern1 (building next to Feynman street with name 'lantern 1') because '1'
    // looks like housenumber.
    // "street 1" -> "1st April street", like Relaxed match.
    Rules rules = {ExactMatch(wonderlandId, feynmanHouse), ExactMatch(wonderlandId, firstAprilStreet)};
    TEST(ResultsMatch("feynman street 1", rules), ());
  }
  {
    // Here we expect to find bohrHouse (building next to Bohr street with housenumber '1 unit 1')
    // but not lantern1 (building next to Bohr street with name 'lantern 1') because '1' looks like
    // housenumber.
    Rules rules = {ExactMatch(wonderlandId, bohrHouse), ExactMatch(wonderlandId, hilbertHouse)};
    TEST(ResultsMatch("bohr street 1 ", rules), ());
  }
  {
    TEST(ResultsMatch("bohr street 1 unit 3", {ExactMatch(wonderlandId, bohrStreet1)}), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, lantern1), ExactMatch(wonderlandId, lantern2)};
    TEST(ResultsMatch("bohr street 1 lantern ", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, feynmanHouse), ExactMatch(wonderlandId, feynmanStreet)};
    TEST(ResultsMatch("wonderland los alamos feynman 1 unit 1 ", rules), ());
  }
  {
    // It's possible to find Descartes house by name.
    Rules rules = {ExactMatch(wonderlandId, descartesHouse)};
    TEST(ResultsMatch("Los Alamos Descartes", rules), ());
  }
  {
    // It's not possible to find Descartes house by house number,
    // because it doesn't belong to Los Alamos streets. But it still
    // exists.
    // Also it's not possible to find 'Quantum teleport 2' and 'lantern 2' by name because '2' looks
    // like house number and it is not considered as poi name.
    Rules rules = {ExactMatch(worldId, losAlamosCity)};
    TEST(ResultsMatch("Los Alamos 2", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, bornHouse), ExactMatch(wonderlandId, firstAprilStreet)};
    TEST(ResultsMatch("long pond 1st april street 8 ", rules), ());
  }

  {
    Rules rules = {ExactMatch(wonderlandId, terranceHouse), ExactMatch(wonderlandId, stradaDrive)};
    TEST(ResultsMatch("Toronto boulevard dr 155", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SearchInWorld)
{
  string const countryName = "Wonderland";
  TestCountry wonderland({0, 0}, countryName, "en");
  TestCity losAlamos({0, 0}, "Los Alamos", "en", 100 /* rank */);

  auto testWorldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(wonderland);
    builder.Add(losAlamos);
  });

  // Manually call RegisterCountry, because we don't call BuildCountry.
  RegisterCountry(countryName, {-1.0, -1.0, 1.0, 1.0});

  SetViewport(m2::RectD(-1.0, -1.0, -0.5, -0.5));
  {
    Rules rules = {ExactMatch(testWorldId, losAlamos)};
    TEST(ResultsMatch("Los Alamos", rules), ());
  }
  {
    Rules rules = {ExactMatch(testWorldId, wonderland)};
    TEST(ResultsMatch("Wonderland", rules), ());
  }
  {
    Rules rules = {ExactMatch(testWorldId, losAlamos)};
    TEST(ResultsMatch("Wonderland Los Alamos", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SearchByName)
{
  TestCity london({1, 1}, "London", "en", 100 /* rank */);
  TestPark hydePark({{0.5, 0.5}, {1.5, 0.5}, {1.5, 1.5}, {0.5, 1.5}}, "Hyde Park", "en");
  TestPOI cafe({1.0, 1.0}, "London Cafe", "en");

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(london); });
  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(hydePark);
    builder.Add(cafe);
  });

  SetViewport(m2::RectD(-1.0, -1.0, -0.9, -0.9));
  {
    Rules rules = {ExactMatch(wonderlandId, hydePark)};
    TEST(ResultsMatch("hyde park", rules), ());
    TEST(ResultsMatch("london hyde park", rules), ());
  }
  {
    Rules rules = {ExactMatch(worldId, london)};
    TEST(ResultsMatch("hyde london park", rules), ());
  }

  SetViewport(m2::RectD(0.5, 0.5, 1.5, 1.5));
  {
    Rules rules = {ExactMatch(worldId, london)};
    TEST(ResultsMatch("london", rules, "en", Mode::Downloader), ());
  }
  {
    Rules rules = {ExactMatch(worldId, london), ExactMatch(wonderlandId, cafe)};
    TEST(ResultsMatch("london", rules, "en", Mode::Everywhere), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, DisableSuggests)
{
  TestCity london1({1, 1}, "London", "en", 100 /* rank */);
  TestCity london2({-1, -1}, "London", "en", 100 /* rank */);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(london1);
    builder.Add(london2);
  });

  {
    SearchParams params;
    params.m_query = "londo";
    params.m_inputLocale = "en";
    params.m_viewport = m2::RectD(0.5, 0.5, 1.5, 1.5);
    params.m_mode = Mode::Downloader;
    params.m_suggestsEnabled = false;

    TestSearchRequest request(m_engine, params);
    request.Run();
    Rules rules = {ExactMatch(worldId, london1), ExactMatch(worldId, london2)};

    TEST(ResultsMatch(request.Results(), rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestRankingInfo_Smoke)
{
  TestCity sanFrancisco({1, 1}, "San Francisco", "en", 100 /* rank */);
  // Golden Gate Bridge-bridge is located in this test on the Golden
  // Gate Bridge-street. Therefore, there are several valid parses of
  // the query "Golden Gate Bridge", and search engine must return
  // both features (street and bridge) as they were matched by full
  // name.
  TestStreet goldenGateStreet({{-0.5, -0.5}, {0, 0}, {0.5, 0.5}}, "Golden Gate Bridge", "en");

  TestPOI goldenGateBridge({0, 0}, "Golden Gate Bridge", "en");

  TestPOI waterfall({0.5, 0.5}, "", "en");
  waterfall.SetTypes({{"waterway", "waterfall"}});

  TestPOI lermontov({1, 1}, "Лермонтовъ", "en");
  lermontov.SetTypes({{"amenity", "cafe"}});

  // A low-rank city with two noname cafes.
  TestCity lermontovo({-1, -1}, "Лермонтово", "en", 0 /* rank */);
  TestPOI cafe1({-1.01, -1.01}, "", "en");
  cafe1.SetTypes({{"amenity", "cafe"}});
  TestPOI cafe2({-0.99, -0.99}, "", "en");
  cafe2.SetTypes({{"amenity", "cafe"}});

  // A low-rank village with a single noname cafe.
  TestVillage pushkino({-10, -10}, "Pushkino", "en", 0 /* rank */);
  TestPOI cafe3({-10.01, -10.01}, "", "en");
  cafe3.SetTypes({{"amenity", "cafe"}});

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(sanFrancisco);
    builder.Add(lermontovo);
  });
  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe1);
    builder.Add(cafe2);
    builder.Add(cafe3);
    builder.Add(goldenGateBridge);
    builder.Add(goldenGateStreet);
    builder.Add(lermontov);
    builder.Add(pushkino);
    builder.Add(waterfall);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));
  {
    auto request = MakeRequest("golden gate bridge ");

    Rules rules = {ExactMatch(wonderlandId, goldenGateBridge), ExactMatch(wonderlandId, goldenGateStreet)};

    TEST(ResultsMatch(request->Results(), rules), ());
    for (auto const & result : request->Results())
    {
      auto const & info = result.GetRankingInfo();
      TEST_EQUAL(NameScore::FULL_MATCH, info.m_nameScore, (result));
      TEST(!info.m_pureCats, (result));
      TEST(!info.m_falseCats, (result));
    }
  }

  // This test is quite important and must always pass.
  {
    auto request = MakeRequest("cafe лермонтов");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe1), ExactMatch(wonderlandId, cafe2), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(3, results.size(), ("Unexpected number of retrieved cafes."));
    auto const & top = results.front();
    TEST(ResultsMatch({top}, {ExactMatch(wonderlandId, lermontov)}), ());
  }

  {
    Rules rules{ExactMatch(wonderlandId, waterfall)};
    TEST(ResultsMatch("waterfall", rules), ());
  }

  SetViewport(m2::RectD(-10.5, -10.5, -9.5, -9.5));
  {
    Rules rules{ExactMatch(wonderlandId, cafe3)};
    TEST(ResultsMatch("cafe pushkino ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestRankingInfo_PureCategory)
{
  TestPOI cafe1({0.01, 0.01}, "Gelato", "en");
  cafe1.SetTypes({{"amenity", "ice_cream"}});
  TestPOI cafe2({0.02, 0.02}, "xxx", "en");
  cafe2.SetTypes({{"amenity", "ice_cream"}});
  TestPOI cafe3({0.03, 0.03}, "yyy", "en");
  cafe3.SetTypes({{"amenity", "cafe"}, {"cuisine", "ice_cream"}});
  TestPOI cafe4({0.04, 0.04}, "Ice Cream", "en");
  cafe4.SetTypes({{"amenity", "ice_cream"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe1);
    builder.Add(cafe2);
    builder.Add(cafe3);
    builder.Add(cafe4);
  });

  /// @todo We don't match cuisines if input query is category.
  /// Good news that "ice cream (gelato)" is the only category like this now.
  /// https://github.com/organicmaps/organicmaps/issues/2961
  Rules const rules{ExactMatch(wonderlandId, cafe1), ExactMatch(wonderlandId, cafe2), ExactMatch(wonderlandId, cafe4)};

  // Pure category results should be ordered by distance, not matter about name.
  double constexpr rad = 1;
  SetViewport({0 - rad, 0 - rad, 0 + rad, 0 + rad});  // center at {0, 0}
  {
    auto const request = MakeRequest("ice cream");
    auto const & results = request->Results();
    TEST(ResultsMatch(results, rules), ());
    TEST(ResultsMatch({results.front()}, {ExactMatch(wonderlandId, cafe1)}), ());
  }

  SetViewport({0.05 - rad, 0.05 - rad, 0.05 + rad, 0.05 + rad});  // center at {0.05, 0.05}
  {
    auto const request = MakeRequest("gelato");
    auto const & results = request->Results();
    TEST(ResultsMatch(results, rules), ());
    TEST(ResultsMatch({results.front()}, {ExactMatch(wonderlandId, cafe4)}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, RankingInfo_ErrorsMade_1)
{
  TestCity chekhov({0, 0}, "Чеховъ Антонъ Павловичъ", "ru", 100 /* rank */);

  TestStreet yesenina({{0.5, -0.5}, {0, 0}, {-0.5, 0.5}}, "Yesenina street", "en");
  TestStreet pushkinskaya({{-0.5, -0.5}, {0, 0}, {0.5, 0.5}}, "Улица Пушкинская", "ru");
  TestStreet ostrovskogo({{-0.5, 0.0}, {0, 0}, {0.5, 0.0}}, "улица Островского", "ru");

  TestPOI lermontov({0, 0}, "Трактиръ Лермонтовъ", "ru");
  lermontov.SetTypes({{"amenity", "cafe"}});

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(chekhov); });

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(yesenina);
    builder.Add(pushkinskaya);
    builder.Add(ostrovskogo);
    builder.Add(lermontov);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  auto checkErrors = [&](string const & query, ErrorsMade const & errorsMade)
  {
    auto request = MakeRequest(query, "ru");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), (query));
    TEST_EQUAL(results.size(), 1, (query));
    TEST_EQUAL(results[0].GetRankingInfo().m_errorsMade, errorsMade, (query));
  };

  // Prefix match "лермо" -> "Лермонтовъ" without errors.
  checkErrors("трактиръ лермо", ErrorsMade(0));
  checkErrors("трактир лермо", ErrorsMade(1));
  // Prefix match "лермонтов" -> "Лермонтовъ" without errors.
  checkErrors("кафе лермонтов", ErrorsMade(0));
  checkErrors("кафе лермнтовъ", ErrorsMade(1));
  // Full match.
  checkErrors("трактир лермонтов", ErrorsMade(1));
  checkErrors("кафе", ErrorsMade(0));

  checkErrors("Cafe Yesenina", ErrorsMade(0));
  checkErrors("Cafe Jesenina", ErrorsMade(1));
  /// @see search_string_utils.cpp, kAllowedMisprints
  // We allow only Y->{E, J, I, U} misprints for the first letter.
  checkErrors("Cafe Esenina", ErrorsMade(2));

  checkErrors("Островского кафе", ErrorsMade(0));
  checkErrors("Астровского кафе", ErrorsMade(1));

  // Prefix match "лермонтов" -> "Лермонтовъ" without errors.
  checkErrors("пушкенская трактир лермонтов", ErrorsMade(2));
  checkErrors("пушкенская кафе", ErrorsMade(1));
  checkErrors("пушкинская трактиръ лермонтовъ", ErrorsMade(0));

  // Prefix match "чехов" -> "Чеховъ" without errors.
  checkErrors("лермонтовъ чехов", ErrorsMade(0));
  checkErrors("лермонтовъ чехов ", ErrorsMade(1));
  checkErrors("лермонтовъ чеховъ", ErrorsMade(0));
  checkErrors("лермонтов чехов", ErrorsMade(1));
  checkErrors("лермонтов чехов ", ErrorsMade(2));
  checkErrors("лермонтов чеховъ", ErrorsMade(1));

  checkErrors("трактиръ лермонтовъ", ErrorsMade(0));
  // These are all prefix matches with 0 errors.
  checkErrors("трактиръ лермонтов", ErrorsMade(0));
  checkErrors("трактиръ лермонт", ErrorsMade(0));
  checkErrors("трактиръ лермо", ErrorsMade(0));
  checkErrors("трактиръ лер", ErrorsMade(0));

  checkErrors("лермонтов чеховъ антон павлович", ErrorsMade(2));
}

// https://github.com/organicmaps/organicmaps/issues/5296
UNIT_CLASS_TEST(ProcessorTest, RankingInfo_ErrorsMade_2)
{
  TestStreet hernandes({{-0.5, -0.5}, {0, 0}, {0.5, 0.5}}, "José Hernández", "es");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(hernandes); });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  auto checkErrors = [&](string const & query, ErrorsMade const & errorsMade)
  {
    auto request = MakeRequest(query, "es");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, hernandes)};
    TEST(ResultsMatch(results, rules), (query));
    TEST_EQUAL(results.size(), 1, (query));
    TEST_EQUAL(results[0].GetRankingInfo().m_errorsMade, errorsMade, (query));
  };

  checkErrors("Hose", ErrorsMade(1));
  checkErrors("Fernández", ErrorsMade(1));
}

UNIT_CLASS_TEST(ProcessorTest, TestHouseNumbers)
{
  std::string const streetName = "Генерала Генералова";

  TestCity greenCity({0, 0}, "Зеленоград", "ru", 100 /* rank */);
  TestStreet street({{-5.0, -5.0}, {0, 0}, {5.0, 5.0}}, streetName, "ru");

  TestBuilding building100({2.0, 2.0}, "", "100", streetName, "en");
  TestBuilding building200({3.0, 3.0}, "", "к200", streetName, "ru");
  TestBuilding building300({4.0, 4.0}, "", "300 строение 400", streetName, "ru");
  TestBuilding building115({1.0, 1.0}, "", "115", streetName, "en");
  TestBuilding building115k1({-1.0, -1.0}, "", "115к1", streetName, "en");

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(greenCity); });
  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(building100);
    builder.Add(building200);
    builder.Add(building300);
    builder.Add(building115);
    builder.Add(building115k1);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));

  {
    Rules rules{ExactMatch(countryId, building100), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград генералова к100 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building200), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград генералова к200 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building200), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград к200 генералова ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building300), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград 300 строение 400 генералова ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, street)};
    TEST(ResultsMatch("Зеленоград генералова строе 300", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building300), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград генералова 300 строе", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building115), ExactMatch(countryId, building115k1),
                ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград Генерала Генералова 115 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building115k1), ExactMatch(countryId, building115),
                ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград Генерала Генералова 115к1 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building115), ExactMatch(countryId, street)};
    TEST(OrderedResultsMatch("Зеленоград Генерала Генералова 115к2 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, street)};
    TEST(ResultsMatch("Генералова 666", rules, "ru"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestPostcodes)
{
  TestCity dolgoprudny({0, 0}, "Долгопрудный", "ru", 100 /* rank */);
  TestCity london({10, 10}, "London", "en", 100 /* rank */);

  std::string const streetName = "Первомайская";
  TestStreet street({{-0.5, 0.0}, {0, 0}, {0.5, 0.0}}, streetName, "ru");
  street.SetPostcode("141701");

  TestBuilding building28({0.0, 0.00001}, "", "28а", streetName, "ru");
  building28.SetPostcode("141701");

  TestBuilding building29({0.0, -0.00001}, "", "29", streetName, "ru");
  building29.SetPostcode("141701");

  TestPOI building30({0.00002, 0.00002}, "", "en");
  building30.SetHouseNumber("30");
  building30.SetPostcode("141701");
  building30.SetTypes({{"building", "address"}});

  TestBuilding building31({0.00001, 0.00001}, "", "31", streetName, "ru");
  building31.SetPostcode("141702");

  TestBuilding building1({10, 10}, "", "1", "en");
  building1.SetPostcode("WC2H 7BX");

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(dolgoprudny);
    builder.Add(london);
  });
  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(dolgoprudny);
    builder.Add(london);

    builder.Add(street);
    builder.Add(building28);
    builder.Add(building29);
    builder.Add(building30);
    builder.Add(building31);

    builder.Add(building1);
  });

  // Tests that postcode is added to the search index.
  {
    MwmContext context(m_dataSource.GetMwmHandleById(countryId));
    base::Cancellable cancellable;

    QueryParams params;
    {
      string const query = "141702";
      vector<strings::UniString> const tokens = {strings::MakeUniString(query)};
      params.Init(query, tokens, false);
    }

    Retrieval retrieval(context, cancellable);
    auto features = retrieval.RetrievePostcodeFeatures(TokenSlice(params, TokenRange(0, params.GetNumTokens())));
    TEST_EQUAL(1, features.PopCount(), ());

    uint64_t index = 0;
    while (!features.HasBit(index))
      ++index;

    FeaturesLoaderGuard loader(m_dataSource, countryId);
    auto ft = loader.GetFeatureByIndex(base::checked_cast<uint32_t>(index));
    TEST(ft, ());

    auto rule = ExactMatch(countryId, building31);
    TEST(rule->Matches(*ft), ());
  }

  {
    Rules rules{ExactMatch(countryId, building28), ExactMatch(countryId, street)};
    TEST(ResultsMatch("Долгопрудный первомайская 28а ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building28), ExactMatch(countryId, street)};
    TEST(ResultsMatch("Долгопрудный первомайская 28а, 141701", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building28), ExactMatch(countryId, building29),
                // ExactMatch(countryId, building30),  // No street defined.
                ExactMatch(countryId, street)};
    TEST(ResultsMatch("Долгопрудный первомайская 141701", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building31), ExactMatch(countryId, street)};
    TEST(ResultsMatch("Долгопрудный первомайская 141702", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building28), ExactMatch(countryId, building29), ExactMatch(countryId, building30),
                ExactMatch(countryId, street)};
    TEST(ResultsMatch("Долгопрудный 141701", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, building31)};
    TEST(ResultsMatch("Долгопрудный 141702", rules, "ru"), ());
  }

  {
    Rules rules{ExactMatch(countryId, building1)};
    TEST(ResultsMatch("london WC2H 7BX", rules), ());
    TEST(!ResultsMatch("london WC2H 7", rules), ());
    TEST(!ResultsMatch("london WC", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestCategories)
{
  TestCity sanFrancisco({0, 0}, "San Francisco", "en", 100 /* rank */);

  TestPOI nonameBeach({0, 0}, "", "ru");
  nonameBeach.SetTypes({{"leisure", "beach_resort"}});

  TestPOI namedBeach({0.2, 0.2}, "San Francisco beach", "en");
  namedBeach.SetTypes({{"natural", "beach"}});

  TestPOI nonameAtm({0, 0}, "", "en");
  nonameAtm.SetTypes({{"amenity", "atm"}});

  TestPOI namedAtm({0.03, 0.03}, "ATM", "en");
  namedAtm.SetTypes({{"amenity", "atm"}});

  TestPOI busStop({0.00005, 0.0005}, "ATM Bus Stop", "en");
  busStop.SetTypes({{"highway", "bus_stop"}});

  TestPOI cafe({0.0001, 0.0001}, "Cafe", "en");
  cafe.SetTypes({{"amenity", "cafe"}, {"internet_access", "wlan"}});

  TestPOI toi({0.0001, 0.0001}, "", "en");
  toi.SetTypes({{"amenity", "toilets"}});

  TestPOI namedResidential({0.04, 0.04}, "Residential", "en");
  namedResidential.SetTypes({{"landuse", "residential"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(sanFrancisco); });
  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(busStop);
    builder.Add(cafe);
    builder.Add(namedAtm);
    builder.Add(namedBeach);
    builder.Add(nonameAtm);
    builder.Add(nonameBeach);
    builder.Add(toi);
    builder.Add(namedResidential);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, nonameAtm), ExactMatch(wonderlandId, namedAtm),
                         ExactMatch(wonderlandId, busStop)};

    auto request = MakeRequest("San Francisco atm");
    TEST(ResultsMatch(request->Results(), rules), ());
    for (auto const & result : request->Results())
    {
      FeaturesLoaderGuard loader(m_dataSource, wonderlandId);
      auto ft = loader.GetFeatureByIndex(result.GetFeatureID().m_index);
      TEST(ft, ());

      auto const & info = result.GetRankingInfo();

      if (busStop.Matches(*ft))
      {
        TEST(!info.m_pureCats, (result));
        TEST(info.m_falseCats, (result));
      }
      else
      {
        TEST(info.m_pureCats, (result));
        TEST(!info.m_falseCats, (result));
      }
    }
  }

  TEST(ResultsMatch("wifi", {ExactMatch(wonderlandId, cafe)}), ());
  TEST(ResultsMatch("wi-fi", {ExactMatch(wonderlandId, cafe)}), ());
  TEST(ResultsMatch("wai-fai", {}), ());
  TEST(ResultsMatch("toilet", {ExactMatch(wonderlandId, toi)}), ());
  TEST(ResultsMatch("beach ", {ExactMatch(wonderlandId, nonameBeach), ExactMatch(wonderlandId, namedBeach)}), ());
  TEST(ResultsMatch("district", {ExactMatch(wonderlandId, namedResidential)}), ());
  TEST(ResultsMatch("residential", {ExactMatch(wonderlandId, namedResidential)}), ());
}

// A separate test for the categorial search branch in the geocoder.
UNIT_CLASS_TEST(ProcessorTest, TestCategorialSearch)
{
  TestCity sanDiego({0, 0}, "San Diego", "en", 100 /* rank */);
  TestCity homel({10, 10}, "Homel", "en", 100 /* rank */);

  // No need in TestHotel here, TestPOI is enough.
  TestPOI hotel1({0, 0.01}, "", "ru");
  hotel1.SetTypes({{"tourism", "hotel"}});

  TestPOI hotel2({0, 0.02}, "Hotel San Diego, California", "en");
  hotel2.SetTypes({{"tourism", "hotel"}});

  TestPOI hotelCafe({0, 0.03}, "Hotel", "en");
  hotelCafe.SetTypes({{"amenity", "cafe"}});

  TestPOI hotelDeVille({0, 0.04}, "Hôtel De Ville", "en");
  hotelDeVille.SetTypes({{"amenity", "townhall"}});

  TestPOI nightclub({0, 0.05}, "Moulin Rouge", "fr");
  nightclub.SetTypes({{"amenity", "nightclub"}});

  // A POI with that matches "entertainment" only by name.
  TestPOI laundry({0, 0.06}, "Entertainment 720", "en");
  laundry.SetTypes({{"shop", "laundry"}});

  auto const testWorldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(sanDiego);
    builder.Add(homel);
  });
  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(hotel1);
    builder.Add(hotel2);
    builder.Add(hotelCafe);
    builder.Add(hotelDeVille);
    builder.Add(nightclub);
    builder.Add(laundry);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, hotel1), ExactMatch(wonderlandId, hotel2)};

    TEST(CategoryMatch("hotel ", rules), ());
    TEST(CategoryMatch("hôTeL ", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, nightclub)};

    // A category with a rare name. The word "Entertainment"
    // occurs exactly once in the list of categories and starts
    // with a capital letter. This is a test for normalization.
    TEST(CategoryMatch("entertainment ", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, hotel1), ExactMatch(wonderlandId, hotel2)};

    TEST(CategoryMatch("гостиница ", rules, "ru"), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, hotel1), ExactMatch(wonderlandId, hotel2)};

    // Hotel unicode character: both a synonym and and emoji.
    uint32_t const hotelEmojiCodepoint = 0x0001F3E8;
    strings::UniString const hotelUniString(1, hotelEmojiCodepoint);

    TEST(CategoryMatch(ToUtf8(hotelUniString), rules), ());
  }

  {
    /// @todo We updated fuzzy match for categories: hote -> hotel is not matched now (4 letters input token).
    /// Or reconsider prefix category matching.
    Rules const rules = {/*ExactMatch(wonderlandId, hotel1),*/ ExactMatch(wonderlandId, hotel2),
                         ExactMatch(wonderlandId, hotelCafe), ExactMatch(testWorldId, homel),
                         ExactMatch(wonderlandId, hotelDeVille)};
    // A prefix token.
    auto request = MakeRequest("hote");
    TEST(ResultsMatch(request->Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, hotel1), ExactMatch(wonderlandId, hotel2),
                         ExactMatch(wonderlandId, hotelCafe), ExactMatch(wonderlandId, hotelDeVille)};
    // It looks like a category search but we cannot tell it, so
    // even the features that match only by name are emitted.
    TEST(ResultsMatch("hotel san diego ", rules), ());
  }

  {
    Rules const rules = {/*ExactMatch(wonderlandId, hotel1),*/ ExactMatch(wonderlandId, hotel2),
                         ExactMatch(wonderlandId, hotelCafe), ExactMatch(testWorldId, homel),
                         ExactMatch(wonderlandId, hotelDeVille)};
    // Homel matches exactly, other features are matched by fuzzy names.
    TEST(ResultsMatch("homel ", rules), ());
    TEST(ResultsMatch("hofel ", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, hotelDeVille)};
    TEST(ResultsMatch("hotel de ville ", rules), ());
  }
}

#ifdef DEBUG
UNIT_CLASS_TEST(ProcessorTest, SearchDebug)
{
  string const countryName = "Wonderland";

  TestCity debugville({0, 0}, "Debugville", "en", 100 /* rank */);

  TestCafe cafe({0.01, 0}, "", "ru");

  TestPOI hotel({0, 0.01}, "", "ru");
  hotel.SetTypes({{"tourism", "hotel"}});

  auto const testWorldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(debugville); });
  auto wonderlandId = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(hotel);
    builder.Add(cafe);
  });

  auto const ruleCity = ExactMatch(testWorldId, debugville);
  auto const ruleCafe = ExactMatch(wonderlandId, cafe);
  auto const ruleHotel = ExactMatch(wonderlandId, hotel);

  TEST(ResultsMatch("?fid=0", {ruleCity, ruleCafe}), ());
  TEST(ResultsMatch("?fid=1 ", {ruleHotel}), ());
}
#endif

UNIT_CLASS_TEST(ProcessorTest, SearchCoordinates)
{
  // <query, lat, lon>
  vector<tuple<string, double, double>> tests = {
      {"51.681644 39.183481", 51.681644, 39.183481},

      {"https://maps.apple.com/maps?ll=30.3345,-81.6648&q=30.3345,-81.6648", 30.3345, -81.6648},
      {"https://maps.apple.com/maps?ll=30.3345,-81.6648&q=10.0,10.0", 30.3345, -81.6648},
      {"https://maps.apple.com/maps?q=10.0,10.0&ll=30.3345,-81.6648", 30.3345, -81.6648},
      {"https://maps.apple.com/maps?q=10.0,10.0&ll=10.0,10.0", 10.0, 10.0},

      // The first pair of coordinates in this URL belongs to the selected feature but is harder to
      // parse. The second pair (in "m=") is the viewport center.
      {"https://2gis.ru/moscow/geo/4504338361754075/"
       "37.326747%2C55.481637?m=37.371024%2C55.523592%2F9.69",
       55.523592, 37.371024},
      {"https://2gis.com.cy/cyprus?m=32.441559%2C34.767296%2F14.58", 34.767296, 32.441559},
      {"https://2gis.com.cy/cyprus/geo/70030076127247109/"
       "32.431259%2C34.771945?m=32.433265%2C34.770793%2F17.21",
       34.770793, 32.433265},

      {"https://yandex.ru/maps/?ll=158.828916%2C52.931098&z=9.1", 52.931098, 158.828916},
      {"https://yandex.ru/maps/78/petropavlovsk/?ll=158.657810%2C53.024529&z=12.99", 53.024529, 158.657810},
      {"https://yandex.ru/maps/78/petropavlovsk/"
       "?ll=158.643359%2C53.018729&mode=whatshere&whatshere%5Bpoint%5D=158.643270%2C53.021174&"
       "whatshere%5Bzoom%5D=16.07&z=15.65",
       53.018729, 158.643359},
      {"https://yandex.com.tr/harita/115707/fatih/?ll=28.967470%2C41.008857&z=10", 41.008857, 28.967470},

      {"http://omaps.app/kyuh76X_vf/Borgo_Maggiore", 43.941187, 12.447423},
      {"ge0://kyuh76X_vf/Borgo_Maggiore", 43.941187, 12.447423},
      {"Check out Ospedale di Stato My Places • Hospital "
       "http://omaps.app/syujRR7Xgi/Ospedale_di_Stato ge0://syujRR7Xgi/Ospedale_di_Stato",
       43.950255, 12.455579},

      {"https://en.mapy.cz/zakladni?x=37.5516243&y=55.7638088&z=12", 55.7638088, 37.5516243},
      {"https://en.mapy.cz/"
       "turisticka?moje-mapy&x=37.6575394&y=55.7253036&z=13&m3d=1&height=10605&yaw=0&pitch=-90&l=0&"
       "cat=mista-trasy",
       55.7253036, 37.6575394},
  };

  for (auto const & [query, lat, lon] : tests)
  {
    auto const request = MakeRequest(query);
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), 1, ());

    auto const & result = results[0];
    TEST_EQUAL(result.GetResultType(), Result::Type::LatLon, ());
    TEST(result.HasPoint(), ());

    m2::PointD const expected = mercator::FromLatLon(lat, lon);
    auto const actual = result.GetFeatureCenter();
    auto const dist = mercator::DistanceOnEarth(actual, expected);
    TEST_LESS_OR_EQUAL(dist, 1.0, (actual, expected));
  }
}

UNIT_CLASS_TEST(ProcessorTest, SearchCoordinatesIrish)
{
  // The Irish Grid and ITM are "weak" coordinate matches: a valid in-range reference is shown as a
  // coordinate at the top of the results, but the normal search still runs - so a query that merely
  // looks like one is never hijacked. The pin appears only where the Irish systems are official, so the
  // processor gates the decoded point on its region. Here a POI shares the query text, so both come back.
  TestPOI poi(mercator::FromLatLon(53.35, -6.26), "O 152 345", "en");  // On the island of Ireland.
  BuildCountry("Ireland", [&](TestMwmBuilder & builder) { builder.Add(poi); });
  // Resolve the Dublin square the query decodes into to the Irish mwm, and a point across the North
  // Channel to a Scottish one; the rectangles deliberately exclude each other.
  RegisterCountry("Ireland", m2::RectD(mercator::FromLatLon(51.0, -11.0), mercator::FromLatLon(54.5, -5.5)));
  RegisterCountry("UK_Scotland_North", m2::RectD(mercator::FromLatLon(55.0, -6.0), mercator::FromLatLon(56.0, -5.0)));
  SetViewport(m2::RectD(mercator::FromLatLon(51.0, -11.0), mercator::FromLatLon(56.0, -5.0)));

  // Weak (Irish Grid) match in an Irish region: the coordinate is first, AND the POI is still found.
  {
    auto const request = MakeRequest("O 152 345");
    auto const & results = request->Results();
    TEST_GREATER_OR_EQUAL(results.size(), 2, (results));
    TEST_EQUAL(results[0].GetResultType(), Result::Type::LatLon, (results));
    bool poiFound = false;
    for (auto const & r : results)
      poiFound = poiFound || (r.GetResultType() != Result::Type::LatLon && r.GetString() == "O 152 345");
    TEST(poiFound, (results));
  }

  // A well-formed Irish Grid reference that decodes across the North Channel into western Scotland: the
  // parser yields a point, but the region gate suppresses it, so no coordinate result is emitted.
  {
    auto const request = MakeRequest("D 5200 6746");
    auto const & results = request->Results();
    for (auto const & r : results)
      TEST_NOT_EQUAL(r.GetResultType(), Result::Type::LatLon, (results));
  }

  // Strong (decimal) match still suppresses the normal search, even though the POI is present.
  {
    auto const request = MakeRequest("53.35, -6.26");
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), 1, (results));
    TEST_EQUAL(results[0].GetResultType(), Result::Type::LatLon, ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, FuzzyMatch)
{
  string const countryName = "Wonderland";
  TestCountry country({10, 10}, countryName, "en");

  TestCity city({0, 0}, "Москва", "ru", 100 /* rank */);
  TestStreet street({{-0.001, -0.001}, {0.001, 0.001}}, "Ленинградский", "ru");
  TestPOI bar({0, 0}, "Черчилль", "ru");
  bar.SetTypes({{"amenity", "pub"}});

  TestPOI metro({5.0, 5.0}, "Liceu", "es");
  metro.SetTypes({{"railway", "station", "subway"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(country);
    builder.Add(city);
  });

  auto id = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(bar);
    builder.Add(metro);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules rulesWithoutStreet = {ExactMatch(id, bar)};
    Rules rules = {ExactMatch(id, bar), ExactMatch(id, street)};
    TEST(ResultsMatch("москва черчилль", rulesWithoutStreet, "ru"), ());
    TEST(ResultsMatch("москва ленинградский черчилль", rules, "ru"), ());
    TEST(ResultsMatch("москва ленинградский паб черчилль", rules, "ru"), ());

    TEST(ResultsMatch("масква лининградский черчиль", rules, "ru"), ());
    TEST(ResultsMatch("масква ленинргадский черчиль", rules, "ru"), ());

    // Too many errors, can't do anything.
    TEST(ResultsMatch("маcсква лениноргадсский чирчиль", {}, "ru"), ());

    TEST(ResultsMatch("моксва ленинргадский черчиль", rules, "ru"), ());

    TEST(ResultsMatch("food", rulesWithoutStreet, "ru"), ());
    // TEST(ResultsMatch("foood", rulesWithoutStreet, "ru"), ());
    TEST(ResultsMatch("fod", {}, "ru"), ());

    Rules rulesMetro = {ExactMatch(id, metro)};
    TEST(ResultsMatch("transporte", rulesMetro, "es"), ());
    TEST(ResultsMatch("transport", rulesMetro, "es"), ());
    TEST(ResultsMatch("transpurt", rulesMetro, "en"), ());
    TEST(ResultsMatch("transpurrt", rulesMetro, "es"), ());
    TEST(ResultsMatch("transportation", {}, "en"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SpacesInCategories)
{
  string const countryName = "Wonderland";
  TestCountry country({10, 10}, countryName, "en");

  TestCity city({5.0, 5.0}, "Москва", "ru", 100 /* rank */);
  TestPOI nightclub({5.0, 5.0}, "Crasy daizy", "ru");
  nightclub.SetTypes({{"amenity", "nightclub"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(country);
    builder.Add(city);
  });

  auto id = BuildCountry(countryName, [&](TestMwmBuilder & builder) { builder.Add(nightclub); });

  {
    Rules rules = {ExactMatch(id, nightclub)};
    TEST(ResultsMatch("nightclub", rules), ());
    TEST(ResultsMatch("night club", rules), ());
    TEST(ResultsMatch("n i g h t c l u b", {}), ());
    TEST(ResultsMatch("Москва ночной клуб", rules, "ru"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StopWords)
{
  TestCountry country({0, 0}, "France", "en");
  TestCity city({0, 0}, "Paris", "en", 100 /* rank */);
  TestStreet street({{-0.001, -0.001}, {0, 0}, {0.001, 0.001}}, "Rue de la Paix", "en");

  TestPOI bakery({0.0, 0.0}, "" /* name */, "en");
  bakery.SetTypes({{"shop", "bakery"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(country);
    builder.Add(city);
  });

  auto id = BuildCountry(country.GetName("en"), [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(bakery);
  });

  {
    auto request = MakeRequest("la France à Paris Rue de la Paix");

    Rules rules = {ExactMatch(id, street)};

    auto const & results = request->Results();
    TEST(ResultsMatch(results, rules), ());

    auto const & info = results[0].GetRankingInfo();
    TEST_EQUAL(info.m_nameScore, NameScore::FULL_MATCH, ());
  }

  {
    Rules rules = {ExactMatch(id, bakery)};
    TEST(ResultsMatch("la boulangerie ", rules, "fr"), ());

    TEST(ResultsMatch("la motviderie ", {}, "fr"), ());
  }

  {
    /// @todo I don't see any reason, why token/prefix results should differ here?
    TEST(ResultsMatch("la la le la la la ", {ExactMatch(id, street)}, "fr"), ());
    TEST(ResultsMatch("la la le la la la", {}, "fr"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, Numerals)
{
  TestCountry country({0, 0}, "Беларусь", "ru");
  TestPOI school({0, 0}, "СШ №61", "ru");
  school.SetTypes({{"amenity", "school"}});

  auto id = BuildCountry(country.GetName("ru"), [&](TestMwmBuilder & builder) { builder.Add(school); });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules rules{ExactMatch(id, school)};
    TEST(ResultsMatch("Школа 61", rules, "ru"), ());
    TEST(ResultsMatch("Школа # 61", rules, "ru"), ());
    TEST(ResultsMatch("school #61", rules, "ru"), ());
    TEST(ResultsMatch("сш №61", rules, "ru"), ());
    TEST(ResultsMatch("школа", rules, "ru"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestWeirdTypes)
{
  TestCity tokyo({0, 0}, "東京", "ja", 100 /* rank */);

  TestStreet street({{-8.0, 0.0}, {8.0, 0.0}}, "竹下通り", "ja");

  TestPOI defibrillator1({0.0, 0.0}, "" /* name */, "en");
  defibrillator1.SetTypes({{"emergency", "defibrillator"}});
  TestPOI defibrillator2({-5.0, 0.0}, "" /* name */, "ja");
  defibrillator2.SetTypes({{"emergency", "defibrillator"}});
  TestPOI fireHydrant({2.0, 0.0}, "" /* name */, "en");
  fireHydrant.SetTypes({{"emergency", "fire_hydrant"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(tokyo); });

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(defibrillator1);
    builder.Add(defibrillator2);
    builder.Add(fireHydrant);
  });

  {
    Rules rules{ExactMatch(countryId, defibrillator1), ExactMatch(countryId, defibrillator2)};
    TEST(ResultsMatch("defibrillator", rules, "en"), ());
    TEST(ResultsMatch("除細動器", rules, "ja"), ());

    Rules onlyFirst{ExactMatch(countryId, defibrillator1)};
    Rules firstWithStreet{ExactMatch(countryId, defibrillator1), ExactMatch(countryId, street)};

    // City + category. Only the first defibrillator is inside.
    TEST(ResultsMatch("東京 除細動器 ", onlyFirst, "ja"), ());

    // City + street + category.
    TEST(ResultsMatch("東京 竹下通り 除細動器 ", firstWithStreet, "ja"), ());
  }

  {
    Rules rules{ExactMatch(countryId, fireHydrant)};
    TEST(ResultsMatch("fire hydrant", rules, "en"), ());
    TEST(ResultsMatch("гидрант", rules, "ru"), ());
    TEST(ResultsMatch("пожарный гидрант", rules, "ru"), ());

    TEST(ResultsMatch("fire station", {}, "en"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, CityBoundaryLoad)
{
  TestCity city({{0, 0}, {0.5, 0}, {0.5, 0.5}, {0, 0.5}}, "moscow", "en", 100 /* rank */);
  auto const id = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules const rules{ExactMatch(id, city)};
    TEST(ResultsMatch("moscow", rules), ());
  }

  CitiesBoundariesTable table(m_dataSource);
  TEST(table.Load(), ());
  TEST(table.Has(0 /* fid */), ());
  TEST(!table.Has(10 /* fid */), ());

  CitiesBoundariesTable::Boundaries boundaries;
  TEST(table.Get(0 /* fid */, boundaries), ());
  TEST(boundaries.HasPoint({0, 0}), ());
  TEST(boundaries.HasPoint({0.5, 0}), ());
  TEST(boundaries.HasPoint({0.5, 0.5}), ());
  TEST(boundaries.HasPoint({0, 0.5}), ());
  TEST(boundaries.HasPoint({0.25, 0.25}), ());

  TEST(!boundaries.HasPoint({0.6, 0.6}), ());
  TEST(!boundaries.HasPoint({-1, 0.5}), ());
}

UNIT_CLASS_TEST(ProcessorTest, CityBoundarySmoke)
{
  TestCity moscow({{0, 0}, {0.5, 0}, {0.5, 0.5}, {0, 0.5}}, "Москва", "ru", 100 /* rank */);
  TestCity khimki({{0.25, 0.5}, {0.5, 0.5}, {0.5, 0.75}, {0.25, 0.75}}, "Химки", "ru", 50 /* rank */);

  TestPOI cafeMoscow({0.49, 0.49}, "Москвичка", "ru");
  cafeMoscow.SetTypes({{"amenity", "cafe"}, {"internet_access", "wlan"}});

  TestPOI cafeKhimki({0.49, 0.51}, "Химичка", "ru");
  cafeKhimki.SetTypes({{"amenity", "cafe"}, {"internet_access", "wlan"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(moscow);
    builder.Add(khimki);
  });

  auto countryId = BuildCountry("Россия", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafeMoscow);
    builder.Add(cafeKhimki);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));

  {
    auto request = MakeRequest("кафе", "ru");
    auto const & results = request->Results();

    Rules rules{ExactMatch(countryId, cafeMoscow), ExactMatch(countryId, cafeKhimki)};
    TEST(ResultsMatch(results, rules), ());

    for (auto const & result : results)
    {
      if (IsResultMatches(result, ExactMatch(countryId, cafeMoscow)))
      {
        TEST_EQUAL(result.GetAddress(), "Москва, Россия", ());
      }
      else
      {
        TEST(IsResultMatches(result, ExactMatch(countryId, cafeKhimki)), ());
        TEST_EQUAL(result.GetAddress(), "Химки, Россия", ());
      }
    }
  }
}

// Tests for the non-strict aspects of retrieval.
// Currently, the only possible non-strictness is that
// some tokens in the query may be ignored,
// which results in a pruned parse tree for the query.
UNIT_CLASS_TEST(ProcessorTest, RelaxedRetrieval)
{
  string const countryName = "Wonderland";
  TestCountry country({10.0, 10.0}, countryName, "en");

  TestCity city({{-10.0, -10.0}, {10.0, -10.0}, {10.0, 10.0}, {-10.0, 10.0}} /* boundary */, "Sick City", "en",
                255 /* rank */);

  TestStreet street({{-1.0, 0.0}, {1.0, 0.0}}, "Queer Street", "en");
  TestBuilding building0({-1.0, 0.0}, "" /* name */, "0", street.GetName("en"), "en");
  TestBuilding building1({1.0, 0.0}, "", "1", street.GetName("en"), "en");
  TestBuilding building2({2.0, 0.0}, "named building", "" /* house number */, "en");
  TestBuilding building3({3.0, 0.0}, "named building", "", "en");

  TestPOI poi0({-1.0, 0.0}, "Farmacia de guardia", "en");
  poi0.SetTypes({{"amenity", "pharmacy"}});

  // A poi inside building2.
  TestPOI poi2({2.0, 0.0}, "Post box", "en");
  poi2.SetTypes({{"amenity", "post_box"}});

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(country);
    builder.Add(city);
  });

  auto countryId = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(building0);
    builder.Add(building1);
    builder.Add(poi0);
  });

  // Manually call RegisterCountry because it should include |country| by rect.
  RegisterCountry(countryName, {-10.0, -10.0, 10.0, 10.0});

  {
    Rules rulesStrict = {ExactMatch(countryId, building0)};
    Rules rulesRelaxed = {ExactMatch(countryId, street)};

    // "street" instead of "street-building"
    TEST(ResultsMatch("queer street 0 ", rulesStrict), ());
    TEST(ResultsMatch("queer street ", rulesRelaxed), ());
    TEST(ResultsMatch("queer street 2 ", rulesRelaxed), ());
  }

  {
    Rules rulesStrict = {ExactMatch(countryId, poi0), ExactMatch(countryId, street)};
    Rules rulesRelaxed = {ExactMatch(countryId, street)};

    // "country-city-street" instead of "country-city-street-poi"
    TEST(ResultsMatch("wonderland sick city queer street pharmacy ", rulesStrict), ());
    TEST(ResultsMatch("wonderland sick city queer street school ", rulesRelaxed), ());
  }

  {
    Rules rulesStrict = {ExactMatch(countryId, street)};
    Rules rulesRelaxed = {ExactMatch(worldId, city)};

    // Should return relaxed result for city.
    // "city" instead of "city-street"
    TEST(ResultsMatch("sick city queer street ", rulesStrict), ());
    TEST(ResultsMatch("sick city sick street ", rulesRelaxed), ());
  }

  {
    Rules rulesStrict = {ExactMatch(countryId, street)};
    Rules rulesRelaxed = {ExactMatch(worldId, city)};

    // Should return relaxed result for city.
    // "country-city" instead of "country-city-street"
    TEST(ResultsMatch("wonderland sick city queer street ", rulesStrict), ());
    TEST(ResultsMatch("wonderland sick city other street ", rulesRelaxed), ());
  }

  {
    Rules rulesStrict = {ExactMatch(countryId, poi0)};
    Rules rulesRelaxed = {ExactMatch(worldId, city)};

    // Should return relaxed result for city.
    // "city" instead of "city-poi"
    TEST(ResultsMatch("sick city pharmacy ", rulesStrict), ());
    TEST(ResultsMatch("sick city library ", rulesRelaxed), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, PathsThroughLayers)
{
  string const countryName = "Science Country";

  TestCountry scienceCountry({0.0, 0.0}, countryName, "en");

  TestCity mathTown({{-100.0, -100.0}, {100.0, -100.0}, {100.0, 100.0}, {-100.0, 100.0}}, "Math Town", "en",
                    100 /* rank */);

  TestStreet computingStreet({{-16.0, -16.0}, {0.0, 0.0}, {16.0, 16.0}}, "Computing street", "en");

  TestBuilding statisticalLearningBuilding({8.0, 8.0}, "Statistical Learning Buisiness Center", "0",
                                           computingStreet.GetName("en"), "en");

  TestPOI supervisedOffice({8.0, 8.0}, "Supervised, Inc.", "en");
  supervisedOffice.SetTypes({{"office", "company"}});

  TestPOI svmCafe({8.0, 8.0}, "Trattoria SVM", "en");
  svmCafe.SetTypes({{"amenity", "cafe"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(scienceCountry);
    builder.Add(mathTown);
  });

  auto countryId = BuildCountry(countryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(computingStreet);
    builder.Add(statisticalLearningBuilding);
    builder.Add(supervisedOffice);
    builder.Add(svmCafe);
  });

  SetViewport(m2::RectD(-100.0, -100.0, 100.0, 100.0));

  for (auto const mode : {FeaturesLayerPathFinder::MODE_AUTO, FeaturesLayerPathFinder::MODE_TOP_DOWN,
                          FeaturesLayerPathFinder::MODE_BOTTOM_UP})
  {
    FeaturesLayerPathFinder::SetModeForTesting(mode);
    SCOPE_GUARD(rollbackMode, [&] { FeaturesLayerPathFinder::SetModeForTesting(FeaturesLayerPathFinder::MODE_AUTO); });

    auto const ruleStreet = ExactMatch(countryId, computingStreet);
    auto const ruleBuilding = ExactMatch(countryId, statisticalLearningBuilding);
    auto const rulePoi = ExactMatch(countryId, supervisedOffice);
    auto const ruleSubpoi = ExactMatch(countryId, svmCafe);

    // SUBPOI-COMPLEX_POI-BUILDING-STREET
    TEST(ResultsMatch("computing street 0 supervised cafe ", {ruleSubpoi}), ());

    // SUBPOI-BUILDING-STREET / COMPLEX_POI-BUILDING-STREET
    TEST(ResultsMatch("computing street statistical learning cafe ", {ruleSubpoi}), ());
    TEST(ResultsMatch("computing street 0 cafe ", {ruleSubpoi}), ());
    TEST(ResultsMatch("computing street statistical learning office ", {rulePoi}), ());
    TEST(ResultsMatch("computing street 0 office ", {rulePoi}), ());

    // COMPLEX_POI-BUILDING / SUBPOI-BUILDING is not supported
    TEST(ResultsMatch("statistical learning cafe ", {}), ());
    TEST(ResultsMatch("0 cafe ", {}), ());
    TEST(ResultsMatch("statistical learning supervised ", {}), ());
    TEST(ResultsMatch("0 office ", {}), ());

    // COMPLEX_POI-STREET / SUBPOI - STREET
    TEST(ResultsMatch("computing street cafe ", {ruleSubpoi}), ());
    TEST(ResultsMatch("computing street office ", {rulePoi}), ());

    // BUILDING-STREET
    TEST(ResultsMatch("computing street statistical learning ", {ruleBuilding}), ());
    TEST(ResultsMatch("computing street 0 ", {ruleBuilding}), ());

    // COMPLEX_POI / SUBPOI
    TEST(ResultsMatch("cafe ", {ruleSubpoi}), ());
    TEST(ResultsMatch("office ", {rulePoi}), ());

    // COMPLEX_POI-SUBPOI
    TEST(ResultsMatch("supervised cafe ", {ruleSubpoi}), ());
    TEST(ResultsMatch("supervised svm ", {ruleSubpoi}), ());

    // BUILDING
    TEST(ResultsMatch("statistical learning ", {ruleBuilding}), ());
    // Cannot find anything only by a house number.
    TEST(ResultsMatch("0 ", {}), ());

    // STREET
    TEST(ResultsMatch("computing street ", {ruleStreet}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SelectProperName)
{
  auto testLanguage = [&](string language, string expectedRes)
  {
    auto request = MakeRequest("cafe", language);
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), 1, (results));
    TEST_EQUAL(results[0].GetString(), expectedRes, (results));
  };

  TestMultilingualPOI cafe({0.0, 0.0}, "Default",
                           {{"es", "Spanish"}, {"int_name", "International"}, {"fr", "French"}, {"ru", "Russian"}});
  cafe.SetTypes({{"amenity", "cafe"}});

  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe);
    builder.SetMwmLanguages({"it", "fr"});
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  // Language priorities:
  // - device language
  // - input language
  // - default if mwm has device or input region
  // - english and international
  // - default

  // Device language is English by default.

  // No English(device) or Italian(query) name present but mwm has Italian region.
  testLanguage("it", "Default");

  // No English(device) name present. Mwm has French region but we should prefer explicit French
  // name.
  testLanguage("fr", "French");

  // No English(device) name present. Use query language.
  testLanguage("es", "Spanish");

  // No English(device) or German(query) names present. Mwm does not have German region. We should
  // use international name.
  testLanguage("de", "International");

  // Set Russian as device language.
  m_engine.SetLocale("ru");

  // Device language(Russian) is present and preferred for all queries.
  testLanguage("it", "Russian");
  testLanguage("fr", "Russian");
  testLanguage("es", "Russian");
  testLanguage("de", "Russian");
}

UNIT_CLASS_TEST(ProcessorTest, CuisineTest)
{
  TestPOI vegan({1.0, 1.0}, "Useless name", "en");
  vegan.SetTypes({{"amenity", "cafe"}, {"cuisine", "vegan"}});

  TestPOI pizza({1.0, 1.0}, "Useless name", "en");
  pizza.SetTypes({{"amenity", "bar"}, {"cuisine", "pizza"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(vegan);
    builder.Add(pizza);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, vegan)};
    TEST(ResultsMatch("vegan ", rules), ());
  }

  {
    Rules rules{ExactMatch(countryId, pizza)};
    TEST(ResultsMatch("pizza ", rules), ());
    TEST(ResultsMatch("pizzeria ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, OrganicTest)
{
  TestPOI cafe(m2::PointD(1.0, 1.0), "Мечта ботаника", "ru");
  cafe.SetTypes({{"amenity", "cafe"}, {"organic", "only"}});

  TestPOI shop(m2::PointD(1.0, 1.0), "Whole foods", "en");
  shop.SetTypes({{"shop", "supermarket"}, {"organic", "yes"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe);
    builder.Add(shop);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, cafe), ExactMatch(countryId, shop)};
    TEST(ResultsMatch("органическая ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, shop)};
    TEST(ResultsMatch("органический магазин", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, cafe)};
    TEST(ResultsMatch("органическое кафе", rules, "ru"), ());
  }
  TEST_EQUAL(GetResultsNumber("органическая обувь", "ru"), 0, ());
}

UNIT_CLASS_TEST(ProcessorTest, RecyclingTest)
{
  TestPOI paper(m2::PointD(1.0, 1.0), "Макулатура", "ru");
  paper.SetTypes({{"amenity", "recycling", "container"}, {"recycling", "paper"}});

  TestPOI metal(m2::PointD(1.0, 1.0), "Armatura", "en");
  metal.SetTypes({{"amenity", "recycling", "centre"}, {"recycling", "scrap_metal"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(paper);
    builder.Add(metal);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, paper), ExactMatch(countryId, metal)};
    TEST(ResultsMatch("прием вторсырья", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, paper)};
    TEST(ResultsMatch("прием бумаги", rules, "ru"), ());
  }
  TEST_EQUAL(GetResultsNumber("прием обуви", "ru"), 0, ());
}

UNIT_CLASS_TEST(ProcessorTest, AirportTest)
{
  TestAirport vko({1.0, 1.0}, "Useless name", "en", "VKO");
  TestAirport svo({1.0, 1.0}, "Useless name", "en", "SVO");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(vko);
    builder.Add(svo);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, vko)};
    TEST(ResultsMatch("vko ", rules), ());
  }

  {
    Rules rules{ExactMatch(countryId, svo)};
    TEST(ResultsMatch("svo ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, OperatorTest)
{
  TestATM sber({1.0, 1.0}, "Sberbank", "en");
  TestATM alfa({1.0, 1.0}, "Alfa bank", "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(sber);
    builder.Add(alfa);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, sber)};
    TEST(ResultsMatch("sberbank ", rules), ());
    TEST(ResultsMatch("sberbank atm ", rules), ());
    TEST(ResultsMatch("atm sberbank ", rules), ());
  }

  {
    Rules rules{ExactMatch(countryId, alfa)};
    TEST(ResultsMatch("alfa bank ", rules), ());
    TEST(ResultsMatch("alfa bank atm ", rules), ());
    TEST(ResultsMatch("alfa atm ", rules), ());
    TEST(ResultsMatch("atm alfa bank ", rules), ());
    TEST(ResultsMatch("atm alfa ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, BrandTest)
{
  TestBrandFeature mac({0, 0}, "mcdonalds", "en");
  TestBrandFeature sw({1.0, 1.0}, "MVG Rad", "de");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(mac);
    builder.Add(sw);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  {
    Rules rules{ExactMatch(countryId, mac)};
    TEST(ResultsMatch("McDonald's", rules, "en"), ());
    TEST(ResultsMatch("Mc Donalds", rules, "en"), ());
    TEST(ResultsMatch("МакДональд'с", rules, "ru"), ());
    TEST(ResultsMatch("Мак Доналдс", rules, "ru"), ());
    TEST(ResultsMatch("マクドナルド", rules, "ja"), ());
  }

  {
    Rules rules{ExactMatch(countryId, sw)};
    TEST(ResultsMatch("MVG Rad", rules, "en"), ());
    TEST(ResultsMatch("MVG", rules, "de"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SquareAsStreetTest)
{
  TestSquare square(m2::RectD(0.0, 0.0, 1.0, 1.0), "revolution square", "en");

  TestPOI nonameHouse({1.0, 1.0}, "", "en");
  nonameHouse.SetHouseNumber("3");
  nonameHouse.SetStreetName(square.GetName("en"));

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(square);
    builder.Add(nonameHouse);
  });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 2.0));

  {
    Rules const rules = {ExactMatch(countryId, nonameHouse)};
    TEST(OrderedResultsMatch("revolution square 3", rules), ());
    TEST(OrderedResultsMatch("revolution sq 3", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, CountrySynonymsTest)
{
  TestCountry usa({0.5, 0.5}, "United States of America", "en");
  TestPOI alabama({0.5, 0.5}, "Alabama", "en");
  alabama.SetTypes({{"place", "state"}});

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(usa);
    builder.Add(alabama);
  });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 1.0));
  {
    Rules rules = {ExactMatch(worldId, usa)};
    TEST(ResultsMatch("United States of America", rules), ());
    TEST(ResultsMatch("USA", rules), ());
    TEST(ResultsMatch("US", rules), ());
  }

  {
    Rules rules = {ExactMatch(worldId, alabama)};
    TEST(ResultsMatch("Alabama", rules), ());
    TEST(ResultsMatch("AL", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SynonymsTest)
{
  TestStreet streetEn({{0.5, -0.5}, {0.0, 0.0}, {-0.5, 0.5}}, "Southwest street", "en");
  TestStreet streetRu({{-0.5, -0.5}, {0.0, 0.0}, {0.5, 0.5}}, "большая свято-покровская улица", "ru");

  TestPOI stPeterEn({2.0, 2.0}, "saint peter basilica", "en");
  TestPOI stPeterRu({-2.0, -2.0}, "собор святого петра", "ru");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(streetEn);
    builder.Add(streetRu);
    builder.Add(stPeterEn);
    builder.Add(stPeterRu);
  });

  SetViewport(m2::RectD(-2.0, -2.0, 2.0, 2.0));
  {
    Rules rules = {ExactMatch(wonderlandId, streetEn)};
    TEST(ResultsMatch("southwest street ", rules), ());
    TEST(ResultsMatch("sw street ", rules), ());
    TEST(ResultsMatch("southwest str ", rules), ());
    TEST(ResultsMatch("sw str ", rules), ());
    TEST(ResultsMatch("southwest st ", rules), ());
    TEST(ResultsMatch("sw st ", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, streetRu)};
    TEST(ResultsMatch("большая свято покровская улица ", rules), ());
    TEST(ResultsMatch("бол свято покровская улица ", rules), ());
    TEST(ResultsMatch("б свято покровская улица ", rules), ());
    TEST(ResultsMatch("большая св покровская улица ", rules), ());
    TEST(ResultsMatch("бол св покровская улица ", rules), ());
    TEST(ResultsMatch("б св покровская улица ", rules), ());
    TEST(ResultsMatch("большая свято покровская ул ", rules), ());
    TEST(ResultsMatch("бол свято покровская ул ", rules), ());
    TEST(ResultsMatch("б свято покровская ул ", rules), ());
    TEST(ResultsMatch("большая св покровская ул ", rules), ());
    TEST(ResultsMatch("бол св покровская ул ", rules), ());
    TEST(ResultsMatch("б св покровская ул ", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, stPeterEn)};
    TEST(ResultsMatch("saint peter basilica ", rules), ());
    TEST(ResultsMatch("st peter basilica ", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, stPeterRu)};
    Rules relaxedRules = {ExactMatch(wonderlandId, stPeterRu), ExactMatch(wonderlandId, streetRu)};
    TEST(ResultsMatch("собор святого петра ", rules), ());
    TEST(ResultsMatch("собор св петра ", relaxedRules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, PreprocessBeforeTokenizationTest)
{
  TestStreet prt({{0.5, -0.5}, {0.0, 0.0}, {-0.5, 0.5}}, "Октябрьский проспект", "ru");
  TestStreet prd({{-0.5, -0.5}, {0.0, 0.0}, {0.5, 0.5}}, "Жуков проезд", "ru");
  TestStreet nabya({{0.0, -0.5}, {0.0, 0.0}, {0.0, 0.5}}, "Москворецкая набережная", "ru");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(prt);
    builder.Add(prd);
    builder.Add(nabya);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules = {ExactMatch(wonderlandId, prt)};
    TEST(ResultsMatch("Октябрьский проспект", rules), ());
    TEST(ResultsMatch("пр-т Октябрьский", rules), ());
    TEST(ResultsMatch("Октябрьский пр-т", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, prd)};
    TEST(ResultsMatch("Жуков проезд", rules), ());
    TEST(ResultsMatch("пр-д Жуков", rules), ());
    TEST(ResultsMatch("Жуков пр-д", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, nabya)};
    TEST(ResultsMatch("Москворецкая набережная", rules), ());
    TEST(ResultsMatch("наб-я Москворецкая", rules), ());
    TEST(ResultsMatch("Москворецкая наб-я", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetNameLocaleTest)
{
  StringUtf8Multilang streetName;
  streetName.AddString("default", "default");
  streetName.AddString("en", "english");
  streetName.AddString("ja", "japanese");
  TestStreet street({{0.0, -0.5}, {0.0, 0.0}, {0.0, 0.5}}, streetName);

  TestPOI nonameHouse({0.0, 0.0}, "", "en");
  nonameHouse.SetHouseNumber("3");
  nonameHouse.SetStreetName(street.GetName("ja"));

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(nonameHouse);
  });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 1.0));
  {
    Rules rules = {ExactMatch(countryId, nonameHouse)};
    TEST(ResultsMatch("default 3", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, RemoveDuplicatingStreets)
{
  string const streetName = "Октябрьский проспект";

  // Distance between centers should be less than 3km (0.027).
  TestStreet street1({{0.0, 0.0}, {0.0, 0.01}}, streetName, "ru");
  street1.SetType({"highway", "primary"});
  TestStreet street2({{0.0, 0.01}, {0.0, 0.015}}, streetName, "ru");
  street2.SetType({"highway", "secondary"});
  TestStreet street3({{0.0, 0.015}, {0.0, 0.02}}, streetName, "ru");
  street3.SetType({"highway", "footway"});
  TestStreet street4({{0.0, 0.02}, {0.0, 0.03}}, streetName, "ru");
  street4.SetType({"highway", "tertiary_link", "tunnel"});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street1);
    builder.Add(street2);
    builder.Add(street3);
    builder.Add(street4);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    auto request = MakeRequest(streetName);
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), 2, ());

    TEST(ResultsMatch({results[0]}, {ExactMatch(wonderlandId, street1)}), ());
    TEST(ResultsMatch({results[1]}, {ExactMatch(wonderlandId, street3)}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, ExactMatchTest)
{
  TestCafe lermontov({1, 1}, "Лермонтовъ", "ru");
  TestCity lermontovo({-1, -1}, "Лермонтово", "ru", 0 /* rank */);
  TestCafe cafe({-1.01, -1.01}, "", "ru");

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(lermontovo); });
  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe);
    builder.Add(lermontov);
  });

  {
    auto request = MakeRequest("cafe лермонтовъ ");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(2, results.size(), ("Unexpected number of retrieved cafes."));
    TEST(ResultsMatch({results[0]}, {ExactMatch(wonderlandId, lermontov)}), ());
    TEST(results[0].GetRankingInfo().m_exactMatch, ());
    TEST(!results[1].GetRankingInfo().m_exactMatch, ());
  }

  {
    auto request = MakeRequest("cafe лермонтово ");
    auto results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(2, results.size(), ("Unexpected number of retrieved cafes."));
    if (!ResultsMatch({results[0]}, {ExactMatch(wonderlandId, cafe)}))
      swap(results[0], results[1]);

    TEST(ResultsMatch({results[0]}, {ExactMatch(wonderlandId, cafe)}), ());
    TEST(ResultsMatch({results[1]}, {ExactMatch(wonderlandId, lermontov)}), ());
    TEST(results[0].GetRankingInfo().m_exactMatch, ());
    TEST(!results[1].GetRankingInfo().m_exactMatch, ());
  }

  {
    auto request = MakeRequest("cafe лермонтов ");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(2, results.size(), ("Unexpected number of retrieved cafes."));
    TEST(!results[0].GetRankingInfo().m_exactMatch, ());
    TEST(!results[1].GetRankingInfo().m_exactMatch, ());
  }

  {
    auto request = MakeRequest("cafe лермонтов");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(2, results.size(), ("Unexpected number of retrieved cafes."));
    TEST(results[0].GetRankingInfo().m_exactMatch, ());
    TEST(results[1].GetRankingInfo().m_exactMatch, ());
  }

  {
    auto request = MakeRequest("cafe лер");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, cafe), ExactMatch(wonderlandId, lermontov)};
    TEST(ResultsMatch(results, rules), ());

    TEST_EQUAL(2, results.size(), ("Unexpected number of retrieved cafes."));
    TEST(results[0].GetRankingInfo().m_exactMatch, ());
    TEST(results[1].GetRankingInfo().m_exactMatch, ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetSynonymPrefix)
{
  // Est is a prefix of "estrada".
  TestStreet street({{-1.0, -1.0}, {1.0, 1.0}}, "Boulevard Maloney Est", "en");

  TestPOI house({1.0, 1.0}, "", "en");
  house.SetHouseNumber("3");
  house.SetStreetName(street.GetName("en"));

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(house);
  });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 2.0));
  {
    Rules rules = {ExactMatch(countryId, house)};
    TEST(ResultsMatch("3 Boulevard Maloney Est", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, Strasse)
{
  TestStreet s1({{-1.0, -1.0}, {1.0, 1.0}}, "abcdstraße", "de");
  TestStreet s2({{1.0, -1.0}, {-1.0, 1.0}}, "xyz strasse", "de");
  TestStreet s3({{-2.0, -2.0}, {2.0, 2.0}}, "bahnhofplatz", "de");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(s1);
    builder.Add(s2);
    builder.Add(s3);
  });

  auto checkNoErrors = [&](string const & query, Rules const & rules)
  {
    auto request = MakeRequest(query, "de");
    auto const & results = request->Results();

    TEST(ResultsMatch(results, rules), (query));
    TEST_EQUAL(results.size(), 1, (query));
    TEST_EQUAL(results[0].GetRankingInfo().m_errorsMade, ErrorsMade(0), (query));
    auto const nameScore = results[0].GetRankingInfo().m_nameScore;
    TEST(nameScore == NameScore::FULL_MATCH || nameScore == NameScore::FULL_PREFIX, (query));
  };

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules = {ExactMatch(countryId, s1)};
    checkNoErrors("abcdstrasse ", rules);
    checkNoErrors("abcdstrasse", rules);
    checkNoErrors("abcdstr ", rules);
    checkNoErrors("abcdstr", rules);
    checkNoErrors("abcdstraße ", rules);
    checkNoErrors("abcdstraße", rules);
    checkNoErrors("abcd strasse ", rules);
    checkNoErrors("abcd strasse", rules);
    checkNoErrors("abcd straße ", rules);
    checkNoErrors("abcd straße", rules);
    checkNoErrors("abcd ", rules);
    checkNoErrors("abcd", rules);
  }
  {
    Rules rules = {ExactMatch(countryId, s2)};
    checkNoErrors("xyzstrasse ", rules);
    checkNoErrors("xyzstrasse", rules);
    checkNoErrors("xyzstr ", rules);
    checkNoErrors("xyzstr", rules);
    checkNoErrors("xyzstraße ", rules);
    checkNoErrors("xyzstraße", rules);
    checkNoErrors("xyz strasse ", rules);
    checkNoErrors("xyz strasse", rules);
    checkNoErrors("xyz straße ", rules);
    checkNoErrors("xyz straße", rules);
    checkNoErrors("xyz ", rules);
    checkNoErrors("xyz", rules);
  }
  {
    Rules rules = {ExactMatch(countryId, s3)};
    checkNoErrors("bahnhofplatz", rules);
    checkNoErrors("bahnhof platz", rules);
    checkNoErrors("bahnhof", rules);
    checkNoErrors("bahnhof ", rules);
    checkNoErrors("bahnhofpl", rules);
    checkNoErrors("bahnhofpl ", rules);
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetSynonymsWithMisprints)
{
  TestStreet leninsky({{0.0, -1.0}, {0.0, 1.0}}, "Ленинский проспект", "ru");
  TestStreet leningradsky({{0.0, -1.0}, {0.0, 1.0}}, "Ленинградский проспект", "ru");
  TestStreet nabrezhnaya({{1.0, -1.0}, {1.0, 1.0}}, "улица набрежная", "ru");
  TestStreet naberezhnaya({{2.0, -1.0}, {2.0, 1.0}}, "улица набережная", "ru");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(leninsky);
    builder.Add(leningradsky);
    builder.Add(nabrezhnaya);
    builder.Add(naberezhnaya);
  });

  SetViewport(m2::RectD(0.0, -1.0, 2.0, 1.0));
  {
    Rules const rules = {ExactMatch(countryId, leninsky)};
    TEST(ResultsMatch("ленинский", rules), ());
    TEST(ResultsMatch("ленинский проспект", rules), ());
    TEST(ResultsMatch("ленинский пропект", rules), ());

    // 2 errors + common _street_ token
    TEST(ResultsMatch("ленинская улица", rules, "ru"), ());

    TEST(ResultsMatch("ленинский street", rules, "en"), ());
    TEST(ResultsMatch("ленинский gatvė", rules, "lt"), ());

    TEST(ResultsMatch("ленинский gade", rules, "da"), ());
    TEST(ResultsMatch("ленинский straat", rules, "nl"), ());
  }
  {
    Rules rules = {ExactMatch(countryId, nabrezhnaya), ExactMatch(countryId, naberezhnaya)};
    TEST(ResultsMatch("улица набрежная", rules), ());
    TEST(ResultsMatch("набрежная", rules), ());
    TEST(ResultsMatch("улица набережная", rules), ());

    TEST(ResultsMatch("набрежная street", rules, "en"), ());
    TEST(ResultsMatch("набрежная gatvė", rules, "lt"), ());

    TEST(ResultsMatch("набрежная gade", rules, "da"), ());
    TEST(ResultsMatch("набрежная straat", rules, "nl"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, HouseOnStreetSynonymsWithMisprints)
{
  TestStreet tverskoi({{1.0, -1.0}, {1.0, 1.0}}, "Tverskoi Boulevard", "en");
  TestStreet leninsky({{0.0, -1.0}, {0.0, 1.0}}, "Leninsky Avenue", "en");
  TestStreet mira({{-1.0, -1.0}, {-1.0, 1.0}}, "Проспект Мира", "ru");

  TestPOI houseTverskoi({1.0, 0.0}, "", "en");
  houseTverskoi.SetHouseNumber("3");
  houseTverskoi.SetStreetName(tverskoi.GetName("en"));

  TestPOI houseLeninsky({0.0, 0.0}, "", "en");
  houseLeninsky.SetHouseNumber("5");
  houseLeninsky.SetStreetName(leninsky.GetName("en"));

  TestPOI houseMira({-1.0, 0.0}, "", "en");
  houseMira.SetHouseNumber("7");
  houseMira.SetStreetName(mira.GetName("ru"));

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(tverskoi);
    builder.Add(leninsky);
    builder.Add(mira);
    builder.Add(houseTverskoi);
    builder.Add(houseLeninsky);
    builder.Add(houseMira);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules rules = {ExactMatch(countryId, houseTverskoi)};
    Rules rulesWithStreet = {ExactMatch(countryId, houseTverskoi), ExactMatch(countryId, tverskoi)};
    TEST(AlternativeMatch("tverskoi 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tverskoi boulevard 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tverskooi bulevard 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tverskoi blvd 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tveskoi blvrd 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tverskoi boulevrd 3", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("tverskoi bolevard 3", {rules, rulesWithStreet}), ());
  }
  {
    Rules rules = {ExactMatch(countryId, houseLeninsky)};
    Rules rulesWithStreet = {ExactMatch(countryId, houseLeninsky), ExactMatch(countryId, leninsky)};
    TEST(AlternativeMatch("leninsky 5", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("leninsky avenue 5", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("leninnsky avenu 5", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("leninsky avneue 5", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("leninsky av 5", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("lenisky ave 5", {rules, rulesWithStreet}), ());
  }
  {
    Rules rules = {ExactMatch(countryId, houseMira)};
    Rules rulesWithStreet = {ExactMatch(countryId, houseMira), ExactMatch(countryId, mira)};
    TEST(AlternativeMatch("мира 7", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("проспект мира 7", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("пропект мира 7", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("прсопект мира 7", {rules, rulesWithStreet}), ());
    TEST(AlternativeMatch("пр-т мира 7", {rules, rulesWithStreet}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetSynonymPrefixMatch)
{
  TestStreet yesenina({{0.5, -0.5}, {0, 0}, {-0.5, 0.5}}, "Yesenina street", "en");

  TestPOI cafe({0, 0}, "", "en");
  cafe.SetTypes({{"amenity", "cafe"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(yesenina);
    builder.Add(cafe);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules = {ExactMatch(countryId, cafe)};
    TEST(ResultsMatch("Yesenina cafe ", rules), ());
    TEST(ResultsMatch("Cafe Yesenina ", rules), ());
    TEST(ResultsMatch("Cafe Yesenina", rules), ());
    TEST(ResultsMatch("Yesenina cafe", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SynonymMisprintsTest)
{
  TestStreet bolshaya({{0.5, -0.5}, {-0.5, 0.5}}, "большая дмитровка", "ru");
  TestCafe bolnaya({0.0, 0.0}, "больная дмитровка", "ru");
  TestStreet sw({{0.5, -0.5}, {0.5, 0.5}}, "southwest street", "en");
  TestStreet se({{-0.5, -0.5}, {-0.5, 0.5}}, "southeast street", "en");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(bolshaya);
    builder.Add(bolnaya);
    builder.Add(sw);
    builder.Add(se);
  });

  {
    Rules rules = {ExactMatch(wonderlandId, bolshaya), ExactMatch(wonderlandId, bolnaya)};
    TEST(OrderedResultsMatch("большая дмитровка",
                             {ExactMatch(wonderlandId, bolshaya), ExactMatch(wonderlandId, bolnaya)}),
         ());
    TEST(OrderedResultsMatch("больная дмировка",
                             {ExactMatch(wonderlandId, bolnaya), ExactMatch(wonderlandId, bolshaya)}),
         ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, bolshaya)};
    // "б" is a synonym for "большая" but not for "больная".
    TEST(ResultsMatch("б дмитровка", rules), ());
  }
  {
    /// @todo Results are controversial here, despite 2-errors matching.
    // "southeast" and "southwest" len is 9 and Levenstein distance is 2.
    TEST(OrderedResultsMatch("southeast street", {ExactMatch(wonderlandId, se), ExactMatch(wonderlandId, sw)}), ());
    TEST(OrderedResultsMatch("southwest street", {ExactMatch(wonderlandId, sw), ExactMatch(wonderlandId, se)}), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, sw)};
    // "sw" is a synonym for "southwest" but not for "southeast".
    TEST(ResultsMatch("sw street", rules), ());
  }
  {
    Rules rules = {ExactMatch(wonderlandId, se)};
    // "se" is a synonym for "southeast" but not for "southwest".
    TEST(ResultsMatch("se street", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetsFallback)
{
  TestStreet st1({{-0.5, -0.5}, {0.5, -0.5}}, "1st north street", "en");
  TestStreet st2({{-0.5, 0.5}, {0.5, 0.5}}, "2nd north street", "en");
  TestStreet rue1({{-1.5, -1.5}, {1.5, -1.5}}, "rue la foo", "fr");
  TestStreet rue2({{-1.5, 1.5}, {1.5, 1.5}}, "avenue la bar", "fr");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(st1);
    builder.Add(st2);
    builder.Add(rue1);
    builder.Add(rue2);
  });

  {
    TEST(ResultsMatch("1st street", {ExactMatch(wonderlandId, st1)}), ());
    TEST(ResultsMatch("2nd street", {ExactMatch(wonderlandId, st2)}), ());

    TEST(ResultsMatch("rue foo", {ExactMatch(wonderlandId, rue1)}, "fr"), ());
    TEST(ResultsMatch("rue bar", {ExactMatch(wonderlandId, rue2)}, "fr"), ());

    TEST(ResultsMatch("avenue la foo", {ExactMatch(wonderlandId, rue1)}, "fr"), ());
    TEST(ResultsMatch("av la bar", {ExactMatch(wonderlandId, rue2)}, "fr"), ());
  }

  {
    TEST(OrderedResultsMatch("1st north street", {ExactMatch(wonderlandId, st1)}), ());
    TEST(OrderedResultsMatch("2nd north street", {ExactMatch(wonderlandId, st2)}), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, VillagePostcodes)
{
  TestVillage marckolsheim({0, 0}, "Marckolsheim", "en", 10 /* rank */);
  marckolsheim.SetPostcode("67390");

  TestStreet street({{-0.5, 0.0}, {0, 0}, {0.5, 0.0}}, "Rue des Serpents", "en");

  TestBuilding building4({0.0, 0.00001}, "", "4", street.GetName("en"), "en");
  TestPOI poi({0.0, -0.00001}, "Carrefour", "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(marckolsheim);
    builder.Add(street);
    builder.Add(building4);
    builder.Add(poi);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules{ExactMatch(countryId, building4), ExactMatch(countryId, street)};
    // Test that we do not require the building to have a postcode if the village has.
    TEST(ResultsMatch("Rue des Serpents 4 Marckolsheim 67390 ", rules), ());
  }
  {
    Rules rules{ExactMatch(countryId, poi), ExactMatch(countryId, street)};
    // Test that we do not require the poi to have a postcode if the village has.
    TEST(ResultsMatch("Carrefour Rue des Serpents Marckolsheim 67390 ", rules), ());
  }
  {
    Rules rules{ExactMatch(countryId, street)};
    // Test that we do not require the street to have a postcode if the village has.
    TEST(ResultsMatch("Rue des Serpents Marckolsheim 67390 ", rules), ());
  }
  {
    Rules rules{ExactMatch(countryId, marckolsheim)};
    TEST(ResultsMatch("67390 ", rules), ());
    TEST(ResultsMatch("67390", rules), ());
    TEST(ResultsMatch("Marckolsheim 67390 ", rules), ());
    TEST(ResultsMatch("Marckolsheim 67390", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetPostcodes)
{
  TestStreet street({{-0.5, 0.0}, {0, 0}, {0.5, 0.0}}, "Rue des Serpents", "en");
  street.SetPostcode("67390");

  TestBuilding building4({0.0, 0.00001}, "", "4", street.GetName("en"), "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(building4);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules{ExactMatch(countryId, building4), ExactMatch(countryId, street)};
    // Test that we do not require the building to have a postcode if the street has.
    TEST(ResultsMatch("4 Rue des Serpents 67390 ", rules, "ru"), ());
  }
  {
    Rules rules{ExactMatch(countryId, street)};
    TEST(ResultsMatch("67390 ", rules), ());
    TEST(ResultsMatch("67390", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, CityPostcodes)
{
  TestCity moscow({0, 0}, "Moscow", "en", 100 /* rank */);
  moscow.SetPostcode("123456");

  TestStreet street({{-0.5, 0.0}, {0, 0}, {0.5, 0.0}}, "Tverskaya", "en");

  TestBuilding building({0.0, 0.00001}, "", "4", street.GetName("en"), "en");

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(moscow); });

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(moscow);
    builder.Add(street);
    builder.Add(building);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules{ExactMatch(countryId, building), ExactMatch(countryId, street)};
    // Test that we do not require the building to have a postcode if the city has.
    TEST(ResultsMatch("Tverskaya 4 Moscow 123456 ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetNumber)
{
  TestStreet street({{-1.0, -1.0}, {1.0, 1.0}}, "Симферопольское шоссе", "ru");
  street.SetRoadNumber("M2");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(street); });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 2.0));
  {
    Rules rules = {ExactMatch(countryId, street)};
    TEST(ResultsMatch("M2 ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetNumberEnriched)
{
  TestStreet street({{-1.0, -1.0}, {1.0, 1.0}}, "Нева", "ru");
  street.SetRoadNumber("M-11;ru:national/M-11");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(street); });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 2.0));
  {
    Rules rules = {ExactMatch(countryId, street)};
    TEST(ResultsMatch("M-11 ", rules), ());
  }

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 2.0));
  {
    Rules rules = {};
    TEST(ResultsMatch("ru ", rules), ());
    TEST(ResultsMatch("national ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, PostcodesErrorTest)
{
  TestPOI postbox({0.0, 0.0}, "127001", "default");
  postbox.SetTypes({{"amenity", "post_box"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(postbox); });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 1.0));
  {
    Rules rules = {ExactMatch(countryId, postbox)};
    TEST(ResultsMatch("127001", rules), ());
  }
  {
    // Misprints are not allowed for postcodes.
    Rules rules = {};
    TEST(ResultsMatch("127002", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, OrderCountries)
{
  string const cafeLandName = "CafeLand";
  string const UkCountryName = "UK";
  TestCity london({1.0, 1.0}, "London", "en", 100 /* rank */);
  TestStreet piccadilly({{0.5, 0.5}, {1.5, 1.5}}, "Piccadilly Circus", "en");
  TestVillage cambridge({3.0, 3.0}, "Cambridge", "en", 5 /* rank */);
  TestStreet wheeling({{2.5, 2.5}, {3.5, 3.5}}, "Wheeling Avenue", "en");

  TestPOI dummyPoi({0.0, 4.0}, "dummy", "en");
  TestCafe londonCafe({-10.01, 14.0}, "London Piccadilly cafe", "en");
  TestCafe cambridgeCafe({-10.02, 14.01}, "Cambridge Wheeling cafe", "en");

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(london); });
  auto UkId = BuildCountry(UkCountryName, [&](TestMwmBuilder & builder)
  {
    builder.Add(london);
    builder.Add(piccadilly);
    builder.Add(cambridge);
    builder.Add(wheeling);
  });

  auto cafeLandId = BuildCountry(cafeLandName, [&](TestMwmBuilder & builder)
  {
    builder.Add(dummyPoi);
    builder.Add(londonCafe);
    builder.Add(cambridgeCafe);
  });

  auto const UkCountryRect = m2::RectD(0.5, 0.5, 3.5, 3.5);
  auto const cafeLandRect = m2::RectD(-10.5, 4.0, 0.0, 14.5);
  auto const viewportRect = m2::RectD(-1.0, 4.0, 0.0, 5.0);
  SetViewport(viewportRect);
  TEST(!viewportRect.IsIntersect(UkCountryRect), ());
  TEST(viewportRect.IsIntersect(cafeLandRect), ());

  {
    auto request = MakeRequest("London Piccadilly");
    auto const & results = request->Results();

    TEST_EQUAL(results.size(), 2, ());
    // (UkId, piccadilly) should be ranked first, it means it was in the first batch.
    TEST(ResultsMatch({results[0]}, {ExactMatch(UkId, piccadilly)}), ());
    TEST(ResultsMatch({results[1]}, {ExactMatch(cafeLandId, londonCafe)}), ());
  }
  {
    auto request = MakeRequest("Cambridge Wheeling");
    auto const & results = request->Results();

    TEST_EQUAL(results.size(), 2, ());
    TEST(ResultsMatch({results[0]}, {ExactMatch(cafeLandId, cambridgeCafe)}), ());
    TEST(ResultsMatch({results[1]}, {ExactMatch(UkId, wheeling)}), ());
    // (UkId, wheeling) has higher rank but it's second in results because it was not in the first
    // batch.
    TEST_GREATER(results[1].GetRankingInfo().GetLinearModelRank(), results[0].GetRankingInfo().GetLinearModelRank(),
                 ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, Suburbs)
{
  TestSuburb suburb({0, 0}, "Bloomsbury", "en");

  TestStreet street({{-0.5, -0.5}, {0, 0}, {0.5, 0.5}}, "Malet place", "en");

  TestBuilding house({0.5, 0.5}, "", "3", street.GetName("en"), "en");

  TestCafe cafe({0.01, 0.01}, "", "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(suburb);
    builder.Add(street);
    builder.Add(house);
    builder.Add(cafe);
  });

  auto const testFullMatch = [&](std::string const & query, auto const & expected)
  {
    auto request = MakeRequest(query);
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 0, (results));
    TEST(IsResultMatches(results[0], expected), (query, results));

    auto const & info = results[0].GetRankingInfo();
    TEST(info.m_exactMatch, ());
    TEST(info.m_allTokensUsed, ());
    TEST(fabs(info.m_matchedFraction - 1) < 1.0E-12, (info.m_matchedFraction));
  };

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    testFullMatch("Malet place 3, Bloomsbury ", ExactMatch(countryId, house));
    // @todo Since cafe is a POI type instead of a name, it doesn't currently contribute to matchedFraction.
    // That results in failing TEST_ALMOST_EQUAL_ABS above. This would be good to fix.
    // testFullMatch("Bloomsbury cafe ", ExactMatch(countryId, cafe));
    testFullMatch("Bloomsbury ", ExactMatch(countryId, suburb));
  }
}

UNIT_CLASS_TEST(ProcessorTest, Suburbs1)
{
  // The same with neighborhood
  TestSuburb suburb({0, 0}, "les Planes", "default");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(suburb); });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));

  /// @todo Should debug this case. Actually, bad matching because of "carrer".
  Rules rules = {ExactMatch(countryId, suburb)};
  TEST(ResultsMatch("carrer de les planes", rules), ());
}

UNIT_CLASS_TEST(ProcessorTest, ViewportFilter)
{
  TestStreet street23({{0.5, -1.0}, {0.5, 1.0}}, "23rd February street", "en");
  TestStreet street8({{0.0, -1.0}, {0.0, 1.0}}, "8th March street", "en");

  auto const countryId = BuildCountry("Wounderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street23);
    builder.Add(street8);
  });

  {
    SearchParams params;
    params.m_query = "8th March street 23";
    params.m_inputLocale = "en";
    params.m_viewport = m2::RectD(-1.0, -1.0, 1.0, 1.0);
    params.m_mode = Mode::Viewport;

    /// @todo If we gonna show "relaxed" street result, will be a lot of dummies:
    /// https://github.com/organicmaps/organicmaps/issues/4190

    // |street23| should not appear in viewport search because it has 2 unmatched tokens.
    // |street8| has 1 unmatched token.
    // Rules const rules = {ExactMatch(countryId, street8)};
    Rules const rules;

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    SearchParams params;
    params.m_query = "8th March street 23";
    params.m_inputLocale = "en";
    params.m_viewport = m2::RectD(-1.0, -1.0, 1.0, 1.0);
    params.m_mode = Mode::Everywhere;

    /// @todo |street23| should be in everywhere search results because everywhere search mode does not
    /// have matched tokens number restriction. Or not?
    Rules const rules = {ExactMatch(countryId, street8) /*, ExactMatch(countryId, street23) */};

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, FilterStreetPredictions)
{
  TestCity smallCity({3.0, 0.0}, "SmallCity", "en", 1 /* rank */);

  TestStreet lenina0({{0.0, -1.0}, {0.0, 1.0}}, "Lenina", "en");
  TestStreet lenina1({{1.0, -1.0}, {1.0, 1.0}}, "Lenina", "en");
  TestStreet lenina2({{2.0, -1.0}, {2.0, 1.0}}, "Lenina", "en");
  TestStreet lenina3({{3.0, -1.0}, {3.0, 1.0}}, "Lenina", "en");

  auto const countryId = BuildCountry("Wounderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(lenina0);
    builder.Add(lenina1);
    builder.Add(lenina2);
    builder.Add(lenina3);
  });

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(smallCity); });

  SearchParams defaultParams;
  defaultParams.m_query = "Lenina";
  defaultParams.m_inputLocale = "en";
  defaultParams.m_viewport = m2::RectD(-1.0, -1.0, 1.0, 1.0);  // viewport center is {0, 0}
  defaultParams.m_mode = Mode::Everywhere;

  {
    Rules const rules = {ExactMatch(countryId, lenina0), ExactMatch(countryId, lenina1), ExactMatch(countryId, lenina2),
                         ExactMatch(countryId, lenina3)};

    TestSearchRequest request(m_engine, defaultParams);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  double const smallRadius = mercator::DistanceOnEarth({0, 0}, {1, 0}) / 2.0;
  {
    auto params = defaultParams;
    params.m_filteringParams.m_maxStreetsCount = 2;
    params.m_filteringParams.m_streetSearchRadiusM = smallRadius;

    Rules const rules = {ExactMatch(countryId, lenina0), ExactMatch(countryId, lenina1)};

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    auto params = defaultParams;
    params.m_filteringParams.m_maxStreetsCount = 1;
    params.m_filteringParams.m_streetSearchRadiusM = smallRadius;
    params.m_query = "SmallCity Lenina";

    // One near with viewport center and one near with city center.
    Rules const rules = {ExactMatch(countryId, lenina0), ExactMatch(countryId, lenina3)};

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }
}

/*
UNIT_CLASS_TEST(ProcessorTest, FilterVillages)
{
  TestState moscowRegion({10.0, 10.0}, "Moscow Region", "en");
  // |moscowRegion| feature should belong to MoscowRegion with some margin due to mwmPointAccuracy.
  TestPOI dummy({9.99, 9.99}, "", "en");
  uint8_t constexpr rank = 5;
  TestVillage petrovskoeMoscow({10.5, 10.5}, "Petrovskoe", "en", rank);

  TestVillage petrovskoe0({0.0, 0.0}, "Petrovskoe", "en", rank);
  TestVillage petrovskoe1({1.0, 1.0}, "Petrovskoe", "en", rank);
  TestVillage petrovskoe2({2.0, 2.0}, "Petrovskoe", "en", rank);

  auto const moscowId = BuildCountry("MoscowRegion", [&](TestMwmBuilder & builder) {
    builder.Add(petrovskoeMoscow);
    builder.Add(dummy);
  });

  auto const otherId = BuildCountry("OtherRegion", [&](TestMwmBuilder & builder) {
    builder.Add(petrovskoe0);
    builder.Add(petrovskoe1);
    builder.Add(petrovskoe2);
  });

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(moscowRegion); });

  SearchParams defaultParams;
  defaultParams.m_query = "Petrovskoe";
  defaultParams.m_inputLocale = "en";
  defaultParams.m_viewport = m2::RectD(-1.0, -1.0, 1.0, 1.0);
  defaultParams.m_mode = Mode::Everywhere;
  defaultParams.m_filteringParams.m_villageSearchRadiusM = TestSearchRequest::kDefaultTestVillageSearchRadiusM;

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0), ExactMatch(otherId, petrovskoe1),
                         ExactMatch(otherId, petrovskoe2), ExactMatch(moscowId, petrovskoeMoscow)};

    TestSearchRequest request(m_engine, defaultParams);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0), ExactMatch(otherId, petrovskoe1),
                         ExactMatch(otherId, petrovskoe2)};

    auto params = defaultParams;
    params.m_filteringParams.m_villageSearchRadiusM =
        mercator::DistanceOnEarth(params.m_viewport.Center(), petrovskoeMoscow.GetCenter()) - 1.0;

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0), ExactMatch(otherId, petrovskoe1)};

    auto params = defaultParams;
    params.m_filteringParams.m_villageSearchRadiusM =
        mercator::DistanceOnEarth(params.m_viewport.Center(), petrovskoe2.GetCenter()) - 1.0;

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0)};

    auto params = defaultParams;
    params.m_filteringParams.m_villageSearchRadiusM =
        mercator::DistanceOnEarth(params.m_viewport.Center(), petrovskoe1.GetCenter()) - 1.0;

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0), ExactMatch(otherId, petrovskoe2)};

    auto params = defaultParams;
    params.m_position = {2.0, 2.0};
    params.m_filteringParams.m_villageSearchRadiusM =
        min(mercator::DistanceOnEarth(params.m_viewport.Center(), petrovskoe1.GetCenter()),
            mercator::DistanceOnEarth(*params.m_position, petrovskoe1.GetCenter()));
    params.m_filteringParams.m_villageSearchRadiusM -= 1.0;

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }

  {
    Rules const rules = {ExactMatch(otherId, petrovskoe0), ExactMatch(moscowId, petrovskoeMoscow)};

    auto params = defaultParams;
    params.m_filteringParams.m_villageSearchRadiusM =
        mercator::DistanceOnEarth(params.m_viewport.Center(), petrovskoe1.GetCenter()) - 1.0;
    params.m_query = "Petrovskoe Moscow Region";

    TestSearchRequest request(m_engine, params);
    request.Run();
    TEST(ResultsMatch(request.Results(), rules), ());
  }
}
*/

UNIT_CLASS_TEST(ProcessorTest, MatchedFraction)
{
  string const streetName = "Октябрьский проспaект";

  TestStreet street1({{-1.0, -1.0}, {1.0, 1.0}}, "Первомайская", "ru");
  TestStreet street2({{-1.0, 1.0}, {1.0, -1.0}}, "8 марта", "ru");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street1);
    builder.Add(street2);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    // |8 марта| should not match because matched fraction is too low (1/13 <= 0.1).
    Rules rules = {ExactMatch(countryId, street1)};
    TEST(ResultsMatch("первомайская 8 ", rules), ());
  }
  {
    Rules rules = {ExactMatch(countryId, street2)};
    TEST(ResultsMatch("8 ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, MatchAroundPivotInMwmWithCity)
{
  std::string const lang = "en";

  TestCity minsk({-10.0, -10.0}, "Minsk", lang, 100 /* rank */);
  // World.mwm should intersect viewport.
  TestCity dummy({10.0, 10.0}, "Dummy", lang, 1 /* rank */);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(minsk);
    builder.Add(dummy);
  });

  TestCafe minskCafe({-9.99, -9.99}, "Minsk cafe", lang);
  auto minskId = BuildCountry("Minsk", [&](TestMwmBuilder & builder)
  {
    builder.Add(minsk);
    builder.Add(minskCafe);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    // UPD: Of course, we should show Minsk cafe _after_ Minsk city.
    Rules rules = {ExactMatch(worldId, minsk), ExactMatch(minskId, minskCafe)};
    TEST(OrderedResultsMatch("Minsk ", rules), ());
    TEST(OrderedResultsMatch("Minsk", rules), ());
  }
  {
    // We search for pois until we find result with all tokens used. We do not emit relaxed result
    // from world.
    Rules rules = {ExactMatch(minskId, minskCafe)};
    TEST(ResultsMatch("Minsk cafe", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, LocalityScorer)
{
  TestCity sp0({0.0, 0.0}, "San Pedro", "en", 50 /* rank */);
  TestCity sp1({1.0, 1.0}, "San Pedro", "en", 50 /* rank */);
  TestCity sp2({2.0, 2.0}, "San Pedro", "en", 50 /* rank */);
  TestCity sp3({3.0, 3.0}, "San Pedro", "en", 50 /* rank */);
  TestCity sp4({4.0, 4.0}, "San Pedro", "en", 50 /* rank */);
  TestCity spAtacama({5.5, 5.5}, "San Pedro de Atacama", "en", 100 /* rank */);
  TestCity spAlcantara({6.5, 6.5}, "San Pedro de Alcantara", "en", 40 /* rank */);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(sp0);
    builder.Add(sp1);
    builder.Add(sp2);
    builder.Add(sp3);
    builder.Add(sp4);
    builder.Add(spAtacama);
    builder.Add(spAlcantara);
  });

  SetViewport(m2::RectD(0.0, 0.0, 2.0, 2.0));
  {
    Rules rules = {ExactMatch(worldId, spAtacama)};
    TEST(ResultsMatch("San Pedro de Atacama ", rules), ());
  }
  {
    // spAlcantara has the same cosine similarity as sp0..sp4 and lower rank but
    // more matched tokens.
    Rules rules = {ExactMatch(worldId, spAlcantara)};
    TEST(ResultsMatch("San Pedro de Alcantara ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetWithNumber)
{
  TestStreet street1({{-0.5, 1.0}, {0.0, 1.0}, {0.5, 1.0}}, "1-я Тверская-Ямская", "ru");
  TestStreet street8({{-0.5, 1.0}, {0.0, 0.0}, {0.5, 0.0}}, "8 Марта", "ru");
  TestStreet street11({{-0.5, -1.0}, {0.0, -1.0}, {0.5, -1.0}}, "11-я Магистральная", "ru");

  TestBuilding building1({0.0, 1.00001}, "", "1", street1.GetName("ru"), "en");
  TestBuilding building8({0.0, 0.00001}, "", "8", street8.GetName("ru"), "en");
  TestBuilding building11({0.0, -1.00001}, "", "11", street11.GetName("ru"), "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street1);
    builder.Add(street8);
    builder.Add(street11);
    builder.Add(building1);
    builder.Add(building8);
    builder.Add(building11);
  });

  SetViewport(m2::RectD(-1.0, -1.0, 1.0, 1.0));
  {
    Rules rules{ExactMatch(countryId, building1), ExactMatch(countryId, street1)};
    TEST(ResultsMatch("1-я Тверская-Ямская 1 ", rules), ());
  }
  {
    Rules rules{ExactMatch(countryId, building8), ExactMatch(countryId, street8)};
    TEST(ResultsMatch("8 Марта 8  ", rules), ());
  }
  {
    Rules rules{ExactMatch(countryId, building11), ExactMatch(countryId, street11)};
    TEST(ResultsMatch("11-я Магистральная 11 ", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SimilarLanguage)
{
  auto testLanguage = [&](string language, string searchString, bool expectedRes)
  {
    auto request = MakeRequest(searchString, language);
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), expectedRes ? 1 : 0, (results, language, searchString, expectedRes));
  };

  TestMultilingualPOI poi({0.0, 0.0}, "default",
                          {{"en", "Jiyugaoka Station"},
                           {"int_name", "international"},
                           {"ja", "自由が丘"},
                           {"ja_kana", "じゆうがおか"},
                           {"ko", "지유가오카"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(poi); });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  // Languages to search: default, English, international, device language (English by default),
  // languages similar to device language, input language, languages similar to input language.

  // Search must use default, English and international languages for any query locale.
  testLanguage("it", "default", true);
  testLanguage("it", "Jiyugaoka Station", true);
  testLanguage("it", "international", true);

  testLanguage("ja", "自由が丘", true);
  // ja_kana is similar to ja. Search must use both ja and ja_kana for ja locale.
  testLanguage("ja", "じゆうがおか", true);

  // ko is not in language list if query locale is not ko.
  testLanguage("ja", "지유가오카", false);
  testLanguage("en", "지유가오카", false);
  // ko is in language list if query locale is ko.
  testLanguage("ko", "지유가오카", true);
}

UNIT_CLASS_TEST(ProcessorTest, AltAndOldName)
{
  TestMultilingualPOI poi({0.0, 0.0}, "default", {{"en", "english"}, {"alt_name", "alternative"}, {"old_name", "old"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(poi); });

  SetViewport(m2::RectD(-1, -1, 1, 1));
  {
    Rules rules{ExactMatch(wonderlandId, poi)};
    TEST(ResultsMatch("default", rules), ());
    TEST(ResultsMatch("english", rules), ());
    TEST(ResultsMatch("alternative", rules), ());
    TEST(ResultsMatch("old", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestRankingInfo_IsAltOrOldName)
{
  StringUtf8Multilang cityName;
  cityName.AddString("default", "Санкт-Петербург");
  cityName.AddString("alt_name", "Питер");
  cityName.AddString("old_name", "Ленинград");
  TestCity city({0.0, 0.0}, cityName, 100 /* rank */);

  StringUtf8Multilang streetName;
  streetName.AddString("default", "Большой проспект Васильевского Острова");
  streetName.AddString("alt_name", "Большой проспект В. О.");
  streetName.AddString("old_name", "проспект Пролетарской Победы");
  TestStreet street({{0.0, -0.5}, {0.0, 0.0}, {0.0, 0.5}}, streetName);

  TestMultilingualPOI poi({0.0, 0.0}, "KFC", {{"alt_name", "Kentucky Fried Chicken"}, {"old_name", "Ростикс"}});

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(street);
    builder.Add(poi);
  });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  auto checkIsAltOrOldName = [&](string const & query, bool isAltOrOldName)
  {
    auto request = MakeRequest(query, "ru");
    auto const & results = request->Results();

    Rules rules{ExactMatch(wonderlandId, poi)};
    bool found = false;
    for (auto const & result : results)
    {
      if (ResultsMatch({result}, rules))
      {
        found = true;
        TEST_EQUAL(result.GetRankingInfo().m_nameScore, NameScore::FULL_MATCH, (query, result));
        TEST_EQUAL(result.GetRankingInfo().m_isAltOrOldName, isAltOrOldName, (query, result));
      }
    }
    TEST(found, (query));
  };

  checkIsAltOrOldName("Санкт-Петербург Большой проспект Васильевского Острова KFC", false);
  checkIsAltOrOldName("Питер Большой проспект Васильевского Острова KFC", true);
  checkIsAltOrOldName("Ленинград Большой проспект Васильевского Острова KFC", true);
  checkIsAltOrOldName("Санкт-Петербург Большой проспект В. О. KFC", true);
  checkIsAltOrOldName("Питер Большой проспект В. О. KFC", true);
  checkIsAltOrOldName("Ленинград Большой проспект В. О. KFC", true);
  checkIsAltOrOldName("Санкт-Петербург проспект Пролетарской Победы KFC", true);
  checkIsAltOrOldName("Питер проспект Пролетарской Победы KFC", true);
  checkIsAltOrOldName("Ленинград проспект Пролетарской Победы KFC", true);
  checkIsAltOrOldName("Санкт-Петербург Большой проспект Васильевского Острова Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Питер Большой проспект Васильевского Острова Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Ленинград Большой проспект Васильевского Острова Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Санкт-Петербург Большой проспект В. О. Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Питер Большой проспект В. О. Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Ленинград Большой проспект В. О. Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Санкт-Петербург проспект Пролетарской Победы Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Питер проспект Пролетарской Победы Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Ленинград проспект Пролетарской Победы Kentucky Fried Chicken", true);
  checkIsAltOrOldName("Санкт-Петербург Большой проспект Васильевского Острова Ростикс", true);
  checkIsAltOrOldName("Питер Большой проспект Васильевского Острова Ростикс", true);
  checkIsAltOrOldName("Ленинград Большой проспект Васильевского Острова Ростикс", true);
  checkIsAltOrOldName("Санкт-Петербург Большой проспект В. О. Ростикс", true);
  checkIsAltOrOldName("Питер Большой проспект В. О. Ростикс", true);
  checkIsAltOrOldName("Ленинград Большой проспект В. О. Ростикс", true);
  checkIsAltOrOldName("Санкт-Петербург проспект Пролетарской Победы Ростикс", true);
  checkIsAltOrOldName("Питер проспект Пролетарской Победы Ростикс", true);
  checkIsAltOrOldName("Ленинград проспект Пролетарской Победы Ростикс", true);
}

UNIT_CLASS_TEST(ProcessorTest, JaKanaNormalizationTest)
{
  TestPOI poiHiragana({0.0, 0.0}, "とうきょうと", "default");
  TestPOI poiKatakana({1.0, 1.0}, "トウキョウト", "default");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(poiHiragana);
    builder.Add(poiKatakana);
  });

  SetViewport(m2::RectD(0.0, 0.0, 1.0, 1.0));
  {
    Rules rules = {ExactMatch(countryId, poiHiragana), ExactMatch(countryId, poiKatakana)};
    TEST(ResultsMatch("とうきょうと", rules), ());
    TEST(ResultsMatch("トウキョウト", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, TestRankingInfo_MultipleOldNames)
{
  StringUtf8Multilang cityName;
  cityName.AddString("default", "Санкт-Петербург");
  cityName.AddString("old_name", "Ленинград;Петроград");
  TestCity city({0.0, 0.0}, cityName, 100 /* rank */);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });

  SetViewport(m2::RectD(-1, -1, 1, 1));

  auto checkResult = [&](string const & query, string const & expectedName)
  {
    auto request = MakeRequest(query, "ru");
    auto const & results = request->Results();

    Rules rules{ExactMatch(worldId, city)};
    TEST_EQUAL(results.size(), 1, ());
    TEST(ResultsMatch(results, rules), ());
    TEST_EQUAL(results[0].GetRankingInfo().m_nameScore, NameScore::FULL_MATCH, (query, results));
    TEST_EQUAL(results[0].GetString(), expectedName, (query, results));
  };

  checkResult("Санкт-Петербург", "Санкт-Петербург");
  checkResult("Ленинград", "Санкт-Петербург (Ленинград)");
  checkResult("Петроград", "Санкт-Петербург (Петроград)");
}

/// @todo We are not ready for this test yet.
/// https://github.com/organicmaps/organicmaps/issues/2961
/*
UNIT_CLASS_TEST(ProcessorTest, BurgerStreet)
{
  TestPOI burger({1.0, 1.0}, "Dummy", "en");
  burger.SetTypes({{"amenity", "fast_food"}, {"cuisine", "burger"}});

  TestStreet street({{2.0, 2.0}, {3.0, 3.0}}, "Burger street", "en");

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(burger);
    builder.Add(street);
  });

  SetViewport(m2::RectD(0, 0, 3, 3));

  {
    Rules rules{ExactMatch(countryId, burger), ExactMatch(countryId, street)};
    TEST(ResultsMatch("burger", rules), ());
  }
}
*/

UNIT_CLASS_TEST(ProcessorTest, PostCategoryTest)
{
  TestPOI office({0, 0}, "PO", "default");
  office.SetTypes({{"amenity", "post_office"}});

  TestPOI box({1, 1}, "PB", "default");
  box.SetTypes({{"amenity", "post_box"}});

  TestPOI locker({2, 2}, "PL", "default");
  locker.SetTypes({{"amenity", "parcel_locker"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(office);
    builder.Add(box);
    builder.Add(locker);
  });

  SetViewport(m2::RectD(0, 0, 3, 3));

  {
    Rules rules{ExactMatch(countryId, office), ExactMatch(countryId, box), ExactMatch(countryId, locker)};
    TEST(ResultsMatch("Oficina de correos", rules, "es"), ());
  }

  {
    Rules rules{ExactMatch(countryId, office), ExactMatch(countryId, box), ExactMatch(countryId, locker)};
    TEST(CategoryMatch("Oficina de correos", rules, "es"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, SportTest)
{
  TestPOI tennis({0, 0}, "xxx", "uk");
  tennis.SetTypes({{"leisure", "pitch"}, {"sport", "tennis"}});

  TestPOI soccer({1, 1}, "yyy", "be");
  soccer.SetTypes({{"leisure", "pitch"}, {"sport", "soccer"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(tennis);
    builder.Add(soccer);
  });

  SetViewport(m2::RectD(0, 0, 3, 3));

  {
    Rules rules{ExactMatch(countryId, tennis), ExactMatch(countryId, soccer)};
    TEST(ResultsMatch("sportplatz", rules, "de"), ());
  }

  {
    Rules rules{ExactMatch(countryId, tennis)};
    TEST(ResultsMatch("теннис", rules, "ru"), ());
  }

  {
    // Categories match accepts full category name only.
    TEST(CategoryMatch("Большой", {}, "ru"), ());

    Rules rules{ExactMatch(countryId, soccer)};
    TEST(CategoryMatch("Piłka nożna", rules, "pl"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, PoiStreetCity_FancyMatch)
{
  using namespace mercator;
  TestCity moloCity(FromLatLon(54.3073327, 26.8389111), "Молодечно", "ru", feature::PopulationToRank(100000));
  TestCity minskCity(FromLatLon(53.9024716, 27.5618225), "Минск", "ru", feature::PopulationToRank(2000000));

  TestStreet moloStreet({FromLatLon(54.3082251, 26.8319660), FromLatLon(54.3071611, 26.8379171)}, "улица Льва Толстого",
                        "ru");
  TestStreet minskStreet({FromLatLon(53.8861373, 27.5492881), FromLatLon(53.8908963, 27.5422647)}, "улица Толстого",
                         "ru");

  TestPOI moloBusStop(FromLatLon(54.3082210, 26.8349911), "улица Буховщина", "en");
  moloBusStop.SetTypes({{"highway", "bus_stop"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(moloCity);
    builder.Add(minskCity);
  });

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(moloCity);
    builder.Add(minskCity);
    builder.Add(moloStreet);
    builder.Add(minskStreet);
    builder.Add(moloBusStop);
  });

  SetViewport(RectByCenterLatLonAndSizeInMeters(53.8861373, 27.5492881, 100));  // Minsk

  // moloBusStop (on second place) was matched like:
  // prefix name match = "улица", near street = "Толстого", in city = "Молодечно".
  Rules const rules = {
      ExactMatch(countryId, moloStreet),
      ExactMatch(countryId, moloBusStop),
      ExactMatch(countryId, minskStreet),
  };
  TEST(OrderedResultsMatch("улица Толстого Молодечно", rules), ());
}

UNIT_CLASS_TEST(ProcessorTest, ComplexPoi_Rank)
{
  TestBuilding landuse({-1, -1, 1, 1}, "Telekom", "5", "xxx", "de");
  landuse.SetType(classif().GetTypeByPath({"landuse", "commercial"}));
  TestPOI poiInMall({0, 0}, "yyy", "de");
  poiInMall.SetTypes({{"shop", "clothes"}});
  TestPOI telekom({2, 2}, "Telekom shop", "de");
  telekom.SetTypes({{"shop", "mobile_phone"}});

  auto countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(landuse);
    builder.Add(poiInMall);
    builder.Add(telekom);
  });

  SetViewport({-0.5, -0.5, 0.5, 0.5});

  Rules const rules = {ExactMatch(countryId, telekom), ExactMatch(countryId, poiInMall)};
  TEST(OrderedResultsMatch("Telekom shop", rules), ());
}

UNIT_CLASS_TEST(ProcessorTest, Place_Region)
{
  TestPlace region({1, 1}, "Carthage", "en", classif().GetTypeByPath({"place", "region"}));

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(region); });

  Rules rules{ExactMatch(worldId, region)};
  TEST(ResultsMatch("carth", rules, "en"), ());
}

UNIT_CLASS_TEST(ProcessorTest, FuzzyCategories)
{
  TestPOI cafe({0, 0.01}, "xxx", "en");
  cafe.SetTypes({{"amenity", "cafe"}});

  TestPOI cosmetics({0, 0.02}, "yyy", "en");
  cosmetics.SetTypes({{"shop", "cosmetics"}});

  TestPOI shoes({0, 0.03}, "ecco", "en");
  shoes.SetTypes({{"shop", "shoes"}});

  TestPOI organic({0, 0.04}, "zzz", "en");
  organic.SetTypes({{"shop", "grocery"}, {"organic", "yes"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(cafe);
    builder.Add(cosmetics);
    builder.Add(shoes);
    builder.Add(organic);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, cafe)};
    TEST(ResultsMatch("cafe", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, shoes)};
    TEST(ResultsMatch("shoe", rules), ());
    TEST(ResultsMatch("shoes", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, shoes)};
    TEST(ResultsMatch("ecco", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, StreetCategories)
{
  std::string const lang = "en";

  TestStreet street({{-1, -1}, {1, 1}}, "Avenida Santa Fe", lang);
  street.SetType({"highway", "secondary"});

  TestPOI bus({0, 0}, "Avenida Santa Fe", lang);
  bus.SetTypes({{"highway", "bus_stop"}});

  TestPOI shop({-0.5, -0.5}, "Galerías Bond Street", lang);
  shop.SetTypes({{"shop", "department_store"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(bus);
    builder.Add(shop);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {
        ExactMatch(wonderlandId, street),
        ExactMatch(wonderlandId, bus),
    };
    TEST(OrderedResultsMatch("avenida santa fe ", rules), ());
  }

  {
    Rules const rules = {
        ExactMatch(wonderlandId, street),
        ExactMatch(wonderlandId, bus),
    };
    TEST(OrderedResultsMatch("avenida santa fe street ", rules), ());
  }

  {
    Rules const rules = {
        ExactMatch(wonderlandId, street),
        ExactMatch(wonderlandId, bus),
    };
    TEST(OrderedResultsMatch(MakeRequest("avenida santa fe улица ", "ru")->Results(), rules), ());
  }
}

// https://github.com/organicmaps/organicmaps/issues/4421
UNIT_CLASS_TEST(ProcessorTest, BarcelonaStreet)
{
  TestStreet street({{-1, -1}, {1, 1}}, "Carrer de la Concòrdia", "default");
  street.SetType({"highway", "residential"});
  TestStreet highway({{-0.9, -0.9}, {0.9, -0.9}}, "C-59 Carretera de Mollet", "default");
  highway.SetType({"highway", "trunk"});
  highway.SetRoadNumber("C-59");

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(highway);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {
        ExactMatch(wonderlandId, street),
        // 1 token match is discarded for _relaxed_
        // ExactMatch(wonderlandId, highway),
    };
    TEST(OrderedResultsMatch(MakeRequest("carrer de concordia 59", "en")->Results(), rules), ());
    // Add some misspellings.
    TEST(OrderedResultsMatch(MakeRequest("carrer concoria 59", "en")->Results(), rules), ());
    TEST(OrderedResultsMatch(MakeRequest("carer la concoria 59", "en")->Results(), rules), ());
  }

  {
    Rules const rules = {
        ExactMatch(wonderlandId, street),
        ExactMatch(wonderlandId, highway),
    };
    TEST(OrderedResultsMatch(MakeRequest("concordia 59", "en")->Results(), rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, ComplexPoi_Match)
{
  std::string const lang = "be";
  double constexpr eps = 1.0E-3;  // ~111m
  TestStreet street({{0.99, 1 + eps}, {1, 1 + eps}}, "Задворʼенская вуліца", lang);
  TestBuilding building({1 - eps, 1 - eps}, "СТАА Фрэор Рэфрыгерайшн", "8", street.GetName(lang), lang);

  // ~ 1km x 1km
  TestBuilding landuse({0.99, 0.99, 1, 1}, std::string(building.GetName(lang)), "", "", lang);
  landuse.SetType(classif().GetTypeByPath({"landuse", "industrial"}));

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street);
    builder.Add(building);
    builder.Add(landuse);
  });

  {
    Rules const rules = {ExactMatch(wonderlandId, building), ExactMatch(wonderlandId, landuse)};
    TEST(ResultsMatch("фрэор", rules), ());
  }

  {
    /// @todo Looks like a building can't be matched with name and housenumber at the same time.
    // Rules const rules = {ExactMatch(wonderlandId, building)};
    Rules const rules = {ExactMatch(wonderlandId, street)};
    TEST(ResultsMatch("фрэор задворенская 8", rules), ());
  }

  {
    Rules const rules = {ExactMatch(wonderlandId, building)};
    TEST(ResultsMatch("задворенская 8", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, NonDrawable_Categories)
{
  base::StringIL const subway = {"railway", "station", "subway"};

  TestPOI noWheelchair({-0.1, -0.1}, {}, {});
  noWheelchair.SetTypes({subway, {"wheelchair", "no"}});

  TestPOI elevator({0, 0}, {}, {});
  elevator.SetTypes({subway, {"highway", "elevator"}});

  TestPOI yesWheelchair({0.1, 0.1}, {}, {});
  yesWheelchair.SetTypes({subway, {"wheelchair", "yes"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(noWheelchair);
    builder.Add(elevator);
    builder.Add(yesWheelchair);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, noWheelchair), ExactMatch(wonderlandId, elevator),
                         ExactMatch(wonderlandId, yesWheelchair)};
    TEST(ResultsMatch("subway", rules), ());
  }
  {
    Rules const rules = {ExactMatch(wonderlandId, yesWheelchair)};
    TEST(ResultsMatch("subway wheelchair", rules), ());
  }
  {
    Rules const rules = {ExactMatch(wonderlandId, elevator)};
    TEST(ResultsMatch("subway lift", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, NonSearchable_Categories)
{
  TestPOI yesPool({0, 0}, {}, {});
  yesPool.SetTypes({{"leisure", "swimming_pool"}});

  TestPOI noPool({0.1, 0.1}, {}, {});
  noPool.SetTypes({{"leisure", "swimming_pool", "private"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(yesPool);
    builder.Add(noPool);
  });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, yesPool)};
    TEST(ResultsMatch("swimming pool", rules), ());
  }
  {
    Rules const rules = {ExactMatch(wonderlandId, yesPool)};
    TEST(ResultsMatch("бассейн", rules, "ru"), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, Numeric_POI_Name)
{
  TestPOI kiosk({0, 0}, "365", "default");
  kiosk.SetTypes({{"shop", "kiosk"}});

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder) { builder.Add(kiosk); });

  SetViewport(m2::RectD(-0.5, -0.5, 0.5, 0.5));

  {
    Rules const rules = {ExactMatch(wonderlandId, kiosk)};
    TEST(ResultsMatch("365", rules), ());
    TEST(ResultsMatch("365 kiosk", rules), ());
    TEST(ResultsMatch("киоск 365", rules, "ru"), ());
  }
}

// https://github.com/organicmaps/organicmaps/issues/1151
UNIT_CLASS_TEST(ProcessorTest, SkipSuggestWithAddress)
{
  std::string const lang = "pl";
  double constexpr eps = 1.0E-3;  // ~111m

  TestStreet street1({{0.99, -eps}, {1.01, -eps}}, "Szubińska", lang);
  TestBuilding building({1, 0}, {}, "1", street1.GetName(lang), lang);
  TestStreet street2({{0.99, eps}, {1.01, eps}}, "ulica 16", lang);

  auto wonderlandId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(street1);
    builder.Add(building);
    builder.Add(street2);
  });

  SearchParams params;
  params.m_viewport = m2::RectD(-0.5, -0.5, 0.5, 0.5);
  params.m_suggestsEnabled = true;
  params.m_inputLocale = lang;

  {
    params.m_query = "Szubiska 1";

    TestSearchRequest request(m_engine, params);
    request.Run();

    auto const & results = request.Results();
    for (auto const & r : results)
      TEST(!r.IsSuggest(), ());

    Rules const rules = {ExactMatch(wonderlandId, building), ExactMatch(wonderlandId, street2)};
    TEST(ResultsMatch(results, rules), ());
  }

  TEST(ResultsMatch("ul. Szubinska 1", {ExactMatch(wonderlandId, building)}), ());
}

// https://github.com/organicmaps/organicmaps/issues/8356
UNIT_CLASS_TEST(ProcessorTest, USAddress_WState_Chicago)
{
  using namespace mercator;
  std::string const lang = "en";

  TestState state(FromLatLon(40.079668, -89.4337212), "Illinois", "IL", lang);
  TestCity city(FromLatLon(41.8755567, -87.6244101), "Chicago", lang, 100 /* rank */);
  TestStreet street({FromLatLon(41.895126, -87.7408904), FromLatLon(41.8966763, -87.6283766)}, "West Chicago Avenue",
                    lang);
  TestBuilding building(FromLatLon(41.8968441, -87.6363603), {}, "310", street.GetName(lang), lang);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(state);
    builder.Add(city);
  });

  auto wonderlandId = BuildCountry("US_Illinois_Chickago", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(street);
    builder.Add(building);
  });

  SetViewport({41.8758005, -87.6189715}, 100);

  {
    Rules const rules = {ExactMatch(wonderlandId, building)};
    TEST(ResultsMatch("310 west chicago avenue chicago", rules), ());
    TEST(ResultsMatch("310 W chicago ave chicago", rules), ());
  }
  {
    /// @todo Still unclear when additional street matching is invoked :)
    Rules const rules = {ExactMatch(wonderlandId, building), ExactMatch(wonderlandId, street)};
    TEST(ResultsMatch("310 west chicago avenue", rules), ());
    TEST(ResultsMatch("310 west chicago avenue chicago IL", rules), ());
  }
}

UNIT_CLASS_TEST(ProcessorTest, USAddress_WState_NY)
{
  using namespace mercator;
  std::string const lang = "en";

  TestState state(FromLatLon(43.0, -75.5), "New York", "NY", lang);
  TestCity city(FromLatLon(40.7128, -74.006), "New York City", lang, 100 /* rank */);
  TestStreet street({FromLatLon(40.7260, -73.9897), FromLatLon(40.6975, -74.0104)}, "Broadway", lang);
  TestBuilding building(FromLatLon(40.7264, -73.9944), {}, "636", street.GetName(lang), lang);

  auto worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(state);
    builder.Add(city);
  });

  auto wonderlandId = BuildCountry("US_New York_New York", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(street);
    builder.Add(building);
  });

  SetViewport({40.7128, -74.006}, 100);

  {
    Rules const rules = {ExactMatch(wonderlandId, building)};
    TEST(ResultsMatch("636 Broadway", rules), ());
  }
  {
    /// @todo Relaxed street "Broadway" also returned from the city-without-state path,
    /// same pattern as Chicago's "310 west chicago avenue" returning both building + street.
    Rules const rules = {ExactMatch(wonderlandId, building), ExactMatch(wonderlandId, street)};
    TEST(ResultsMatch("636 Broadway New York City NY", rules), ());
  }
}

// Place with the city in its own name should be better than any other place with the similar name in this city,
// even when the user is far away.
UNIT_CLASS_TEST(ProcessorTest, CityInName_Rank)
{
  using namespace mercator;

  StringUtf8Multilang cityName;
  cityName.AddString("default", "Algeciras");
  cityName.AddString("fr", "Algésiras");
  TestCity city(FromLatLon(36.131, -5.447), cityName, 100 /* rank */);

  auto const makePOI = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };

  auto const port = makePOI(36.133, -5.430, "Puerto de Algeciras", {"landuse", "industrial"});
  auto const parking = makePOI(36.122, -5.431, "Parking 5 (Puerto de Algeciras)", {"amenity", "parking"});
  auto const marina = makePOI(36.135, -5.440, "Puerto Deportivo Mayorga", {"leisure", "marina"});
  auto const restaurant = makePOI(36.130, -5.446, "Puerto Parrilla", {"amenity", "restaurant"});
  // Matches "of" by the category name: "place of worship".
  auto const church = makePOI(36.128, -5.448, "Caridad", {"amenity", "place_of_worship"});
  auto const station = makePOI(36.126, -5.449, "Estación de Algeciras-Paco de Lucía", {"building", "train_station"});
  auto const otherStation = makePOI(36.128, -5.445, "Estación de Los Barrios", {"building", "train_station"});
  auto const ferry = makePOI(36.129, -5.439, "Estación Marítima de Algeciras", {"amenity", "ferry_terminal"});
  auto const tickets = makePOI(36.130, -5.447, "Tickets Ferry", {"shop", "ticket"});

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const * poi :
         {&port, &parking, &marina, &restaurant, &church, &station, &otherStation, &ferry, &tickets})
      builder.Add(*poi);
  });

  auto const testFirst = [&](std::string const & query, std::string const & locale, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, locale);
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, locale, results));
  };

  auto const getPosition = [&](std::string const & query, std::string const & locale, TestFeature const & feature)
  {
    auto const request = MakeRequest(query, locale);
    auto const & results = request->Results();
    auto const it = std::find_if(results.begin(), results.end(), [&](Result const & r)
    { return ResultsMatch({r}, {ExactMatch(countryId, feature)}); });
    return std::distance(results.begin(), it);
  };

  // Barcelona, Algeciras.
  for (auto const & ll : {ms::LatLon(41.39, 2.17), ms::LatLon(36.13, -5.45)})
  {
    SetViewport(ll, 10000 /* radiusM */);

    // "Ferry" is matched by the type only, so the order is by types like for any category: "Tickets Ferry" can be first.
    TEST_LESS_OR_EQUAL(getPosition("Algeciras ferry ", "en", ferry), 1, (ll));

    testFirst("puerto de Algeciras", "es", port);
    testFirst("puerto algeciras ", "es", port);

    testFirst("estación de Algeciras", "es", station);
    // "Ferry" is matched by the type only, so there is no preference by the city in the name.

    // City should not be a mandatory part of the name.
    testFirst("puerto parrilla algeciras", "es", restaurant);
  }
}

// "of" is a usual word of the query, there is no special processing.
UNIT_CLASS_TEST(ProcessorTest, LinkWord)
{
  using namespace mercator;

  TestSea gulf(FromLatLon(25, -90), "Gulf of Mexico", "en");
  TestPOI golf(FromLatLon(36.5, -5.0), "Golf Club", "en");
  golf.SetTypes({{"leisure", "sports_centre"}});
  TestStreet street({FromLatLon(36.5, -5.0), FromLatLon(36.501, -5.001)}, "Mexico", "en");
  TestPOI university(FromLatLon(36.6, -5.0), "University of Mexico", "en");
  university.SetTypes({{"amenity", "university"}});

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(gulf); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(golf);
    builder.Add(street);
    builder.Add(university);
  });

  SetViewport(ms::LatLon(36.5, -5.0), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, MwmSet::MwmId const & id, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "en");
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(id, expected)}), (query, results));
  };
  testFirst("gulf of mexico", worldId, gulf);
  testFirst("university of mexico", countryId, university);
  testFirst("university mexico", countryId, university);
}

// Streets are usually named after _other_ cities, so the nearest one is better.
UNIT_CLASS_TEST(ProcessorTest, CityInName_Streets)
{
  using namespace mercator;
  std::string const lang = "default";

  TestCity toledo(FromLatLon(39.86, -4.02), "Toledo", lang, 100 /* rank */);
  TestStreet far({FromLatLon(39.86, -4.02), FromLatLon(39.861, -4.021)}, "Calle de Toledo", lang);
  TestStreet near({FromLatLon(41.39, 2.17), FromLatLon(41.391, 2.171)}, "Calle de Toledo", lang);

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder) { builder.Add(toledo); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(toledo);
    builder.Add(far);
    builder.Add(near);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  auto const request = MakeRequest("calle de toledo", "es");
  auto const & results = request->Results();
  TEST_GREATER(results.size(), 1, ());
  TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, near)}), (results));
}

// Match by the name with the city should not replace a better match by another name.
UNIT_CLASS_TEST(ProcessorTest, CityInName_AltName)
{
  using namespace mercator;

  TestCity city(FromLatLon(37.388, -5.995), "Sevilla", "default", 100 /* rank */);
  TestMultilingualPOI station(FromLatLon(37.392, -5.975), "Santa Justa", {{"alt_name", "Sevilla-Santa Justa"}});
  station.SetTypes({{"building", "train_station"}});
  // With a misprint, relative to the query.
  TestPOI other(FromLatLon(37.392, -5.976), "Santa Juste", "default");
  other.SetTypes({{"building", "train_station"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(station);
    builder.Add(other);
  });

  SetViewport(ms::LatLon(37.388, -5.995), 10000 /* radiusM */);
  /// @todo "Santa Juste" is above for the "sevilla santa justa" query (and was before CityInName was introduced),
  /// because its misprint costs less than the words order.
  for (auto const * query : {"santa justa sevilla ", "santa justa sevilla"})
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, station)}), (query, results));
  }
}

// The city is requested only when its name is completely typed.
UNIT_CLASS_TEST(ProcessorTest, CityInName_PartlyTyped)
{
  using namespace mercator;

  TestCity city(FromLatLon(40.417, -3.703), "Madrid", "default", 100 /* rank */);
  TestPOI far(FromLatLon(40.418, -3.704), "Bar Madrid", "default");
  far.SetTypes({{"amenity", "bar"}});
  TestPOI near(FromLatLon(41.395, 2.17), "Bar Madrigal", "default");
  near.SetTypes({{"amenity", "bar"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(far);
    builder.Add(near);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, results));
  };
  testFirst("bar madr", near);
  testFirst("bar madri", near);
  testFirst("bar madrid", far);
  testFirst("bar madrid ", far);
}

// Near place with the same name is better than the one in the requested city.
UNIT_CLASS_TEST(ProcessorTest, CityInName_NearIsBetter)
{
  using namespace mercator;
  std::string const lang = "default";

  TestCity napoli(FromLatLon(40.852, 14.268), "Napoli", lang, 100 /* rank */);
  TestVillage village(FromLatLon(40.95, 14.4), "Fontanelle", lang, 5 /* rank */);

  auto const makePizzeria = [&](double lat, double lon, std::string const & name)
  {
    TestPOI poi(FromLatLon(lat, lon), name, lang);
    poi.SetTypes({{"amenity", "restaurant"}});
    return poi;
  };
  auto const farCity1 = makePizzeria(40.852, 14.268, "Pizzeria Napoli");
  auto const farCity2 = makePizzeria(40.853, 14.269, "Pizzeria Napoli");
  auto const farVillage = makePizzeria(40.95, 14.4, "Pizzeria Fontanelle");
  auto const nearCity = makePizzeria(41.45, 2.2, "Pizzeria Napoli");
  auto const nearVillage = makePizzeria(41.45, 2.21, "Pizzeria Fontanelle");
  auto const farTrattoria = makePizzeria(40.854, 14.27, "Trattoria Napoli");
  auto const nearMisprint = makePizzeria(41.45, 2.22, "Trattorio Napoli");

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(napoli); });
  auto const italyId = BuildCountry("Italy", [&](TestMwmBuilder & builder)
  {
    builder.Add(napoli);
    builder.Add(village);
    builder.Add(farCity1);
    builder.Add(farCity2);
    builder.Add(farVillage);
    builder.Add(farTrattoria);
  });
  auto const spainId = BuildCountry("Spain", [&](TestMwmBuilder & builder)
  {
    builder.Add(nearCity);
    builder.Add(nearVillage);
    builder.Add(nearMisprint);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, TestFeature const & expected, bool isNear = true)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(isNear ? spainId : italyId, expected)}), (query, results));
  };
  testFirst("pizzeria napoli", nearCity);
  testFirst("pizzeria napoli ", nearCity);
  testFirst("napoli pizzeria ", nearCity);
  testFirst("pizzeria fontanelle ", nearVillage);

  // Misprints and not finished words.
  testFirst("pizeria napoli", nearCity);
  testFirst("pizeria napoli ", nearCity);
  testFirst("napoli pizeria ", nearCity);
  testFirst("napoli pizzer", nearCity);

  // But the exact match in the city is better than the near one with a misprint.
  testFirst("trattoria napoli ", farTrattoria, false /* isNear */);
}

// Near place is better than the same far one, when it has additional words after the requested ones.
UNIT_CLASS_TEST(ProcessorTest, CityInName_NearWithSuffix)
{
  using namespace mercator;

  TestCity napoli(FromLatLon(40.852, 14.268), "Napoli", "default", 100 /* rank */);
  TestCity algeciras(FromLatLon(36.13, -5.45), "Algeciras", "default", 80 /* rank */);

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  auto const far1 = makePlace(40.852, 14.268, "Pizzeria Napoli", {"amenity", "restaurant"});
  auto const far2 = makePlace(40.853, 14.269, "Pizzeria Napoli Centro", {"amenity", "restaurant"});
  auto const farPort = makePlace(36.128, -5.44, "Puerto de Algeciras", {"landuse", "industrial"});
  auto const farTrattoria = makePlace(40.854, 14.27, "Trattoria Napoli", {"amenity", "restaurant"});
  auto const nearSuffix = makePlace(41.40, 2.16, "Pizzeria Napoli Gràcia", {"amenity", "restaurant"});
  auto const nearPrefix = makePlace(36.9, -5.44, "Bar Puerto de Algeciras", {"amenity", "bar"});
  auto const nearExact = makePlace(41.45, 2.22, "Trattoria Napoli", {"amenity", "restaurant"});
  auto const nearLonger = makePlace(41.40, 2.18, "Trattoria Napoli Gràcia", {"amenity", "restaurant"});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(napoli);
    builder.Add(algeciras);
  });
  auto const farId = BuildCountry("Far", [&](TestMwmBuilder & builder)
  {
    builder.Add(napoli);
    builder.Add(algeciras);
    builder.Add(far1);
    builder.Add(far2);
    builder.Add(farPort);
    builder.Add(farTrattoria);
  });
  auto const nearId = BuildCountry("Near", [&](TestMwmBuilder & builder)
  {
    builder.Add(nearSuffix);
    builder.Add(nearPrefix);
    builder.Add(nearExact);
    builder.Add(nearLonger);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, MwmSet::MwmId const & id, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(id, expected)}), (query, results));
  };

  for (auto const * query : {"pizzeria napoli", "pizzeria napoli ", "napoli pizzeria "})
    testFirst(query, nearId, nearSuffix);
  testFirst("trattoria napoli ", nearId, nearExact);

  // Words before the requested ones mean another object. The bar is in 31 km, and the port is in 55 km from here.
  SetViewport(ms::LatLon(36.62, -5.44), 10000 /* radiusM */);
  testFirst("puerto de algeciras ", farId, farPort);
}

// The place, that has all the requested words in its name, is better than the ones matched by the category only.
// The real airport is better than the hotel with its name.
UNIT_CLASS_TEST(ProcessorTest, CityInName_Category)
{
  using namespace mercator;

  TestCity city(FromLatLon(41.3828, 2.1771), "Barcelona", "default", 100 /* rank */);

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  // The requested words are not in all the names.
  TestMultilingualPOI mainStation(FromLatLon(41.379, 2.13996), "Estació de Barcelona Sants",
                                  {{"en", "Barcelona Sants railway station"}});
  mainStation.SetTypes({{"building", "train_station"}});
  auto const station1 = makePlace(41.3876, 2.16929, "Barcelona-Plaça de Catalunya", {"railway", "station"});
  auto const station2 = makePlace(41.3925, 2.16538, "Barcelona-Passeig de Gràcia", {"railway", "station"});
  TestMultilingualPOI airport(FromLatLon(41.2969, 2.08269), "Aeroport Josep Tarradellas Barcelona-El Prat",
                              {{"es", "Aeropuerto Barcelona-El Prat Josep Tarradellas"}});
  airport.SetTypes({{"aeroway", "aerodrome"}});
  auto const airportHotel = makePlace(41.3126, 2.06849, "Barcelona Aeropuerto", {"tourism", "hotel"});
  auto const hotel = makePlace(41.39, 2.16, "Hotel Barcelona", {"tourism", "hotel"});
  auto const hotelLonger = makePlace(41.383, 2.177, "Hotel Barcelona Centro", {"tourism", "hotel"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(mainStation);
    builder.Add(airport);
    for (auto const * poi : {&station1, &station2, &airportHotel, &hotel, &hotelLonger})
      builder.Add(*poi);
  });

  auto const testFirst = [&](std::string const & query, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, results));
  };

  // Barcelona, Madrid, Algeciras.
  for (auto const & ll : {ms::LatLon(41.39, 2.17), ms::LatLon(40.42, -3.70), ms::LatLon(36.13, -5.45)})
  {
    SetViewport(ll, 10000 /* radiusM */);
    testFirst("barcelona station ", mainStation);
    testFirst("aeropuerto de barcelona ", airport);
    testFirst("aeropuerto barcelona", airport);
    testFirst("hotel barcelona ", hotel);
  }
}

// Places matched by the type only, and other types with the requested words in the name (bus stop), have no preference by
// the city in the name. So real hospitals are not worse than they are without this preference.
UNIT_CLASS_TEST(ProcessorTest, CityInName_CategoryByAddress)
{
  using namespace mercator;

  // Big enough to have all places inside.
  TestCity city(FromLatLon(36.7423, -5.1671), "Ronda", "default", 150 /* rank */);

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  // 3 and 7 km from the center.
  auto const hospital = makePlace(36.7690, -5.1610, "Hospital de La Serranía", {"amenity", "hospital"});
  auto const hospitalFar = makePlace(36.8050, -5.1610, "Hospital Santa Bárbara", {"amenity", "hospital"});
  auto const clinic1 = makePlace(36.7380, -5.1660, "Centro de Salud Ronda Sur", {"amenity", "clinic"});
  auto const clinic2 = makePlace(36.7480, -5.1620, "Centro de Salud Ronda Norte", {"amenity", "clinic"});
  auto const stop = makePlace(36.7688, -5.1612, "Hospital de la Serranía de Ronda", {"highway", "bus_stop"});
  auto const hotel = makePlace(36.7424, -5.1670, "Hotel Don Miguel", {"tourism", "hotel"});
  auto const hotelCity = makePlace(36.7520, -5.1650, "Hotel Reina de Ronda", {"tourism", "hotel"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const * poi : {&hospital, &hospitalFar, &clinic1, &clinic2, &stop, &hotel, &hotelCity})
      builder.Add(*poi);
  });

  auto const getResults = [&](std::string const & query, std::string const & locale)
  {
    auto const request = MakeRequest(query, locale);
    return request->Results();
  };
  auto const getPosition = [&](std::vector<Result> const & results, TestFeature const & feature)
  {
    for (size_t i = 0; i < results.size(); ++i)
      if (ResultsMatch({results[i]}, {ExactMatch(countryId, feature)}))
        return i;
    return results.size();
  };

  struct Position
  {
    ms::LatLon m_ll;
    // Positions of the nearest hospital, the next one is after it.
    size_t m_es, m_en, m_fr;
  };
  // Ronda, Sevilla, Barcelona.
  for (auto const & [ll, es, en, fr] :
       {Position{{36.74, -5.166}, 1, 0, 3}, Position{{37.39, -5.99}, 0, 0, 2}, Position{{41.39, 2.17}, 0, 0, 0}})
  {
    SetViewport(ll, 10000 /* radiusM */);

    auto const check = [&](std::string const & query, std::string const & locale, size_t expected)
    {
      auto const results = getResults(query, locale);
      TEST_LESS_OR_EQUAL(getPosition(results, hospital), expected, (query, ll, results));
      TEST_LESS_OR_EQUAL(getPosition(results, hospitalFar), expected + 1, (query, ll, results));
    };
    check("hospital ronda ", "es", es);
    check("hospital de ronda ", "es", es);
    check("ronda hospital ", "en", en);
    check("hôpital ronda ", "fr", fr);
    check("hôpital de ronda ", "fr", fr);

    // All the requested words in the name are better.
    auto const results = getResults("hotel ronda ", "es");
    TEST_EQUAL(getPosition(results, hotelCity), 0, (ll, results));
    TEST_EQUAL(getPosition(results, hotel), 1, (ll, results));
  }
}

// "Puerto" is not translated to "port", so a not finished word doesn't match "Portal".
UNIT_CLASS_TEST(ProcessorTest, Puerto_NoOtherWords)
{
  using namespace mercator;

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  // Places with "Port" are nearer.
  auto const portal = makePlace(41.390, 2.171, "Restaurante El Portal", {"amenity", "restaurant"});
  auto const portOnly = makePlace(41.391, 2.171, "Restaurante Port", {"amenity", "restaurant"});
  auto const puerto = makePlace(41.420, 2.171, "Restaurante El Puerto", {"amenity", "restaurant"});
  auto const puertoFish = makePlace(41.430, 2.171, "El Puerto", {"amenity", "restaurant"});
  TestStreet const portStreet({FromLatLon(41.391, 2.170), FromLatLon(41.391, 2.172)}, "Calle Port", "default");
  TestStreet const portalStreet({FromLatLon(41.392, 2.170), FromLatLon(41.392, 2.172)}, "Calle Portal", "default");
  TestStreet const puertoStreet({FromLatLon(41.425, 2.170), FromLatLon(41.425, 2.172)}, "Calle Puerto", "default");
  TestVillage hamlet(FromLatLon(37.0, -5.0), "El Puerto", "default", 5 /* rank */);

  BuildWorld([&](TestMwmBuilder & /* builder */) {});
  // In one country, because results from the user's country can be shown before the others are ready.
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    for (auto const * poi : {&portal, &portOnly, &puerto, &puertoFish})
      builder.Add(*poi);
    for (auto const * street : {&portStreet, &portalStreet, &puertoStreet})
      builder.Add(*street);
    builder.Add(hamlet);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);

  // Not finished word and finished one.
  for (std::string const suffix : {"", " "})
  {
    auto const testFirst = [&](std::string const & query, TestFeature const & expected)
    {
      auto const request = MakeRequest(query + suffix, "es");
      auto const & results = request->Results();
      TEST(!results.empty(), (query, suffix));
      TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, suffix, results));
    };
    testFirst("restaurante puerto", puerto);
    testFirst("calle puerto", puertoStreet);

    // Far hamlet with exactly the same name is not lifted above the near place.
    auto const request = MakeRequest("el puerto" + suffix, "es");
    auto const & results = request->Results();
    auto const getPosition = [&](TestFeature const & feature)
    {
      auto const it = std::find_if(results.begin(), results.end(), [&](Result const & r)
      { return ResultsMatch({r}, {ExactMatch(countryId, feature)}); });
      return std::distance(results.begin(), it);
    };
    TEST_LESS(getPosition(puertoFish), getPosition(hamlet), (suffix, results));
  }
}

// And "port" is not translated to "puerto".
UNIT_CLASS_TEST(ProcessorTest, Port_NoPuerto)
{
  using namespace mercator;

  // Places with "Puerto" are nearer.
  TestStreet const puertoStreet({FromLatLon(36.131, -5.451), FromLatLon(36.131, -5.449)}, "Calle Puerto Real", "default");
  TestStreet const portugalStreet({FromLatLon(36.180, -5.451), FromLatLon(36.180, -5.449)}, "Calle Portugal", "default");
  TestPOI puertoBar(FromLatLon(36.132, -5.450), "Bar El Puerto", "default");
  puertoBar.SetTypes({{"amenity", "bar"}});
  TestPOI portBar(FromLatLon(36.500, -5.450), "Port Side", "default");
  portBar.SetTypes({{"amenity", "bar"}});

  BuildWorld([&](TestMwmBuilder & /* builder */) {});
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(puertoStreet);
    builder.Add(portugalStreet);
    builder.Add(puertoBar);
    builder.Add(portBar);
  });

  SetViewport(ms::LatLon(36.13, -5.45), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, results));
  };
  testFirst("calle port", portugalStreet);
  testFirst("bar port ", portBar);
}

// All the requested words should be in the name of the feature or in the city.
UNIT_CLASS_TEST(ProcessorTest, CityInName_StreetInQuery)
{
  using namespace mercator;

  TestCity city(FromLatLon(40.4168, -3.7035), "Madrid", "default", 200 /* rank */);
  TestStreet const street({FromLatLon(40.4200, -3.7060), FromLatLon(40.4200, -3.7000)}, "Gran Vía", "default");
  TestPOI onStreet(FromLatLon(40.4201, -3.7030), "Hotel Regente", "default");
  onStreet.SetTypes({{"tourism", "hotel"}});
  // A bit farther and without the street in the name.
  TestPOI cityHotel(FromLatLon(40.4202, -3.7058), "Hotel Montera Madrid", "default");
  cityHotel.SetTypes({{"tourism", "hotel"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(street);
    builder.Add(onStreet);
    builder.Add(cityHotel);
  });

  SetViewport(ms::LatLon(36.13, -5.45), 10000 /* radiusM */);
  auto const request = MakeRequest("hotel gran via madrid ", "es");
  auto const & results = request->Results();
  TEST_GREATER(results.size(), 1, ());
  TEST(std::none_of(results.begin(), results.end(), [](Result const & r) { return r.GetRankingInfo().m_cityInName; }),
       (results));
  TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, onStreet)}), (results));
}

// Places of another type with the requested category in the name should not be above the real ones.
UNIT_CLASS_TEST(ProcessorTest, CityInName_OtherCategory)
{
  using namespace mercator;

  TestCity barcelona(FromLatLon(41.3828, 2.1771), "Barcelona", "default", 100 /* rank */);
  // Big enough to have the airport inside.
  TestCity madrid(FromLatLon(40.4168, -3.7035), "Madrid", "default", 200 /* rank */);

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  auto const parking = makePlace(41.3830, 2.1772, "Hotel Barcelona", {"amenity", "parking"});
  auto const parkingLonger = makePlace(41.3831, 2.1772, "Hotel Icària Barcelona", {"amenity", "parking"});
  auto const hotel = makePlace(41.3916, 2.1593, "Hotel Barcelona Center", {"tourism", "hotel"});
  auto const hotelFar = makePlace(41.4125, 2.2092, "Hotel Barcelona Condal", {"tourism", "hotel"});

  auto const airport = makePlace(40.495, -3.5619, "Aeropuerto Adolfo Suárez Madrid-Barajas", {"aeroway", "aerodrome"});
  auto const airportHotel = makePlace(40.4457, -3.5435, "Madrid Aeropuerto", {"tourism", "hotel"});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(barcelona);
    builder.Add(madrid);
  });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(barcelona);
    builder.Add(madrid);
    for (auto const * poi : {&parking, &parkingLonger, &hotel, &hotelFar, &airport, &airportHotel})
      builder.Add(*poi);
  });

  auto const testFirst = [&](std::string const & query, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, expected)}), (query, results));
  };

  auto const testPosition = [&](std::string const & query, TestFeature const & expected, size_t position)
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    auto const it = std::find_if(results.begin(), results.end(), [&](Result const & r)
    { return ResultsMatch({r}, {ExactMatch(countryId, expected)}); });
    TEST_LESS_OR_EQUAL(static_cast<size_t>(std::distance(results.begin(), it)), position, (query, results));
  };

  // Barcelona, Madrid, Algeciras.
  for (auto const & ll : {ms::LatLon(41.39, 2.17), ms::LatLon(40.42, -3.70), ms::LatLon(36.13, -5.45)})
  {
    SetViewport(ll, 10000 /* radiusM */);
    testFirst("hotel barcelona ", hotel);
    testFirst("barcelona hotel ", hotel);
    testFirst("aeropuerto madrid ", airport);
    testFirst("aeropuerto de madrid ", airport);
    // Hotel with exactly the typed name can be first.
    testPosition("madrid aeropuerto", airport, 1);
  }
}

// Near place with additional words should be of the same kind as the far one.
UNIT_CLASS_TEST(ProcessorTest, CityInName_NearOtherKind)
{
  using namespace mercator;

  TestCity city(FromLatLon(41.3828, 2.1771), "Barcelona", "default", 100 /* rank */);
  TestPOI port(FromLatLon(41.3605, 2.1715), "Puerto de Barcelona", "default");
  port.SetTypes({{"landuse", "industrial"}});
  TestPOI stop(FromLatLon(40.42, -3.57), "Puerto de Barcelona - Mar Mediterráneo", "default");
  stop.SetTypes({{"highway", "bus_stop"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  // In one country, because results from the user's country can be shown before the others are ready.
  auto const countryId = BuildCountry("Spain", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(port);
    builder.Add(stop);
  });

  SetViewport(ms::LatLon(40.42, -3.70), 10000 /* radiusM */);
  for (auto const * query : {"puerto barcelona ", "puerto de barcelona"})
  {
    auto const request = MakeRequest(query, "es");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, port)}), (query, results));
  }
}

// Near place, that has only a part of the query in its name, is not better than the one in the requested city.
UNIT_CLASS_TEST(ProcessorTest, CityInName_NearCategory)
{
  using namespace mercator;

  TestCity city(FromLatLon(37.388, -5.995), "Sevilla", "en", 100 /* rank */);
  TestPOI station(FromLatLon(37.392, -5.975), "Sevilla Station", "en");
  station.SetTypes({{"building", "train_station"}});
  TestPOI metro(FromLatLon(40.418, -3.699), "Sevilla", "en");
  metro.SetTypes({{"railway", "station", "subway"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(station);
    builder.Add(metro);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  for (auto const * query : {"sevilla station", "sevilla station "})
  {
    auto const request = MakeRequest(query, "en");
    auto const & results = request->Results();
    TEST_GREATER(results.size(), 1, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, station)}), (query, results));
  }
}

// Far city should not be above the near place, when only a part of its name is typed.
UNIT_CLASS_TEST(ProcessorTest, CityName_PartlyTyped)
{
  using namespace mercator;

  TestCity malaga(FromLatLon(36.72, -4.42), "Málaga", "es", 100 /* rank */);
  TestCity maldonado(FromLatLon(-12.59, -69.19), "Puerto Maldonado", "es", 80 /* rank */);
  TestCity menteith(FromLatLon(56.18, -4.28), "Port of Malteith", "es", 20 /* rank */);
  TestCity barrios(FromLatLon(15.73, -88.6), "Puerto Barrios", "es", 80 /* rank */);
  // Not near, but on the same side of the ocean.
  TestVillage bajo(FromLatLon(36.9, -5.9), "Puerto Bajo", "es", 10 /* rank */);
  TestPOI port(FromLatLon(36.713, -4.413), "Puerto de Málaga", "es");
  port.SetTypes({{"landuse", "industrial"}});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(malaga);
    builder.Add(maldonado);
    builder.Add(menteith);
    builder.Add(barrios);
  });
  auto const spainId = BuildCountry("Spain", [&](TestMwmBuilder & builder)
  {
    builder.Add(malaga);
    builder.Add(port);
    builder.Add(bajo);
  });

  SetViewport(ms::LatLon(36.72, -4.42), 10000 /* radiusM */);
  for (std::string const prefix : {"puerto ", "puerto de "})
  {
    for (std::string const name : {"mal", "mala", "malag", "malaga", "malaga "})
    {
      auto const request = MakeRequest(prefix + name, "es");
      auto const & results = request->Results();
      // Skip suggests.
      auto const it = std::find_if(results.begin(), results.end(), [](Result const & r) { return !r.IsSuggest(); });
      TEST(it != results.end(), (prefix, name));
      TEST(ResultsMatch({*it}, {ExactMatch(spainId, port)}), (prefix, name, results));
    }
  }

  auto const request = MakeRequest("puerto ba", "es");
  auto const & results = request->Results();
  auto const it = std::find_if(results.begin(), results.end(), [](Result const & r) { return !r.IsSuggest(); });
  TEST(it != results.end(), ());
  TEST(ResultsMatch({*it}, {ExactMatch(spainId, bajo)}), (results));
}

// Name with several "of" should be a full match for the same query.
UNIT_CLASS_TEST(ProcessorTest, LinkWord_Several)
{
  using namespace mercator;

  auto const makeChurch = [](double lat, double lon, std::string const & name)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "en");
    poi.SetTypes({{"amenity", "place_of_worship"}});
    return poi;
  };
  auto const exact = makeChurch(36.51, -5.0, "Church of Our Lady of Lourdes");
  auto const other = makeChurch(36.53, -5.0, "Church Our Lady of Lourdes");

  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(exact);
    builder.Add(other);
  });

  SetViewport(ms::LatLon(36.5, -5.0), 10000 /* radiusM */);
  for (auto const * query : {"church of our lady of lourdes", "church of our lady of lourdes "})
  {
    auto const request = MakeRequest(query, "en");
    auto const & results = request->Results();
    TEST_EQUAL(results.size(), 2, (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, exact)}), (query, results));
  }
}

// City in the name should not hide other results on the map.
UNIT_CLASS_TEST(ProcessorTest, CityInName_Viewport)
{
  using namespace mercator;

  TestCity city(FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  TestPOI port(FromLatLon(36.133, -5.430), "Puerto Norte Algeciras", "default");
  port.SetTypes({{"landuse", "industrial"}});
  // Two misprints for three words.
  TestPOI other(FromLatLon(36.137, -5.440), "Puerta Norte Algeciraz", "default");
  other.SetTypes({{"landuse", "industrial"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(port);
    builder.Add(other);
  });

  SetViewport(ms::LatLon(36.131, -5.447), 5000 /* radiusM */);
  Rules const rules = {ExactMatch(countryId, port), ExactMatch(countryId, other)};
  TEST(ResultsMatch("puerto norte algeciras ", rules, "es", Mode::Viewport), ());
}

// Place with the village in its name is better than others in this village.
UNIT_CLASS_TEST(ProcessorTest, CityInName_Village)
{
  using namespace mercator;

  TestVillage village(FromLatLon(40.95, 14.4), "Fontanelle", "default", 5 /* rank */);
  TestPOI port(FromLatLon(40.955, 14.405), "Puerto de Fontanelle", "default");
  port.SetTypes({{"landuse", "industrial"}});
  TestPOI restaurant(FromLatLon(40.95, 14.4), "Puerto Chico", "default");
  restaurant.SetTypes({{"amenity", "restaurant"}});

  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(village);
    builder.Add(port);
    builder.Add(restaurant);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  auto const request = MakeRequest("puerto de fontanelle ", "es");
  auto const & results = request->Results();
  TEST_GREATER(results.size(), 1, ());
  TEST(ResultsMatch({results[0]}, {ExactMatch(countryId, port)}), (results));
}

// "of" is a part of the city's name.
UNIT_CLASS_TEST(ProcessorTest, LinkWord_City)
{
  using namespace mercator;

  TestCity city(FromLatLon(10.65, -61.52), "Port of Spain", "en", 100 /* rank */);
  TestCity london(FromLatLon(51.5074, -0.1277), "London", "en", 200 /* rank */);
  TestCity cityOfLondon(FromLatLon(51.5156, -0.092), "City of London", "en", 50 /* rank */);
  // Far from the user too, but much closer.
  TestCity spada(FromLatLon(42.9, 0.5), "Port Spada", "en", 50 /* rank */);
  TestCountry spain(FromLatLon(40, -4), "Spain", "en");
  // Has all the words, except "of".
  TestPOI port(FromLatLon(41.35, 2.16), "Port Spain", "en");
  port.SetTypes({{"leisure", "marina"}});
  // "Port" is not a translation of "Puerto".
  TestCity puertoReal(FromLatLon(36.53, -6.19), "Puerto Real", "en", 50 /* rank */);
  TestPOI portReal(FromLatLon(41.36, 2.16), "Port Real", "en");
  portReal.SetTypes({{"leisure", "marina"}});
  // The same names, but the monument is near.
  TestCity puertoCruz(FromLatLon(10.21, -64.63), "Puerto Cruz", "en", 50 /* rank */);
  TestPOI monument(FromLatLon(41.38, 2.18), "Puerto Cruz", "en");
  monument.SetTypes({{"historic", "monument"}});
  TestPOI shop(FromLatLon(41.40, 2.18), "Cruz", "en");
  shop.SetTypes({{"shop", "butcher"}});

  auto const worldId = BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(puertoReal);
    builder.Add(puertoCruz);
    builder.Add(london);
    builder.Add(cityOfLondon);
    builder.Add(spada);
    builder.Add(spain);
  });
  RegisterCountry("Spain", RectByCenterXYAndSizeInMeters(FromLatLon(40, -4), 1.0E6));
  auto const spainId = BuildCountry("Spain", [&](TestMwmBuilder & builder)
  {
    builder.Add(port);
    builder.Add(portReal);
    builder.Add(monument);
    builder.Add(shop);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);

  auto const testFirst = [&](std::string const & query, TestFeature const & expected)
  {
    auto const request = MakeRequest(query, "en");
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(worldId, expected)}), (query, results));
  };
  testFirst("port of sp", city);
  testFirst("port of spain", city);
  testFirst("port of spain ", city);
  testFirst("puerto real", puertoReal);
  testFirst("puerto real ", puertoReal);
  testFirst("city of lo", cityOfLondon);
  testFirst("city of lon", cityOfLondon);
  testFirst("city of lond", cityOfLondon);
  testFirst("city of london ", cityOfLondon);

  for (auto const * query : {"puerto cru", "puerto cruz", "puerto cruz "})
  {
    auto const request = MakeRequest(query, "en");
    auto const & results = request->Results();
    TEST(!results.empty(), (query));
    TEST(ResultsMatch({results[0]}, {ExactMatch(spainId, monument)}), (query, results));
  }

  // Without near places, half-typed city is better than the closer one with other words.
  SetViewport(ms::LatLon(48.0, 2.0), 10000 /* radiusM */);
  testFirst("port of spa", city);
  testFirst("city of lond", cityOfLondon);
}

// Stops and taxi ranks called after a hospital are not better than hospitals for the "hospital algeciras" query.
UNIT_CLASS_TEST(ProcessorTest, CategoryInTown_Stops)
{
  using namespace mercator;

  TestCity city(FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  // Has no hospitals. The one of the namesake is on the other side of the ocean.
  TestCity valencia(FromLatLon(39.47, -0.376), "Valencia", "default", 100 /* rank */);
  TestCity valenciaFar(FromLatLon(10.17, -68.0), "Valencia", "default", 100 /* rank */);

  auto const makePlace = [](double lat, double lon, std::string const & name, base::StringIL type)
  {
    TestPOI poi(FromLatLon(lat, lon), name, "default");
    poi.SetTypes({type});
    return poi;
  };
  auto const hospital = makePlace(36.1109, -5.4437, "Hospital Universitario Punta de Europa", {"amenity", "hospital"});
  auto const hospitalFar = makePlace(36.1854, -5.4309, "Quirónsalud Campo de Gibraltar", {"amenity", "hospital"});
  auto const stop1 = makePlace(36.1310, -5.4471, "Hospital - Consultas Externas", {"highway", "bus_stop"});
  auto const stop2 = makePlace(36.1312, -5.4471, "Hospital - Urgencias", {"highway", "bus_stop"});
  auto const stop3 = makePlace(36.1313, -5.4471, "Hospital", {"highway", "bus_stop"});
  auto const stop4 = makePlace(36.1314, -5.4471, "Hospital de Algeciras", {"highway", "bus_stop"});
  auto const tram = makePlace(36.1315, -5.4471, "Hospital Norte", {"railway", "tram_stop"});
  auto const taxi = makePlace(36.1316, -5.4471, "Hospital Quirón", {"amenity", "taxi"});
  auto const metro = makePlace(36.1500, -5.4600, "Hospital", {"railway", "station", "subway"});

  auto const stopValencia = makePlace(39.47, -0.377, "Hospital Clínic", {"highway", "bus_stop"});
  auto const hospitalValenciaFar = makePlace(10.17, -68.01, "Ángel Larralde", {"amenity", "hospital"});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(valencia);
    builder.Add(valenciaFar);
  });
  auto const countryId = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(valencia);
    builder.Add(valenciaFar);
    for (auto const * poi : {&hospital, &hospitalFar, &stop1, &stop2, &stop3, &stop4, &tram, &taxi, &metro,
                             &stopValencia, &hospitalValenciaFar})
    {
      builder.Add(*poi);
    }
  });

  std::vector<Result> results;
  auto const search = [&](std::string const & query)
  {
    auto const request = MakeRequest(query, "es");
    results = request->Results();
    base::EraseIf(results, [](Result const & r) { return r.IsSuggest(); });
  };
  auto const getPosition = [&](TestFeature const & feature)
  {
    auto const it = std::find_if(results.begin(), results.end(),
                                 [&](Result const & r) { return ResultsMatch({r}, {ExactMatch(countryId, feature)}); });
    TEST(it != results.end(), (feature, results));
    return std::distance(results.begin(), it);
  };

  // Algeciras, Barcelona.
  for (auto const & ll : {ms::LatLon(36.13, -5.45), ms::LatLon(41.39, 2.17)})
  {
    SetViewport(ll, 10000 /* radiusM */);

    for (auto const * query :
         {"hospital algeciras", "hospital algeciras ", "hospital de algeciras ", "algeciras hospital "})
    {
      search(query);
      auto const last = std::max(getPosition(hospital), getPosition(hospitalFar));
      for (auto const * poi : {&stop1, &stop2, &stop3, &stop4, &tram, &taxi})
        TEST_LESS(last, getPosition(*poi), (query, ll, results));
      // Not a stop, so keeps its place.
      TEST_LESS(getPosition(metro), getPosition(hospital), (query, ll, results));
    }

    // All words of the name are typed.
    search("hospital urgencias algeciras ");
    TEST_EQUAL(getPosition(stop2), 0, (ll, results));
    search("hospital consultas externas algeciras ");
    TEST_EQUAL(getPosition(stop1), 0, (ll, results));

    // No hospitals near the stop.
    search("hospital valencia ");
    TEST_LESS(getPosition(stopValencia), getPosition(hospitalValenciaFar), (ll, results));
  }
}

// The rules of moving stops for the "category + city" queries.
class StopsTest : public ProcessorTest
{
public:
  static TestPOI MakePlace(ms::LatLon const & ll, std::string const & name, base::StringIL type)
  {
    TestPOI poi(mercator::FromLatLon(ll), name, "default");
    poi.SetTypes({type});
    return poi;
  }

  // Results without suggests.
  std::vector<Result> Search(std::string const & query, std::string const & locale)
  {
    auto const request = MakeRequest(query, locale);
    auto results = request->Results();
    base::EraseIf(results, [](Result const & r) { return r.IsSuggest(); });
    return results;
  }

  static size_t GetPosition(std::vector<Result> const & results, std::string const & name)
  {
    auto const it =
        std::find_if(results.begin(), results.end(), [&](Result const & r) { return r.GetString() == name; });
    return static_cast<size_t>(std::distance(results.begin(), it));
  }

  // Names in the order of results.
  static void TestOrder(std::vector<Result> const & results, std::vector<std::string> const & names,
                        std::string const & query)
  {
    for (size_t i = 0; i < names.size(); ++i)
    {
      TEST_LESS(GetPosition(results, names[i]), results.size(), (query, names[i], results));
      if (i > 0)
        TEST_LESS(GetPosition(results, names[i - 1]), GetPosition(results, names[i]), (query, names[i], results));
    }
  }
};

UNIT_CLASS_TEST(StopsTest, NameErrorsAndRegion)
{
  TestCity algeciras(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  TestCity nice(mercator::FromLatLon(43.7, 7.266), "Nice", "default", 100 /* rank */);
  TestCountry spain(mercator::FromLatLon(40.0, -4.0), "España", "default");
  auto const hospital = MakePlace({36.1109, -5.4437}, "Hospital Punta de Europa", {"amenity", "hospital"});
  auto const stop = MakePlace({36.1310, -5.4471}, "Hospital - Consultas", {"highway", "bus_stop"});
  auto const hospitalNice = MakePlace({43.72, 7.28}, "Hôpital Pasteur", {"amenity", "hospital"});
  auto const stopNice = MakePlace({43.701, 7.267}, "Hospital Pasteur", {"highway", "bus_stop"});

  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(algeciras);
    builder.Add(nice);
    builder.Add(spain);
  });
  RegisterCountry("España", mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(40.0, -4.0), 8.0E5));
  BuildCountry("España", [&](TestMwmBuilder & builder)
  {
    builder.Add(algeciras);
    builder.Add(hospital);
    builder.Add(stop);
  });
  BuildCountry("France", [&](TestMwmBuilder & builder)
  {
    builder.Add(nice);
    builder.Add(hospitalNice);
    builder.Add(stopNice);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  for (auto const * query : {"hospital nice ", "nice hospital "})
    TestOrder(Search(query, "en"), {"Hôpital Pasteur", "Hospital Pasteur"}, query);
  for (auto const * query : {"hospital algeciras españa ", "hospital algeciraz ", "hospital algec"})
    TestOrder(Search(query, "es"), {"Hospital Punta de Europa", "Hospital - Consultas"}, query);
}

UNIT_CLASS_TEST(StopsTest, Exceptions)
{
  TestCity algeciras(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  std::vector<TestPOI> const places = {
      MakePlace({36.1109, -5.4437}, "Clínica Sur", {"amenity", "hospital"}),
      MakePlace({36.1110, -5.4437}, "Consultas Externas del Hospital", {"amenity", "hospital"}),
      MakePlace({36.1310, -5.4471}, "Medical Center", {"highway", "bus_stop"}),
      MakePlace({36.1311, -5.4471}, "Medical Center Norte", {"highway", "bus_stop"}),
      MakePlace({36.1312, -5.4471}, "Hospital - Consultas Externas", {"highway", "bus_stop"}),
      MakePlace({36.1313, -5.4471}, "Taxi", {"highway", "bus_stop"}),
      MakePlace({36.1410, -5.4471}, "Radio Algeciras", {"amenity", "taxi"}),
      MakePlace({36.1314, -5.4471}, "Parada", {"amenity", "taxi"}),
      MakePlace({36.1411, -5.4471}, "Venus", {"highway", "bus_stop"}),
      MakePlace({36.1420, -5.4520}, "San Bernardo", {"amenity", "bus_station"}),
      MakePlace({36.1315, -5.4472}, "Estación de Autobuses", {"highway", "bus_stop"}),
      MakePlace({36.1316, -5.4472}, "Bus Station", {"highway", "bus_stop"}),
  };

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(algeciras); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(algeciras);
    for (auto const & p : places)
      builder.Add(p);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  auto const test = [&](std::string const & query, std::string const & locale, std::vector<std::string> const & names)
  { TestOrder(Search(query, locale), names, query); };

  // Stops are requested.
  test("taxi algeciras ", "es", {"Taxi", "Radio Algeciras"});
  test("parada algeciras ", "es", {"Parada", "Venus"});
  // The whole name of the stop is typed, although all its words are from the category "medical center".
  for (auto const * query : {"medical center algeciras ", "algeciras medical center ", "medical center algec"})
    test(query, "en", {"Medical Center", "Clínica Sur", "Medical Center Norte"});
  test("hospital consultas externas algeciras ", "es",
       {"Hospital - Consultas Externas", "Consultas Externas del Hospital"});

  // Stops near stations are useful too, so the order is not changed for them.
  test("estación de autobuses algeciras ", "es", {"Estación de Autobuses", "San Bernardo"});
  test("bus station algeciras ", "en", {"Bus Station", "San Bernardo"});
}

// Stops near airports and stations are useful, so they are not moved. They are moved for all other categories.
UNIT_CLASS_TEST(StopsTest, AirportsAndStations)
{
  TestCity algeciras(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  std::vector<TestPOI> const places = {
      MakePlace({36.1509, -5.4437}, "Campo de Vuelo", {"aeroway", "aerodrome"}),
      MakePlace({36.1310, -5.4471}, "Aeropuerto - Llegadas", {"highway", "bus_stop"}),
      MakePlace({36.1311, -5.4471}, "Airport", {"amenity", "taxi"}),
      MakePlace({36.1330, -5.4530}, "Paco de Lucía", {"railway", "station"}),
      MakePlace({36.1331, -5.4600}, "Centro", {"railway", "station", "subway"}),
      MakePlace({36.1420, -5.4520}, "San Bernardo", {"amenity", "bus_station"}),
      MakePlace({36.1312, -5.4471}, "Estación Norte", {"highway", "bus_stop"}),
      MakePlace({36.1313, -5.4471}, "Station Road", {"highway", "bus_stop"}),
      MakePlace({36.1314, -5.4471}, "Bus Station - North", {"highway", "bus_stop"}),
      MakePlace({36.1315, -5.4471}, "Estación de Autobuses - Norte", {"highway", "bus_stop"}),
      MakePlace({36.1316, -5.4471}, "Metro", {"highway", "bus_stop"}),
      MakePlace({36.1510, -5.4437}, "La Línea", {"amenity", "ferry_terminal"}),
      MakePlace({36.1317, -5.4471}, "Ferry", {"highway", "bus_stop"}),

      MakePlace({36.1511, -5.4437}, "Punta de Europa", {"amenity", "hospital"}),
      MakePlace({36.1318, -5.4471}, "Hospital Norte", {"highway", "bus_stop"}),
      MakePlace({36.1512, -5.4437}, "Ingeniero Torroja", {"amenity", "marketplace"}),
      MakePlace({36.1319, -5.4471}, "Mercado Norte", {"highway", "bus_stop"}),
      MakePlace({36.1513, -5.4437}, "San José", {"amenity", "school"}),
      MakePlace({36.1320, -5.4471}, "Colegio Norte", {"highway", "bus_stop"}),
      MakePlace({36.1514, -5.4437}, "Getares", {"natural", "beach"}),
      MakePlace({36.1321, -5.4471}, "Playa Norte", {"highway", "bus_stop"}),
      MakePlace({36.1515, -5.4437}, "Cepsa", {"amenity", "fuel"}),
      MakePlace({36.1322, -5.4471}, "Gas Station - North", {"highway", "bus_stop"}),
  };

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(algeciras); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(algeciras);
    for (auto const & p : places)
      builder.Add(p);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  auto const test = [&](std::string const & query, std::string const & locale, std::vector<std::string> const & names)
  { TestOrder(Search(query, locale), names, query); };

  test("aeropuerto algeciras ", "es", {"Aeropuerto - Llegadas", "Campo de Vuelo"});
  test("airport algeciras ", "en", {"Airport", "Campo de Vuelo"});
  test("estación algeciras ", "es", {"Estación Norte", "San Bernardo"});
  test("station algeciras ", "en", {"Station Road", "San Bernardo"});
  test("estación de autobuses algeciras ", "es", {"Estación de Autobuses - Norte", "San Bernardo"});
  test("bus station algeciras ", "en", {"Bus Station - North", "San Bernardo"});
  test("metro algeciras ", "es", {"Metro", "Centro"});
  test("ferry algeciras ", "es", {"Ferry", "La Línea"});

  test("hospital algeciras ", "es", {"Punta de Europa", "Hospital Norte"});
  test("mercado algeciras ", "es", {"Ingeniero Torroja", "Mercado Norte"});
  test("colegio algeciras ", "es", {"San José", "Colegio Norte"});
  test("playa algeciras ", "es", {"Getares", "Playa Norte"});
  // One of the words is a station, but both words together are not.
  test("gas station algeciras ", "en", {"Cepsa", "Gas Station - North"});
}

// Stop should not disappear behind a lot of hospitals, and other results keep their order.
UNIT_CLASS_TEST(StopsTest, ManyPlaces)
{
  TestCity city(mercator::FromLatLon(40.417, -3.703), "Madrid", "default", 200 /* rank */);
  std::vector<TestPOI> places;
  for (size_t i = 0; i < 35; ++i)
    places.push_back(MakePlace({40.42 + 0.002 * i, -3.70}, "Sanatorio " + std::to_string(i), {"amenity", "hospital"}));
  auto const stop1 = MakePlace({40.4171, -3.7031}, "Hospital Norte", {"highway", "bus_stop"});
  auto const stop2 = MakePlace({40.4180, -3.7031}, "Hospital Sur", {"highway", "bus_stop"});
  auto const cafe = MakePlace({40.4190, -3.7031}, "Hospital Bar", {"amenity", "cafe"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const & p : places)
      builder.Add(p);
    builder.Add(stop1);
    builder.Add(stop2);
    builder.Add(cafe);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  for (auto const * query : {"hospital madrid", "hospital madrid "})
  {
    // Cafe and 10 hospitals are before the stops. The first batch has 10 results.
    std::vector<std::string> expected = {"Hospital Bar"};
    for (size_t i = 0; i < 35; ++i)
    {
      if (i == 10)
      {
        expected.push_back("Hospital Norte");
        expected.push_back("Hospital Sur");
      }
      expected.push_back("Sanatorio " + std::to_string(i));
    }
    auto const results = Search(query, "es");
    TEST_EQUAL(results.size(), 30, (query));
    for (size_t i = 0; i < results.size(); ++i)
      TEST_EQUAL(results[i].GetString(), expected[i], (query, i, results));
  }
}

// The same hospital can be present twice, for example as a point and as an area. It's shown once.
UNIT_CLASS_TEST(StopsTest, DuplicatedPlaces)
{
  TestCity city(mercator::FromLatLon(40.417, -3.703), "Madrid", "default", 200 /* rank */);
  std::vector<TestPOI> places;
  for (size_t i = 0; i < 25; ++i)
  {
    auto const place = MakePlace({40.42 + 0.002 * i, -3.70}, "Sanatorio " + std::to_string(i), {"amenity", "hospital"});
    places.push_back(place);
    if (i < 6)
      places.push_back(place);
  }
  auto const stop = MakePlace({40.4171, -3.7031}, "Hospital Norte", {"highway", "bus_stop"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const & p : places)
      builder.Add(p);
    builder.Add(stop);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  auto const results = Search("hospital madrid ", "es");
  TEST_EQUAL(results.size(), 26, (results));
  TEST_EQUAL(GetPosition(results, "Hospital Norte"), 10, (results));
}

// Hospital is too far in the list to be shown, so the stop is the best that can be found.
UNIT_CLASS_TEST(StopsTest, PlaceBehindLimit)
{
  TestCity city(mercator::FromLatLon(40.417, -3.703), "Madrid", "default", 200 /* rank */);
  std::vector<TestPOI> parks;
  for (size_t i = 0; i < 35; ++i)
    parks.push_back(MakePlace({40.42 + 0.002 * i, -3.70}, "Hospital " + std::to_string(i), {"leisure", "playground"}));
  auto const hospital = MakePlace({40.4172, -3.7031}, "Punta de Europa", {"amenity", "hospital"});
  auto const stop = MakePlace({40.4171, -3.7031}, "Hospital Norte", {"highway", "bus_stop"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const & p : parks)
      builder.Add(p);
    builder.Add(hospital);
    builder.Add(stop);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  auto const results = Search("hospital madrid ", "es");
  TEST_EQUAL(results.size(), 30, (results));
  TEST_EQUAL(GetPosition(results, "Punta de Europa"), results.size(), (results));
  TEST_EQUAL(GetPosition(results, "Hospital Norte"), 0, (results));
}

// Stops, that should be moved, don't hide hospitals: there are more of them than results that can be shown.
UNIT_CLASS_TEST(StopsTest, ManyStops)
{
  TestCity city(mercator::FromLatLon(40.417, -3.703), "Madrid", "default", 200 /* rank */);
  std::vector<TestPOI> places;
  for (size_t i = 0; i < 35; ++i)
    places.push_back(MakePlace({40.417 + 0.002 * i, -3.70}, "Hospital " + std::to_string(i), {"highway", "bus_stop"}));
  for (size_t i = 0; i < 3; ++i)
    places.push_back(MakePlace({40.50 + 0.002 * i, -3.70}, "Sanatorio " + std::to_string(i), {"amenity", "hospital"}));

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const & p : places)
      builder.Add(p);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  auto const results = Search("hospital madrid ", "es");
  TEST_EQUAL(results.size(), 30, (results));
  TestOrder(results, {"Sanatorio 0", "Sanatorio 1", "Sanatorio 2", "Hospital 0", "Hospital 1"}, "hospital madrid ");
  TEST_EQUAL(GetPosition(results, "Hospital 0"), 3, (results));
}

// Duplicates are not shown, so they don't hide the hospital.
UNIT_CLASS_TEST(StopsTest, DuplicatesBeforePlace)
{
  TestCity city(mercator::FromLatLon(40.417, -3.703), "Madrid", "default", 200 /* rank */);
  std::vector<TestPOI> places;
  for (size_t i = 0; i < 20; ++i)
  {
    auto const park = MakePlace({40.42 + 0.002 * i, -3.70}, "Hospital " + std::to_string(i), {"leisure", "playground"});
    places.push_back(park);
    places.push_back(park);
  }
  places.push_back(MakePlace({40.4172, -3.7031}, "Punta de Europa", {"amenity", "hospital"}));
  places.push_back(MakePlace({40.4171, -3.7031}, "Hospital Norte", {"highway", "bus_stop"}));

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    for (auto const & p : places)
      builder.Add(p);
  });

  SetViewport(ms::LatLon(40.417, -3.703), 10000 /* radiusM */);
  auto const results = Search("hospital madrid ", "es");
  TEST_EQUAL(results.size(), 22, (results));
  TEST_EQUAL(GetPosition(results, "Punta de Europa"), 20, (results));
  TEST_EQUAL(GetPosition(results, "Hospital Norte"), 21, (results));
}

// Stops and hospitals are matched by the city and by the street with the same name.
UNIT_CLASS_TEST(StopsTest, StreetLikeCity)
{
  using mercator::FromLatLon;
  TestCity city(FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  TestStreet const street({FromLatLon(36.140, -5.440), FromLatLon(36.140, -5.436)}, "Avenida Algeciras", "default");
  auto const stop = MakePlace({36.1401, -5.4380}, "Hospital Norte", {"highway", "bus_stop"});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  // Two copies of one hospital are equal, so their order depends on the total number of results.
  for (size_t const count : {1, 2, 9, 20})
  {
    for (bool const isStreetFirst : {false, true})
    {
      std::vector<TestPOI> hospitals;
      for (size_t i = 0; i < count; ++i)
      {
        double const lon = -5.4398 + 0.00015 * i;
        hospitals.push_back(MakePlace({36.1402, lon}, "Sanatorio " + std::to_string(i), {"amenity", "hospital"}));
      }

      auto const id = BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
      {
        builder.Add(city);
        if (isStreetFirst)
          builder.Add(street);
        for (auto const & h : hospitals)
          builder.Add(h);
        builder.Add(stop);
        if (!isStreetFirst)
          builder.Add(street);
      });

      for (auto const & ll : {ms::LatLon(36.13, -5.45), ms::LatLon(41.39, 2.17)})
      {
        SetViewport(ll, 10000 /* radiusM */);
        for (auto const * query : {"hospital algeciras", "hospital algeciras ", "algeciras hospital "})
        {
          auto const results = Search(query, "es");
          // Stop is never moved up, so it can be lower if it's far from the viewport and matched by the street.
          auto const position = GetPosition(results, "Hospital Norte");
          TEST_LESS(position, results.size(), (query, ll, count, isStreetFirst, results));
          TEST_GREATER_OR_EQUAL(position, std::min(count, size_t(10)), (query, ll, count, isStreetFirst, results));
        }
      }
      DeregisterMap("Wonderland");
      UNUSED_VALUE(id);
    }
  }
}

// Hospital's own name matters, when only a hospital and a city are requested: "hospital algeciras".
class HospitalsTest : public StopsTest
{
public:
  static std::vector<m2::PointD> MakeBoundary(std::vector<ms::LatLon> const & points)
  {
    std::vector<m2::PointD> res;
    for (auto const & ll : points)
      res.push_back(mercator::FromLatLon(ll));
    return res;
  }

  void Build(std::vector<TestCity> const & cities, std::vector<TestPOI> const & places,
             std::vector<TestStreet> const & streets = {})
  {
    BuildWorld([&](TestMwmBuilder & builder)
    {
      for (auto const & c : cities)
        builder.Add(c);
    });
    BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
    {
      for (auto const & c : cities)
        builder.Add(c);
      for (auto const & s : streets)
        builder.Add(s);
      for (auto const & p : places)
        builder.Add(p);
    });
  }

  void TestFirst(std::string const & query, std::string const & locale, std::string const & name)
  {
    auto const results = Search(query, locale);
    TEST_EQUAL(GetPosition(results, name), 0, (query, locale, results));
  }

  // True if the hospital, matched by its category, has points for the own name.
  static bool IsNameCounted(std::vector<Result> const & results, std::string const & name)
  {
    auto const i = GetPosition(results, name);
    if (i == results.size())
      return false;
    auto const & info = results[i].GetRankingInfo();
    return info.m_pureCats && info.m_nameScore >= NameScore::FULL_PREFIX;
  }
};

UNIT_CLASS_TEST(HospitalsTest, OwnName)
{
  // Limit rect of the first city has the second one inside.
  TestCity const algeciras(MakeBoundary({{36.05, -5.55}, {36.05, -5.35}, {36.25, -5.55}}), "Algeciras", "default",
                           100 /* rank */);
  TestCity const barrios(MakeBoundary({{36.19, -5.41}, {36.19, -5.36}, {36.24, -5.36}, {36.24, -5.41}}), "Los Barrios",
                         "default", 80 /* rank */);

  auto museum = MakePlace({36.1171, -5.4835}, "Hospital de la Caridad", {"tourism", "museum"});
  museum.SetTypes({{"tourism", "museum"}, {"amenity", "hospital"}});

  Build({algeciras, barrios},
        {
            MakePlace({36.0800, -5.5200}, "Hospital Norte", {"amenity", "hospital"}),
            MakePlace({36.0801, -5.5210}, "Hospital Virgen de Algeciras", {"amenity", "hospital"}),
            MakePlace({36.1172, -5.4835}, "Nuevo Hospital Sur", {"amenity", "hospital"}),
            MakePlace({36.1173, -5.4835}, "Hospital Viejo", {"building"}),
            MakePlace({36.1174, -5.4835}, "Hospital Animal", {"amenity", "veterinary"}),
            MakePlace({36.1175, -5.4835}, "Hospital de Día", {"amenity", "clinic"}),
            MakePlace({36.2100, -5.3900}, "Hospital Vecino", {"amenity", "hospital"}),
            MakePlace({36.2101, -5.3900}, "Hospital Vecino de Algeciras", {"amenity", "hospital"}),
            museum,
        });

  for (auto const & ll : {ms::LatLon(36.13, -5.45), ms::LatLon(41.39, 2.17)})
  {
    SetViewport(ll, 10000 /* radiusM */);
    for (auto const * query :
         {"hospital algeciras", "hospital algeciras ", "hospital de algeciras ", "algeciras hospital "})
    {
      auto const results = Search(query, "es");
      for (auto const * name : {"Nuevo Hospital Sur", "Hospital Viejo", "Hospital Animal", "Hospital de Día",
                                "Hospital Vecino", "Hospital de la Caridad"})
      {
        TestOrder(results, {"Hospital Norte", name}, query);
      }
      // The name isn't matched as a whole when the city is typed first.
      if (!std::string_view(query).starts_with("algeciras"))
        TestOrder(results, {"Hospital Virgen de Algeciras", "Hospital Norte"}, query);
      // Name with the city inside is good even in the neighbour city, but not better than in the requested one.
      TestOrder(results, {"Hospital Virgen de Algeciras", "Hospital Vecino de Algeciras"}, query);
    }
  }
}

UNIT_CLASS_TEST(HospitalsTest, Languages)
{
  TestCity const madrid(mercator::FromLatLon(40.4168, -3.7035), "Madrid", "default", 100 /* rank */);
  TestCity const nice(mercator::FromLatLon(43.7, 7.266), "Nice", "default", 100 /* rank */);
  Build({madrid, nice}, {
                            MakePlace({40.4400, -3.7200}, "Hospital General", {"amenity", "hospital"}),
                            MakePlace({40.4170, -3.7035}, "Sanatorio", {"amenity", "hospital"}),
                            MakePlace({40.4171, -3.7035}, "Centro Médico", {"amenity", "clinic"}),
                            MakePlace({43.7200, 7.2800}, "Hôpital Pasteur", {"amenity", "hospital"}),
                            MakePlace({43.7001, 7.2660}, "Lenval", {"amenity", "hospital"}),
                            MakePlace({43.7002, 7.2660}, "Centre Médical", {"amenity", "clinic"}),
                        });

  SetViewport(ms::LatLon(36.13, -5.45), 10000 /* radiusM */);
  for (auto const & [query, locale] : std::vector<std::pair<std::string, std::string>>{
           {"hospital madrid ", "en"},
           {"hospital madrid ", "es"},
           {"hospital madrid ", "fr"},
           {"hôpital madrid ", "fr"},
           {"hôpital de madrid ", "fr"},
           {"hopital madrid ", "fr"},
           {"hopital de madrid", "fr"},
       })
  {
    auto const results = Search(query, locale);
    TestOrder(results, {"Hospital General", "Sanatorio"}, query);
    TestOrder(results, {"Hospital General", "Centro Médico"}, query);
  }

  for (auto const & [query, locale] : std::vector<std::pair<std::string, std::string>>{
           {"hospital nice ", "en"},
           {"hospital nice ", "es"},
           {"hôpital nice ", "fr"},
           {"hopital nice", "fr"},
           {"hôpital de nice ", "fr"},
       })
  {
    auto const results = Search(query, locale);
    TestOrder(results, {"Hôpital Pasteur", "Lenval"}, query);
    TestOrder(results, {"Hôpital Pasteur", "Centre Médical"}, query);
  }
}

// "Hôpital" is not a misprint for "hospital", when the name of the hospital has the city too.
UNIT_CLASS_TEST(HospitalsTest, LanguagesAndCityInName)
{
  TestCity const madrid(mercator::FromLatLon(40.4168, -3.7035), "Madrid", "default", 100 /* rank */);
  TestCity const nice(mercator::FromLatLon(43.7, 7.266), "Nice", "default", 100 /* rank */);
  Build({madrid, nice}, {
                            MakePlace({40.4400, -3.7200}, "Hospital HM Madrid", {"amenity", "hospital"}),
                            MakePlace({40.4170, -3.7035}, "Hospital General", {"amenity", "hospital"}),
                            MakePlace({40.4171, -3.7035}, "Centro Médico", {"amenity", "clinic"}),
                            MakePlace({43.7200, 7.2800}, "Hôpital de Nice", {"amenity", "hospital"}),
                            MakePlace({43.7201, 7.2800}, "Hôpital Lenval de Nice", {"amenity", "hospital"}),
                            MakePlace({43.7001, 7.2660}, "Hôpital Pasteur", {"amenity", "hospital"}),
                            MakePlace({43.7002, 7.2660}, "Centre Médical", {"amenity", "clinic"}),
                            // Neither of them is a hospital, so the misprint counts.
                            MakePlace({43.7003, 7.2660}, "Hôpital Vétérinaire de Nice", {"amenity", "veterinary"}),
                        });

  SetViewport(ms::LatLon(36.13, -5.45), 10000 /* radiusM */);
  for (auto const & [query, locale] : std::vector<std::pair<std::string, std::string>>{
           {"hospital madrid ", "es"},
           {"hospital madrid", "fr"},
           {"hôpital madrid ", "fr"},
           {"hôpital de madrid ", "fr"},
           {"hopital madrid", "fr"},
       })
  {
    TestOrder(Search(query, locale), {"Hospital HM Madrid", "Hospital General", "Centro Médico"}, query);
  }

  for (auto const & [query, locale] : std::vector<std::pair<std::string, std::string>>{
           {"hospital nice ", "en"},
           {"hospital nice", "es"},
           {"hospital de nice ", "es"},
           {"hôpital nice ", "fr"},
           {"hôpital de nice", "fr"},
       })
  {
    auto const results = Search(query, locale);
    TestOrder(results, {"Hôpital de Nice", "Hôpital Lenval de Nice", "Hôpital Pasteur", "Centre Médical"}, query);
    TestOrder(results, {"Hôpital Pasteur", "Hôpital Vétérinaire de Nice"}, query);
  }
}

// Only the main names count.
UNIT_CLASS_TEST(HospitalsTest, AltAndOldNames)
{
  TestCity const city(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  auto const hospital = MakePlace({36.1500, -5.4600}, "Hospital Norte", {"amenity", "hospital"});
  TestMultilingualPOI alt(mercator::FromLatLon(36.1310, -5.4471), "Sanatorio Alto", {{"alt_name", "Hospital Alto"}});
  alt.SetTypes({{"amenity", "hospital"}});
  TestMultilingualPOI old(mercator::FromLatLon(36.1311, -5.4471), "Sanatorio Viejo", {{"old_name", "Hospital Viejo"}});
  old.SetTypes({{"amenity", "hospital"}});

  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(city); });
  BuildCountry("Wonderland", [&](TestMwmBuilder & builder)
  {
    builder.Add(city);
    builder.Add(hospital);
    builder.Add(alt);
    builder.Add(old);
  });

  SetViewport(ms::LatLon(41.39, 2.17), 10000 /* radiusM */);
  for (auto const * query : {"hospital algeciras", "hospital algeciras "})
  {
    auto const results = Search(query, "es");
    TestOrder(results, {"Hospital Norte", "Sanatorio Alto (Hospital Alto)"}, query);
    TestOrder(results, {"Hospital Norte", "Sanatorio Viejo (Hospital Viejo)"}, query);
    TEST(IsNameCounted(results, "Hospital Norte"), (query, results));
    TEST(!IsNameCounted(results, "Sanatorio Alto (Hospital Alto)"), (query, results));
    TEST(!IsNameCounted(results, "Sanatorio Viejo (Hospital Viejo)"), (query, results));
  }
}

// City is not typed till the end or is followed by its region and country.
UNIT_CLASS_TEST(HospitalsTest, UnfinishedCityAndRegions)
{
  TestCity const madrid(mercator::FromLatLon(40.4168, -3.7035), "Madrid", "default", 100 /* rank */);
  TestCountry const spain(mercator::FromLatLon(40.0, -4.0), "España", "default");
  TestState const region(mercator::FromLatLon(40.5, -3.7), "Comunidad", "CM", "default");
  std::vector<TestPOI> const places = {
      MakePlace({40.4400, -3.7200}, "Hospital General", {"amenity", "hospital"}),
      MakePlace({40.4170, -3.7035}, "Sanatorio", {"amenity", "hospital"}),
      MakePlace({40.4171, -3.7035}, "Hospital Viejo", {"building"}),
  };
  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(madrid);
    builder.Add(region);
    builder.Add(spain);
  });
  RegisterCountry("España_Comunidad", mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(40.0, -4.0), 8.0E5));
  BuildCountry("España_Comunidad", [&](TestMwmBuilder & builder)
  {
    builder.Add(madrid);
    for (auto const & p : places)
      builder.Add(p);
  });

  SetViewport(ms::LatLon(36.13, -5.45), 10000 /* radiusM */);
  for (auto const * query : {"hospital mad", "hospital madri", "hospital madrid españa ", "hospital madrid comunidad "})
  {
    auto const results = Search(query, "es");
    TestOrder(results, {"Hospital General", "Sanatorio"}, query);
    TestOrder(results, {"Hospital General", "Hospital Viejo"}, query);
    TEST(IsNameCounted(results, "Hospital General"), (query, results));
  }
}

// Order in the viewport is the same as without own names.
UNIT_CLASS_TEST(HospitalsTest, Viewport)
{
  TestCity const city(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  Build({city}, {
                    MakePlace({36.1330, -5.4490}, "Hospital Norte", {"amenity", "hospital"}),
                    MakePlace({36.1311, -5.4471}, "Sanatorio Sur", {"amenity", "hospital"}),
                });

  SetViewport(ms::LatLon(36.131, -5.447), 5000 /* radiusM */);
  auto params = GetDefaultSearchParams("hospital algeciras ", "es");
  params.m_mode = Mode::Viewport;
  auto const request = MakeRequest(params);
  auto const & results = request->Results();
  TEST_EQUAL(results.size(), 2, (results));
  TEST(!IsNameCounted(results, "Hospital Norte"), (results));
}

// The word is a part of the city's name, so the order of hospitals in this city stays.
UNIT_CLASS_TEST(HospitalsTest, CityLikeHospital)
{
  TestCity const orbigo(mercator::FromLatLon(42.464, -5.883), "Hospital de Órbigo", "default", 50 /* rank */);
  TestCity const hospitalet(mercator::FromLatLon(41.36, 2.1), "L'Hospitalet de Llobregat", "default", 90 /* rank */);
  Build({orbigo, hospitalet},
        {
            MakePlace({42.4700, -5.8900}, "Hospital Santiago de Órbigo", {"amenity", "hospital"}),
            MakePlace({42.4641, -5.8831}, "Nuevo Hospital de Órbigo", {"amenity", "hospital"}),
            MakePlace({41.3700, 2.1100}, "Hospital General de L'Hospitalet", {"amenity", "hospital"}),
            MakePlace({41.3601, 2.1001}, "Sanatorio de L'Hospitalet", {"amenity", "hospital"}),
        });

  SetViewport(ms::LatLon(40.4168, -3.7035), 10000 /* radiusM */);
  for (auto const * query : {"hospital de órbigo", "hospital de órbigo "})
  {
    auto const results = Search(query, "es");
    TestOrder(results, {"Hospital de Órbigo", "Hospital Santiago de Órbigo", "Nuevo Hospital de Órbigo"}, query);
    TEST(!IsNameCounted(results, "Hospital Santiago de Órbigo"), (query, results));
  }
  for (auto const * query : {"l'hospitalet", "l'hospitalet "})
  {
    auto const results = Search(query, "es");
    TestOrder(results, {"L'Hospitalet de Llobregat", "Sanatorio de L'Hospitalet", "Hospital General de L'Hospitalet"},
              query);
    TEST(!IsNameCounted(results, "Hospital General de L'Hospitalet"), (query, results));
  }
}

// Hospital near the street called after the city is not worse than others.
UNIT_CLASS_TEST(HospitalsTest, StreetLikeCity)
{
  TestCity const city(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  TestStreet const street({mercator::FromLatLon(36.140, -5.440), mercator::FromLatLon(36.140, -5.436)},
                          "Avenida Algeciras", "default");
  std::vector<TestPOI> const places = {
      MakePlace({36.1402, -5.4380}, "Hospital Norte", {"amenity", "hospital"}),
      MakePlace({36.1310, -5.4471}, "Hospital Viejo", {"building"}),
      MakePlace({36.1311, -5.4471}, "Sanatorio Sur", {"amenity", "hospital"}),
  };
  Build({city}, places, {street});

  for (auto const & ll : {ms::LatLon(36.13, -5.45), ms::LatLon(41.39, 2.17)})
  {
    SetViewport(ll, 10000 /* radiusM */);
    for (auto const * query : {"hospital algeciras", "hospital algeciras ", "algeciras hospital "})
    {
      auto const results = Search(query, "es");
      TestOrder(results, {"Hospital Norte", "Hospital Viejo"}, query);
      TestOrder(results, {"Hospital Norte", "Sanatorio Sur"}, query);
    }
  }
}

// Own name of the hospital changes nothing in all other queries.
UNIT_CLASS_TEST(HospitalsTest, OtherQueries)
{
  TestCity const algeciras(mercator::FromLatLon(36.131, -5.447), "Algeciras", "default", 100 /* rank */);
  TestCity const orbigo(mercator::FromLatLon(42.464, -5.883), "Hospital de Órbigo", "default", 50 /* rank */);
  TestCity const hospitalet(mercator::FromLatLon(41.36, 2.1), "L'Hospitalet de Llobregat", "default", 90 /* rank */);
  TestStreet const street({mercator::FromLatLon(36.150, -5.450), mercator::FromLatLon(36.150, -5.446)},
                          "Hospital Street", "default");
  Build({algeciras, orbigo, hospitalet},
        {
            MakePlace({36.1500, -5.4600}, "Hospital Norte", {"amenity", "hospital"}),
            MakePlace({36.1501, -5.4610}, "Hospital La Paz", {"amenity", "hospital"}),
            MakePlace({36.1502, -5.4620}, "Clinic Norte", {"amenity", "hospital"}),
            MakePlace({36.1311, -5.4471}, "Sanatorio Sur", {"amenity", "hospital"}),
            MakePlace({36.1312, -5.4471}, "Clinic Sur", {"amenity", "clinic"}),
            MakePlace({36.1313, -5.4471}, "Clínica Centro", {"amenity", "clinic"}),
            MakePlace({36.1314, -5.4471}, "Hospital Veterinario", {"amenity", "veterinary"}),
            MakePlace({36.1315, -5.4471}, "Parada Hospital", {"highway", "bus_stop"}),
            MakePlace({36.1316, -5.4471}, "Gran Hotel Centro", {"tourism", "hotel"}),
            MakePlace({36.1501, -5.4600}, "Hotel Norte", {"tourism", "hotel"}),
            MakePlace({36.1317, -5.4471}, "Nueva Farmacia Centro", {"amenity", "pharmacy"}),
            MakePlace({36.1502, -5.4600}, "Farmacia Norte", {"amenity", "pharmacy"}),
            MakePlace({42.4650, -5.8840}, "Hospital Santiago", {"amenity", "hospital"}),
            MakePlace({41.3610, 2.1010}, "Hospital General", {"amenity", "hospital"}),
        },
        {street});

  SetViewport(ms::LatLon(36.131, -5.447), 10000 /* radiusM */);
  TestOrder(Search("hospital ", "es"), {"Sanatorio Sur", "Hospital Norte"}, "hospital");
  TestFirst("clínica algeciras ", "es", "Clínica Centro");
  TestOrder(Search("clinic algeciras ", "en"), {"Clinic Sur", "Clinic Norte"}, "clinic algeciras");
  TestFirst("hospital veterinario algeciras ", "es", "Hospital Veterinario");
  TestFirst("hospital la paz algeciras ", "es", "Hospital La Paz");
  TestFirst("hospital street ", "en", "Hospital Street");
  TestFirst("parada hospital algeciras ", "es", "Parada Hospital");
  TestOrder(Search("hotel algeciras ", "es"), {"Gran Hotel Centro", "Hotel Norte"}, "hotel algeciras");
  TestOrder(Search("farmacia algeciras ", "es"), {"Nueva Farmacia Centro", "Farmacia Norte"}, "farmacia algeciras");
  TestFirst("hospital de órbigo ", "es", "Hospital de Órbigo");
  TestFirst("l'hospitalet ", "es", "L'Hospitalet de Llobregat");
}

}  // namespace processor_test

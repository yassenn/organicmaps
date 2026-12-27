#include "testing/testing.hpp"

#include "search/route_phrase_finder.hpp"

#include "indexer/feature_impl.hpp"

#include "geometry/mercator.hpp"

#include <string>
#include <string_view>
#include <vector>

namespace route_phrase_finder_tests
{
using namespace search;
using Phrases = std::vector<RoutePhrase>;
using Ends = std::vector<std::string>;

// "from|to" for every split.
Ends Split(std::string_view query)
{
  Ends ends;
  for (auto const & phrase : SplitRoutePhrase(query))
    ends.push_back(phrase.m_from + '|' + phrase.m_to);
  return ends;
}

RoutePlace Place(std::string const & name, double lat, double lon, uint64_t population,
                 PlaceMatch match = PlaceMatch::Full)
{
  return {name, mercator::FromLatLon(lat, lon), "Country", feature::PopulationToRank(population), match};
}

std::string Choose(std::vector<RoutePlace> const & from, std::vector<RoutePlace> const & to,
                   std::vector<ms::LatLon> const & user = {})
{
  std::vector<m2::PointD> userPoints;
  for (auto const & point : user)
    userPoints.push_back(mercator::FromLatLon(point));
  auto const route = ChooseRoute(from, to, userPoints);
  return route ? route->m_from.m_name + '|' + route->m_to.m_name : "";
}

UNIT_TEST(RoutePhrase_Forms)
{
  Ends const expected = {"Terrassa|Algeciras"};
  for (auto const query :
       {"Terrassa to Algeciras", "from Terrassa to Algeciras", "Terrassa a Algeciras", "de Terrassa a Algeciras",
        "desde Terrassa hasta Algeciras", "Terrassa hasta Algeciras", "Terrassa -> Algeciras", "Terrassa → Algeciras",
        "Terrassa->Algeciras", "Terrassa→Algeciras", "de Terrassa -> Algeciras", "  From   Terrassa  TO  Algeciras ",
        "DESDE Terrassa HASTA Algeciras", "Terrassa à Algeciras", "Terrassa\u00A0to Algeciras"})
    TEST_EQUAL(Split(query), expected, (query));

  TEST_EQUAL(Split("L'Hospitalet de Llobregat a Sant Cugat del Vallès"),
             Ends({"L'Hospitalet de Llobregat|Sant Cugat del Vallès"}), ());
}

UNIT_TEST(RoutePhrase_NotPhrases)
{
  for (auto const query : {"",
                           " ",
                           "a",
                           "to",
                           "->",
                           "Terrassa",
                           "Terrassa Algeciras",
                           "A Coruña",
                           "a Coruña ",
                           "calle a",
                           "calle a ",
                           "to Algeciras",
                           "Terrassa to",
                           "Terrassa to ",
                           "from Terrassa to ",
                           "from to Algeciras",
                           "de a Vigo",
                           "de A Coruña",
                           "Terrassa ->",
                           "-> Algeciras",
                           "Terrassa -> ...",
                           ". to .",
                           "Toledo",
                           "Torrejon",
                           "Hastaland",
                           "from Terrassa",
                           "a a",
                           "Tomato toast"})
    TEST_EQUAL(Split(query), Ends(), (query));

  std::string longQuery = "a";
  for (size_t i = 0; i < 1000; ++i)
    longQuery += " to a";
  TEST_EQUAL(Split(longQuery), Ends(), ());
  TEST_EQUAL(Split("b to c to d to e to f to g to h").size(), 5, ());
}

UNIT_TEST(RoutePhrase_SeparatorInName)
{
  TEST_EQUAL(Split("A Coruña to Vigo"), Ends({"A Coruña|Vigo"}), ());
  TEST_EQUAL(Split("A Coruña a Vigo"), Ends({"A Coruña|Vigo"}), ());
  TEST_EQUAL(Split("de A Coruña a Vigo"), Ends({"A Coruña|Vigo"}), ());
  TEST_EQUAL(Split("Vigo a A Coruña"), Ends({"Vigo|A Coruña", "Vigo a|Coruña"}), ());
  TEST_EQUAL(Split("Vigo to A Coruña"), Ends({"Vigo|A Coruña", "Vigo to|Coruña"}), ());
  // The arrow is never a part of the name.
  TEST_EQUAL(Split("Vigo -> A Coruña"), Ends({"Vigo|A Coruña"}), ());
  // It is not a route only because there are no such towns.
  TEST_EQUAL(Split("Stairway to heaven"), Ends({"Stairway|heaven"}), ());
}

UNIT_TEST(RoutePhrase_PrepositionInName)
{
  auto phrases = SplitRoutePhrase("De Haan to Gent");
  TEST_EQUAL(phrases, Phrases({{"Haan", "De Haan", "Gent", false}}), ());
  phrases = SplitRoutePhrase("from Haan to Gent ");
  TEST_EQUAL(phrases, Phrases({{"Haan", "", "Gent", true}}), ());
}

UNIT_TEST(RoutePhrase_MatchName)
{
  auto const finished = [](std::string_view name, std::string_view typed) { return MatchPlaceName(name, typed, true); };
  auto const typing = [](std::string_view name, std::string_view typed) { return MatchPlaceName(name, typed, false); };

  TEST_EQUAL(finished("Algeciras", "ALGECIRAS"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Málaga", "malaga"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Algeciras", "Algecir"), PlaceMatch::None, ());
  TEST_EQUAL(finished("Algeciras", "Algesiras"), PlaceMatch::None, ());
  TEST_EQUAL(finished("Algeciras Alta", "Algeciras"), PlaceMatch::None, ());
  TEST_EQUAL(finished("Algeciras", ""), PlaceMatch::None, ());
  TEST_EQUAL(finished("", "Algeciras"), PlaceMatch::None, ());

  TEST_EQUAL(typing("Algeciras", "Algec"), PlaceMatch::Prefix, ());
  TEST_EQUAL(typing("Algeciras", "Algeciras"), PlaceMatch::Full, ());
  TEST_EQUAL(typing("San Sebastián", "san seb"), PlaceMatch::Prefix, ());
  TEST_EQUAL(typing("San Sebastián", "s seb"), PlaceMatch::None, ());
  TEST_EQUAL(typing("Palma de Mallorca", "palma"), PlaceMatch::Prefix, ());
  // Too short to guess.
  TEST_EQUAL(typing("Algeciras", "al"), PlaceMatch::None, ());
  TEST_EQUAL(typing("Ål", "al"), PlaceMatch::None, ());
  TEST_EQUAL(finished("Ål", "al"), PlaceMatch::Full, ());
  TEST_EQUAL(typing("東京", "東京"), PlaceMatch::Full, ());

  // Articles.
  TEST_EQUAL(finished("A Coruña", "a coruna"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("A Coruña", "Coruña"), PlaceMatch::Full, ());
  TEST_EQUAL(typing("A Coruña", "Cor"), PlaceMatch::Prefix, ());
  TEST_EQUAL(finished("L'Hospitalet de Llobregat", "hospitalet de llobregat"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Coruña", "vigo a coruna"), PlaceMatch::None, ());
  TEST_EQUAL(finished("La", "la"), PlaceMatch::Full, ());

  // Several names.
  TEST_EQUAL(finished("Donostia / San Sebastián", "san sebastian"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Alacant;Alicante", "alicante"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Vitoria-Gasteiz", "vitoria gasteiz"), PlaceMatch::Full, ());
  TEST_EQUAL(finished("Vitoria-Gasteiz", "vitoria"), PlaceMatch::Part, ());
  TEST_EQUAL(finished("Aix-en-Provence", "aix"), PlaceMatch::None, ());
}

UNIT_TEST(RoutePhrase_ChooseRoute)
{
  auto const terrassa = Place("Terrassa", 41.56, 2.01, 220000);
  auto const algeciras = Place("Algeciras", 36.13, -5.45, 120000);
  TEST_EQUAL(Choose({terrassa}, {algeciras}), "Terrassa|Algeciras", ());
  TEST_EQUAL(Choose({}, {algeciras}), "", ());
  TEST_EQUAL(Choose({terrassa}, {}), "", ());

  // Big places win, but not the ones at the other side of the ocean.
  auto const barcelona = Place("Barcelona", 41.38, 2.17, 1600000);
  auto const valencia = Place("Valencia ES", 39.47, -0.38, 800000);
  auto const valenciaVe = Place("Valencia VE", 10.17, -68.0, 1500000);
  auto const caracas = Place("Caracas", 10.5, -66.9, 3000000);
  TEST_EQUAL(Choose({barcelona}, {valenciaVe, valencia}), "Barcelona|Valencia ES", ());
  TEST_EQUAL(Choose({caracas}, {valenciaVe, valencia}), "Caracas|Valencia VE", ());
  auto const paris = Place("Paris", 48.85, 2.35, 2100000);
  auto const parisTexas = Place("Paris TX", 33.66, -95.55, 25000);
  auto const london = Place("London", 51.5, -0.12, 8900000);
  auto const londonOntario = Place("London ON", 42.98, -81.24, 400000);
  TEST_EQUAL(Choose({parisTexas, paris}, {londonOntario, london}), "Paris|London", ());

  // Barcelona and Mérida are in Venezuela too, a bit bigger together. The user is near one of them.
  auto const barcelonaVe = Place("Barcelona VE", 10.13, -64.68, 800000);
  auto const merida = Place("Mérida ES", 38.92, -6.34, 60000);
  auto const meridaVe = Place("Mérida VE", 8.59, -71.14, 300000);
  TEST_EQUAL(Choose({barcelona, barcelonaVe}, {merida, meridaVe}, {{40.4, -3.7}}), "Barcelona|Mérida ES", ());
  TEST_EQUAL(Choose({barcelona, barcelonaVe}, {merida, meridaVe}, {{10.5, -66.9}}), "Barcelona VE|Mérida VE", ());
  TEST_EQUAL(Choose({barcelona}, {valenciaVe, valencia}, {{10.5, -66.9}}), "Barcelona|Valencia ES", ());

  // The same place, also when it is found in two maps.
  TEST_EQUAL(Choose({paris, parisTexas}, {paris, parisTexas}), "", ());
  TEST_EQUAL(Choose({paris}, {Place("París", 48.851, 2.351, 2100000)}), "", ());

  // The whole name is better than a bigger place with a longer name.
  auto const mura = Place("Mura", 41.7, 1.97, 200);
  auto const murata = Place("Murata", 38.0, 139.0, 900000, PlaceMatch::Prefix);
  TEST_EQUAL(Choose({terrassa}, {murata, mura}), "Terrassa|Mura", ());
  TEST_EQUAL(Choose({terrassa}, {murata}), "Terrassa|Murata", ());

  // A half of the name of a big town is better than the whole name of a small one far away, but not of a near one.
  auto const donostia = Place("Donostia-San Sebastián", 43.32, -1.98, 188000, PlaceMatch::Part);
  auto const sanSebastianPr = Place("San Sebastián", 18.34, -66.99, 40000);
  auto const sanSebastianNear = Place("San Sebastián", 43.3, -2.5, 180000);
  TEST_EQUAL(Choose({terrassa}, {sanSebastianPr, donostia}), "Terrassa|Donostia-San Sebastián", ());
  TEST_EQUAL(Choose({terrassa}, {donostia, sanSebastianNear}), "Terrassa|San Sebastián", ());
}
}  // namespace route_phrase_finder_tests

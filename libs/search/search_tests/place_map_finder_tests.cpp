#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_with_classificator.hpp"

#include "search/place_map_finder.hpp"
#include "search/result.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature_impl.hpp"

#include "coding/string_utf8_multilang.hpp"

#include "base/string_utils.hpp"

#include <string>
#include <string_view>
#include <vector>

namespace place_map_finder_tests
{
using namespace search;
using generator::tests_support::TestWithClassificator;
using Names = std::vector<std::string>;

PlaceName MakePlace(std::vector<std::string> const & words, std::string const & article = {})
{
  PlaceName place;
  place.m_article = strings::MakeUniString(article);
  for (auto const & word : words)
    place.m_words.push_back(strings::MakeUniString(word));
  return place;
}

Results MakeResults(Names const & names)
{
  Results results;
  for (auto const & name : names)
  {
    Result result(m2::PointD(0, 0), name);
    result.SetType(Result::Type::LatLon);
    results.AddResultNoChecks(std::move(result));
  }
  return results;
}

// Guesses are marked with '?'.
Names GetNames(std::string_view query, std::string_view locale, Results const & results = {})
{
  Names names;
  for (auto const & candidate : GetPlaceCandidates(query, locale, results))
    names.push_back((candidate.m_isGuess ? "?" : "") + ToSearchQuery(candidate.m_name));
  return names;
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_Candidates)
{
  // The last place or the place after a preposition.
  TEST_EQUAL(GetNames("estación de Algeciras", "es"), Names({"algeciras "}), ());
  TEST_EQUAL(GetNames("best hotel Tarifa", "en"), Names({"hotel tarifa ", "tarifa "}), ());
  TEST_EQUAL(GetNames("station in Algeciras tomorrow", "en"), Names({"algeciras tomorrow ", "algeciras ", "tomorrow "}),
             ());

  TEST_EQUAL(GetNames("port du Havre", "fr"), Names({"le havre ", "?port "}), ());
  TEST_EQUAL(GetNames("hotel in the Hague", "en"), Names({"the hague "}), ());

  // Guesses go last.
  TEST_EQUAL(GetNames("Tanger Med port", "en"), Names({"med port ", "port ", "?tanger med ", "?tanger "}), ());
  // No guesses if there are results or words of categories.
  TEST_EQUAL(GetNames("Tanger Med port", "en", MakeResults({"Port"})), Names({"med port ", "port "}), ());
  TEST_EQUAL(GetNames("best pizza", "en"), Names(), ());
  TEST_EQUAL(GetNames("nice restaurant", "en"), Names(), ());
  TEST_EQUAL(GetNames("hotel con piscina", "es"), Names(), ());

  // The whole query is an ordinary search.
  TEST_EQUAL(GetNames("Algeciras", "es"), Names(), ());
  TEST_EQUAL(GetNames("restaurant", "en"), Names(), ());
  TEST_EQUAL(GetNames("gasolinera", "es"), Names(), ());
  TEST_EQUAL(GetNames("restaurant hotel", "en"), Names(), ());
  TEST_EQUAL(GetNames("36.13, -5.45", "en"), Names(), ());
  TEST_EQUAL(GetNames("", "en"), Names(), ());
  TEST_EQUAL(GetNames("a b c d e f g h i j k l m n", "en"), Names(), ());
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_FullResult)
{
  TEST_EQUAL(GetNames("calle Toledo", "es", MakeResults({"Calle de Toledo"})), Names(), ());
  // A street is not the port, and a part of the name is not the whole one.
  Names const algeciras = {"algeciras "};
  TEST_EQUAL(GetNames("puerto de Algeciras", "es", MakeResults({"Calle de Algeciras"})), algeciras, ());
  TEST_EQUAL(GetNames("puerto de Algeciras", "es", MakeResults({"Puerto de Algeciras"})), Names(), ());

  // Words of categories are not checked: it's better to miss the offer than to make a false one.
  TEST_EQUAL(GetNames("hotel en Algeciras", "es", MakeResults({"Calle de Algeciras"})), Names(), ());

  // The last word may be unfinished: "Hotel Victoria".
  auto const victoria = MakeResults({"Hotel Victoria"});
  TEST_EQUAL(GetNames("hotel Vic", "es", victoria), Names(), ());
  TEST_EQUAL(GetNames("hotel Vic ", "es", victoria), Names({"vic "}), ());

  // The address counts, suggests don't.
  Results results;
  results.AddResultNoChecks(Result("San Roque", "san roque "));
  TEST(!GetNames("hotel San Roque", "es", results).empty(), ());
  Result withAddress(m2::PointD(0, 0), "Hotel");
  withAddress.SetType(Result::Type::LatLon);
  withAddress.SetAddress("San Roque, Cádiz");
  results.AddResultNoChecks(std::move(withAddress));
  TEST_EQUAL(GetNames("hotel San Roque", "es", results), Names(), ());
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_FullResultWithAddress)
{
  auto const getNames = [](std::string_view query, std::string const & name, std::string address)
  {
    Result result(m2::PointD(0, 0), name);
    result.FromFeature({}, classif().GetTypeByPath({"amenity", "restaurant"}), 0 /* matchedType */, {});
    result.SetAddress(std::move(address));
    Results results;
    results.AddResultNoChecks(std::move(result));
    return GetNames(query, "es", results);
  };
  // The town is only in the address.
  TEST_EQUAL(getNames("calle de Londres Madrid", "Calle de Londres", "Madrid"), Names(), ());
  TEST_EQUAL(getNames("restaurante en San Fernando", "Casa Pepe", "Calle Real, San Fernando"), Names(), ());
  // The type of the result is named in another way than in the query.
  TEST_EQUAL(getNames("pizzeria Roma", "Roma", ""), Names(), ());
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_SmallGuess)
{
  PlaceCandidate const pointed{MakePlace({"best"}), false /* m_isAfterPreposition */, false /* m_isGuess */};
  PlaceCandidate const guess{MakePlace({"best"}), false /* m_isAfterPreposition */, true /* m_isGuess */};
  PlaceMap const town{"Town", feature::PopulationToRank(30000)};
  PlaceMap const city{"City", feature::PopulationToRank(900000)};
  TEST(IsGoodPlace(pointed, town), ());
  TEST(!IsGoodPlace(guess, town), ());
  TEST(IsGoodPlace(guess, city), ());

  PlaceMap const townLikeCountry{"Peru", feature::PopulationToRank(11000), true /* m_hasBiggerNamesake */};
  PlaceMap const cityLikeCountry{"Granada", feature::PopulationToRank(230000), true /* m_hasBiggerNamesake */};
  TEST(!IsGoodPlace(pointed, townLikeCountry), ());
  TEST(IsGoodPlace(pointed, cityLikeCountry), ());
}

UNIT_TEST(PlaceMapFinder_SameName)
{
  auto const algeciras = MakePlace({"algeciras"});
  TEST(IsSamePlaceName("Algeciras", algeciras), ());
  TEST(IsSamePlaceName("Al-Jazira;Algeciras", algeciras), ());
  TEST(!IsSamePlaceName("Algeciras Alta", algeciras), ());
  TEST(!IsSamePlaceName("", algeciras), ());

  // Half-typed and misprinted words are not names.
  TEST(!IsSamePlaceName("Algeciras", MakePlace({"algecir"})), ());
  TEST(!IsSamePlaceName("Algeciras", MakePlace({"algesiras"})), ());

  // Diacritics and stop words don't matter.
  TEST(IsSamePlaceName("La Línea de la Concepción", MakePlace({"linea", "concepcion"}, "la")), ());

  // "the center", "en el pueblo" and "port" are not towns.
  TEST(!IsSamePlaceName("Center", MakePlace({"center"}, "the")), ());
  TEST(!IsSamePlaceName("Le Port", MakePlace({"port"})), ());
  TEST(IsSamePlaceName("The Hague", MakePlace({"hague"}, "the")), ());
  TEST(IsSamePlaceName("Le Havre", MakePlace({"havre"}, "le")), ());
}

UNIT_TEST(PlaceMapFinder_Language)
{
  PlaceCandidate const last{MakePlace({"hoy"}), false /* m_isAfterPreposition */, false /* m_isGuess */};
  PlaceCandidate const pointed{MakePlace({"hoy"}), true /* m_isAfterPreposition */, false /* m_isGuess */};
  auto const es = StringUtf8Multilang::GetLangIndex("es");
  auto const lt = StringUtf8Multilang::GetLangIndex("lt");
  TEST(IsSuitableLanguage(last, StringUtf8Multilang::kDefaultCode, es), ());
  TEST(IsSuitableLanguage(last, es, es), ());
  TEST(!IsSuitableLanguage(last, lt, es), ());
  TEST(!IsSuitableLanguage(last, StringUtf8Multilang::kAltNameCode, es), ());
  TEST(IsSuitableLanguage(pointed, lt, es), ());
}

}  // namespace place_map_finder_tests

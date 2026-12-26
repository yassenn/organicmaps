#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_with_classificator.hpp"

#include "search/place_map_finder.hpp"
#include "search/result.hpp"

#include "indexer/categories_holder.hpp"

#include "base/string_utils.hpp"

#include <string>
#include <string_view>
#include <vector>

namespace place_map_finder_tests
{
using namespace search;
using generator::tests_support::TestWithClassificator;
using Names = std::vector<std::string>;

PlaceName MakePlace(std::vector<std::string> const & words)
{
  PlaceName place;
  for (auto const & word : words)
    place.push_back(strings::MakeUniString(word));
  return place;
}

Names GetNames(std::string_view query, std::string_view locale)
{
  Names names;
  for (auto const & place : GetPlaceNames(query, locale, GetDefaultCategories()))
    names.push_back(ToSearchQuery(place));
  return names;
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_Names)
{
  // Category words and stop words are not looked up on their own.
  TEST_EQUAL(GetNames("estación de Algeciras", "es"), Names({"algeciras "}), ());
  TEST_EQUAL(GetNames("Algeciras gasolinera", "es"), Names({"algeciras "}), ());
  TEST_EQUAL(GetNames("puerto de Algeciras", "es"), Names({"puerto ", "algeciras "}), ());

  // The longest names go first.
  TEST_EQUAL(GetNames("San Roque xyz", "es"), Names({"san roque ", "roque xyz ", "san ", "roque ", "xyz "}), ());

  // The same name is looked up once, numbers are not places.
  TEST_EQUAL(GetNames("Tarifa 12 Tarifa", "es"), Names({"tarifa 12 ", "12 tarifa ", "tarifa "}), ());
}

UNIT_CLASS_TEST(TestWithClassificator, PlaceMapFinder_NoNames)
{
  // The whole query is an ordinary search.
  TEST_EQUAL(GetNames("Algeciras", "es"), Names(), ());
  TEST_EQUAL(GetNames("restaurant", "en"), Names(), ());
  TEST_EQUAL(GetNames("gasolinera", "es"), Names(), ());
  TEST_EQUAL(GetNames("restaurant hotel", "en"), Names(), ());
  TEST_EQUAL(GetNames("36.13, -5.45", "en"), Names(), ());
  TEST_EQUAL(GetNames("", "en"), Names(), ());
  TEST_EQUAL(GetNames("a b c d e f g h i j k l m n", "en"), Names(), ());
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
  TEST(IsSamePlaceName("La Línea de la Concepción", MakePlace({"linea", "concepcion"})), ());
}

UNIT_TEST(PlaceMapFinder_ResultWithPlace)
{
  auto const place = MakePlace({"san", "roque"});

  Results results;
  TEST(!HasResultWithPlace(results, place), ());

  Result street(m2::PointD(0, 0), "Calle San Juan");
  street.SetType(Result::Type::LatLon);
  results.AddResultNoChecks(std::move(street));
  TEST(!HasResultWithPlace(results, place), ());

  // Suggests complete the query and don't show that the place is found.
  results.AddResultNoChecks(Result("San Roque", "san roque "));
  TEST(!HasResultWithPlace(results, place), ());

  Result withAddress(m2::PointD(0, 0), "Bar");
  withAddress.SetType(Result::Type::LatLon);
  withAddress.SetAddress("San Roque, Cádiz");
  results.AddResultNoChecks(std::move(withAddress));
  TEST(HasResultWithPlace(results, place), ());
}
}  // namespace place_map_finder_tests

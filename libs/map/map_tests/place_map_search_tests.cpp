#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_with_custom_mwms.hpp"

#include "map/everywhere_search_params.hpp"
#include "map/search_api.hpp"

#include "search/result.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include "platform/local_country_file.hpp"
#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include <chrono>
#include <condition_variable>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <queue>
#include <string>
#include <utility>
#include <vector>

namespace place_map_search_tests
{
using namespace generator::tests_support;
using namespace search;
using std::string;

// Runs UI tasks on the test thread, like in the app.
class UiDelegate : public SearchAPI::Delegate
{
public:
  void RunUITask(std::function<void()> fn) override
  {
    {
      std::lock_guard lock(m_mutex);
      m_tasks.push(std::move(fn));
    }
    m_added.notify_one();
  }

  // Returns false if there were no tasks for |timeout|.
  bool RunOne(std::chrono::milliseconds timeout)
  {
    std::function<void()> task;
    {
      std::unique_lock lock(m_mutex);
      if (!m_added.wait_for(lock, timeout, [this] { return !m_tasks.empty(); }))
        return false;
      task = std::move(m_tasks.front());
      m_tasks.pop();
    }
    task();
    return true;
  }

private:
  std::mutex m_mutex;
  std::condition_variable m_added;
  std::queue<std::function<void()>> m_tasks;
};

class PlaceMapSearchTest : public TestWithCustomMwms
{
public:
  PlaceMapSearchTest()
    : m_infoGetter(storage::CountryInfoReader::CreateCountryInfoGetter(GetPlatform()))
    , m_api(m_dataSource, m_storage, *m_infoGetter, 1 /* numThreads */, m_delegate)
  {
    m_infoGetter->SetAffiliations(m_storage.GetAffiliations());
    SetViewport(36.7, -4.4);
  }

protected:
  static auto constexpr kTimeout = std::chrono::seconds(20);
  static auto constexpr kNoAnswerTimeout = std::chrono::milliseconds(300);

  void SetViewport(double lat, double lon)
  {
    m_api.OnViewportChanged(mercator::RectByCenterLatLonAndSizeInMeters(lat, lon, 10000.0));
  }

  static TestCity City(double lat, double lon, string const & name, uint8_t rank)
  {
    return TestCity(mercator::FromLatLon(lat, lon), name, "default", rank);
  }

  Results SearchEverywhere(string const & query, string const & locale)
  {
    std::optional<Results> found;
    m_api.SearchEverywhere({query,
                            locale,
                            {} /* timeout */,
                            false /* isCategory */,
                            [&found](Results results)
    {
      if (results.IsEndMarker())
        found = std::move(results);
    }});
    while (!found)
      TEST(m_delegate.RunOne(kTimeout), (query));
    return *found;
  }

  // Empty if no map is found.
  string FindPlaceMap(string const & query, string const & locale, Results const & results)
  {
    string found;
    m_api.FindPlaceMap(query, locale, results, [&found](storage::CountryId const & id) { found = id; });
    while (found.empty() && m_delegate.RunOne(kNoAnswerTimeout))
      ;
    return found;
  }

  // The same steps as in the app.
  string Find(string const & query, string const & locale = "es")
  {
    return FindPlaceMap(query, locale, SearchEverywhere(query, locale));
  }

  storage::Storage m_storage;
  std::unique_ptr<storage::CountryInfoGetter> m_infoGetter;
  UiDelegate m_delegate;
  SearchAPI m_api;
};

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_TestWorld)
{
  auto const algeciras = City(36.13, -5.45, "Algeciras", 123);
  auto const of = City(40.94, 40.26, "Of", 90);
  auto const toledoSpain = City(39.86, -4.02, "Toledo", 110);
  auto const toledoUsa = City(41.66, -83.55, "Toledo", 130);
  BuildWorld([&](TestMwmBuilder & builder)
  {
    builder.Add(algeciras);
    builder.Add(of);
    builder.Add(toledoSpain);
    builder.Add(toledoUsa);
  });

  string const kSevilla = "Spain_Andalusia_Sevilla";
  TEST_EQUAL(Find("puerto de Algeciras"), kSevilla, ());
  // "Of" is a town too, but a preposition is not looked up.
  TEST_EQUAL(Find("port of Algeciras", "en"), kSevilla, ());
  TEST_EQUAL(Find("Algeciras qwerty"), kSevilla, ());

  // Half-typed and misprinted names.
  TEST_EQUAL(Find("puerto de Algecir"), "", ());
  TEST_EQUAL(Find("puerto de Algesiras"), "", ());
  // No place, or it is an ordinary result.
  TEST_EQUAL(Find("restaurant"), "", ());
  TEST_EQUAL(Find("puerto de Qwertyuiop"), "", ());
  TEST_EQUAL(Find("Algeciras"), "", ());

  // An ambiguous name follows the ranking of the search.
  SetViewport(40.4, -3.7);
  TEST_EQUAL(Find("museo de Toledo").substr(0, 5), "Spain", ());
  SetViewport(41.6, -83.5);
  TEST_EQUAL(Find("museo de Toledo").substr(0, 2), "US", ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_ResultsMentionPlace)
{
  auto const toledo = City(39.86, -4.02, "Toledo", 110);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(toledo); });

  Results results;
  auto const addResult = [&results](string const & name)
  {
    Result result(m2::PointD(0, 0), name);
    result.SetType(Result::Type::LatLon);
    results.AddResultNoChecks(std::move(result));
  };

  addResult("Calle Mayor");
  TEST(!FindPlaceMap("calle Toledo", "es", results).empty(), ());

  addResult("Calle de Toledo");
  TEST_EQUAL(FindPlaceMap("calle Toledo", "es", results), "", ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_Cancelled)
{
  auto const algeciras = City(36.13, -5.45, "Algeciras", 123);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(algeciras); });

  size_t calls = 0;
  auto const onFound = [&calls](storage::CountryId const &) { ++calls; };

  // The query is changed before the answer.
  m_api.FindPlaceMap("puerto de Algeciras", "es", {}, onFound);
  m_api.CancelAllSearches();
  while (m_delegate.RunOne(kNoAnswerTimeout))
    ;
  TEST_EQUAL(calls, 0, ());

  // Only the last request is answered.
  m_api.FindPlaceMap("puerto de Algeciras", "es", {}, onFound);
  m_api.FindPlaceMap("hotel Algeciras", "es", {}, onFound);
  while (m_delegate.RunOne(kNoAnswerTimeout))
    ;
  TEST_EQUAL(calls, 1, ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_RealWorld)
{
  auto const [id, res] = m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World"));
  TEST_EQUAL(res, DataSource::RegResult::Success, ());

  string const kSevilla = "Spain_Andalusia_Sevilla";
  TEST_EQUAL(Find("puerto de Algeciras"), kSevilla, ());
  TEST_EQUAL(Find("port of Algeciras", "en"), kSevilla, ());
  TEST_EQUAL(Find("port d'Algésiras", "fr"), kSevilla, ());
  TEST_EQUAL(Find("puerto de Tarifa"), kSevilla, ());
  TEST_EQUAL(Find("estación de Algeciras"), kSevilla, ());
  TEST_EQUAL(Find("Tanger Med port", "en"), "Morocco_Rabat-Sale-Zemmour-Zaer", ());

  TEST_EQUAL(Find("restaurant", "en"), "", ());
  TEST_EQUAL(Find("gasolinera"), "", ());
  TEST_EQUAL(Find("qwrtzx plmokn"), "", ());
  TEST_EQUAL(Find("puerto de Algecir"), "", ());

  // Ordinary words that are names of towns too.
  for (string const query : {"best pizza", "nice restaurant", "nice hotel", "best hotel", "bar restaurant",
                             "restaurant near me", "hotel in the center", "best tea near me", "pizza open now"})
    TEST_EQUAL(Find(query, "en"), "", (query));
  for (string const query : {"hotel con piscina", "restaurante bar", "farmacia hoy", "restaurante en el pueblo",
                             "hotel en la isla", "hotel central", "estacion sur", "casa azul", "hotel blanco"})
    TEST_EQUAL(Find(query, "es"), "", (query));
  for (string const query : {"hotel pas cher", "hotel du centre", "restaurant sur la plage", "gare du nord"})
    TEST_EQUAL(Find(query, "fr"), "", (query));
  TEST_EQUAL(Find("port du Havre", "fr"), "France_Upper Normandy", ());
  // The place is where the query points at, and not the biggest town.
  TEST_EQUAL(Find("best hotel Tarifa", "en"), kSevilla, ());
  TEST_EQUAL(Find("nice hotel Algeciras", "en"), kSevilla, ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_CountryAndState)
{
  TEST_EQUAL(m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second,
             DataSource::RegResult::Success, ());

  // Small towns have these names too.
  TEST_EQUAL(Find("comida china", "es"), "", ());
  TEST_EQUAL(Find("restaurant lebanon", "en"), "", ());
  TEST_EQUAL(Find("restaurante peru", "es"), "", ());
  TEST_EQUAL(Find("embajada de cuba", "es"), "", ());
  TEST_EQUAL(Find("hotel california", "en"), "", ());
  TEST_EQUAL(Find("restaurante italia", "es"), "", ());
  TEST_EQUAL(Find("hotel georgia", "en"), "", ());

  // Big cities named like a country or a state.
  TEST_EQUAL(Find("hotel en Granada", "es"), "Spain_Andalusia_Granada", ());
  TEST_EQUAL(Find("hotel en Santander", "es"), "Spain_Cantabria", ());
  TEST(Find("hotel in New York", "en").starts_with("US_New York"), ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_PrepositionWins)
{
  TEST_EQUAL(m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second,
             DataSource::RegResult::Success, ());
  TEST_EQUAL(Find("hotel in Windsor London", "en"), Find("hotel in Windsor", "en"), ());
  TEST_NOT_EQUAL(Find("hotel in Windsor", "en"), "", ());
  TEST_EQUAL(Find("museo del prado madrid", "es"), "Spain_Community of Madrid", ());
}

UNIT_CLASS_TEST(PlaceMapSearchTest, PlaceMapSearch_OrdinaryResults)
{
  TEST_EQUAL(m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second,
             DataSource::RegResult::Success, ());

  auto const makeResults = [](std::vector<string> const & names)
  {
    Results results;
    for (auto const & name : names)
    {
      Result result(m2::PointD(0, 0), name);
      result.SetType(Result::Type::LatLon);
      results.AddResultNoChecks(std::move(result));
    }
    return results;
  };

  string const kSevilla = "Spain_Andalusia_Sevilla";
  auto const results = makeResults({"Pizzeria Napoli", "Hotel Central", "Calle de Algeciras", "Hotel Algeciras"});
  TEST_EQUAL(FindPlaceMap("best pizza", "en", results), "", ());
  TEST_EQUAL(FindPlaceMap("nice restaurant", "en", results), "", ());
  TEST_EQUAL(FindPlaceMap("nice view", "en", results), "", ());
  TEST_EQUAL(FindPlaceMap("hotel con piscina", "es", results), "", ());
  TEST_EQUAL(FindPlaceMap("best hotel Tarifa", "en", results), kSevilla, ());
  // Never the bigger Nice: the app doesn't offer the map if this one is downloaded.
  TEST_EQUAL(FindPlaceMap("nice hotel Algeciras", "en", results), kSevilla, ());
  // A street with the name of the town is not the port.
  TEST_EQUAL(FindPlaceMap("puerto de Algeciras", "es", makeResults({"Calle de Algeciras"})), kSevilla, ());
}
}  // namespace place_map_search_tests

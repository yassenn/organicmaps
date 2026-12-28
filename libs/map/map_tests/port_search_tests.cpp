#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_with_custom_mwms.hpp"

#include "map/everywhere_search_params.hpp"
#include "map/search_api.hpp"
#include "map/viewport_search_params.hpp"

#include "search/result.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include "indexer/classificator.hpp"

#include "platform/local_country_file.hpp"
#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include "coding/string_utf8_multilang.hpp"

#include "base/logging.hpp"
#include "base/string_utils.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <functional>
#include <future>
#include <initializer_list>
#include <iterator>
#include <memory>
#include <mutex>
#include <optional>
#include <queue>
#include <string>
#include <thread>
#include <utility>
#include <vector>

// None of these tests needs a network, so they can be run without it: "unshare -rn map_tests --filter=PortSearch.*".
namespace port_search_tests
{
using namespace generator::tests_support;
using namespace search;
using std::string;

auto constexpr kTimeout = std::chrono::seconds(60);

// Tasks of the UI are run on the test thread, like in the app.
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

  void ShowViewportSearchResults(Results::ConstIter begin, Results::ConstIter end, bool clear) override
  {
    if (clear)
      m_viewportResults.clear();
    for (; begin != end; ++begin)
      m_viewportResults.push_back(begin->GetString());
  }

  void RunOne()
  {
    std::function<void()> task;
    {
      std::unique_lock lock(m_mutex);
      TEST(m_added.wait_for(lock, kTimeout, [this] { return !m_tasks.empty(); }), ());
      task = std::move(m_tasks.front());
      m_tasks.pop();
    }
    task();
  }

  std::vector<string> m_viewportResults;

private:
  std::mutex m_mutex;
  std::condition_variable m_added;
  std::queue<std::function<void()>> m_tasks;
};

using Lines = std::vector<string>;

// "name|type|address|center" of every result.
Lines ToLines(Results const & results)
{
  Lines lines;
  for (auto const & r : results)
  {
    string line = r.GetString() + '|';
    line += r.GetResultType() == Result::Type::Feature ? classif().GetReadableObjectName(r.GetFeatureType())
                                                       : DebugPrint(r.GetResultType());
    line += '|' + r.GetAddress() + '|';
    if (r.HasPoint())
      line += DebugPrint(mercator::ToLatLon(r.GetFeatureCenter()));
    lines.push_back(std::move(line));
  }
  return lines;
}

struct Answer
{
  bool operator==(Answer const &) const = default;

  // Every call of the callback, the last one is the end of the search.
  std::vector<Lines> m_batches;
  bool m_isEnded = false;
  bool m_isCancelled = false;
};

SearchParams::OnResults MakeOnResults(std::shared_ptr<Answer> const & answer)
{
  return [answer](Results const & results)
  {
    TEST(!answer->m_isEnded, ("Results after the end."));
    answer->m_batches.push_back(ToLines(results));
    answer->m_isEnded = results.IsEndMarker();
    answer->m_isCancelled = results.IsEndedCancelled();
  };
}

TestPOI Poi(double lat, double lon, string const & name, std::initializer_list<base::StringIL> const & types)
{
  TestPOI poi(mercator::FromLatLon(lat, lon), name, "default");
  poi.SetTypes(types);
  return poi;
}

TestCity City(double lat, double lon, std::initializer_list<std::pair<char const *, char const *>> names, uint8_t rank)
{
  StringUtf8Multilang multilang;
  for (auto const & [lang, name] : names)
    multilang.AddString(lang, name);
  return TestCity(mercator::FromLatLon(lat, lon), multilang, rank);
}

class PortSearchTest : public TestWithCustomMwms
{
public:
  PortSearchTest()
    : m_infoGetter(storage::CountryInfoReader::CreateCountryInfoGetter(GetPlatform()))
    , m_api(m_dataSource, m_storage, *m_infoGetter, 1 /* numThreads */, m_delegate)
  {
    m_infoGetter->SetAffiliations(m_storage.GetAffiliations());
  }

protected:
  void SetViewport(double lat, double lon)
  {
    m_viewport = mercator::RectByCenterLatLonAndSizeInMeters(lat, lon, 10000.0);
    m_api.OnViewportChanged(m_viewport);
  }

  template <typename Fn>
  void BuildCountryAt(double lat, double lon, Fn && fn)
  {
    auto const id = m_infoGetter->GetRegionCountryId(mercator::FromLatLon(lat, lon));
    TEST(storage::IsCountryIdValid(id), (lat, lon));
    BuildCountry(id, fn);
  }

  std::shared_ptr<Answer> Start(string const & query, string const & locale)
  {
    auto answer = std::make_shared<Answer>();
    TEST(m_api.SearchEverywhere({query, locale, {} /* timeout */, false /* isCategory */, MakeOnResults(answer)}), ());
    return answer;
  }

  void Wait(Answer const & answer)
  {
    while (!answer.m_isEnded)
      m_delegate.RunOne();
  }

  Answer Find(string const & query, string const & locale)
  {
    auto const answer = Start(query, locale);
    Wait(*answer);
    TEST(!answer->m_isCancelled, (query));
    CheckBatches(answer->m_batches, query);
    return *answer;
  }

  // The list must only grow.
  static void CheckBatches(std::vector<Lines> const & batches, string const & query)
  {
    for (size_t i = 1; i < batches.size(); ++i)
    {
      TEST_LESS_OR_EQUAL(batches[i - 1].size(), batches[i].size(), (query));
      TEST(std::equal(batches[i - 1].begin(), batches[i - 1].end(), batches[i].begin()),
           (query, batches[i - 1], batches[i]));
    }
  }

  // The same search without the port.
  Answer FindOrdinary(string const & query, string const & locale)
  {
    SearchParams p;
    p.m_query = query;
    p.m_inputLocale = locale;
    p.m_mode = Mode::Everywhere;
    p.m_viewport = m_viewport;
    p.m_suggestsEnabled = p.m_needAddress = p.m_needHighlighting = true;
    auto answer = std::make_shared<Answer>();
    p.m_onResults = [this, onResults = MakeOnResults(answer)](Results const & results)
    { m_delegate.RunUITask([onResults, results] { onResults(results); }); };
    m_api.GetEngine().Search(std::move(p));
    Wait(*answer);
    return *answer;
  }

  // |port| is "name|type". All other results must be the same as without it and in the same order.
  void CheckFirst(string const & query, string const & locale, string const & port)
  {
    auto const lines = Find(query, locale).m_batches.back();
    TEST(!lines.empty(), (query));
    TEST(lines[0].starts_with(port + '|'), (query, locale, "expected:", port, "found:", lines));

    auto expected = FindOrdinary(query, locale).m_batches.back();
    std::erase(expected, lines[0]);
    TEST_EQUAL(Lines(std::next(lines.begin()), lines.end()), expected, (query, locale));
  }

  void CheckSame(string const & query, string const & locale)
  {
    TEST_EQUAL(Find(query, locale).m_batches.back(), FindOrdinary(query, locale).m_batches.back(), (query, locale));
  }

  storage::Storage m_storage;
  std::unique_ptr<storage::CountryInfoGetter> m_infoGetter;
  UiDelegate m_delegate;
  SearchAPI m_api;
  m2::RectD m_viewport;
};

string const kAlgecirasPort = "Puerto de Algeciras|landuse-industrial";
string const kBarcelonaPort = "Port de Barcelona|landuse-industrial";

// Ranks of the cities are logarithms of the population.
class PortsOfSpainTest : public PortSearchTest
{
public:
  PortsOfSpainTest()
  {
    std::vector<TestCity> const cities = {
        City(36.13, -5.45, {{"default", "Algeciras"}, {"fr", "Algésiras"}}, 123),
        City(41.39, 2.17, {{"default", "Barcelona"}, {"fr", "Barcelone"}}, 150),
        City(36.014, -5.605, {{"default", "Tarifa"}}, 103),
        City(36.53, -6.29, {{"default", "Cádiz"}, {"fr", "Cadix"}}, 123),
        City(35.889, -5.32, {{"default", "Ceuta"}}, 119), City(35.293, -2.94, {{"default", "Melilla"}}, 119),
        City(39.47, -0.376, {{"default", "València / Valencia"}, {"en", "Valencia"}, {"fr", "Valence"}}, 143),
        City(35.777, -5.804, {{"default", "طنجة"}, {"fr", "Tanger"}, {"en", "Tangier"}, {"es", "Tánger"}}, 145),
        // Its map is not on the device.
        City(43.36, -8.41, {{"default", "A Coruña"}, {"es", "La Coruña"}}, 131),
        // Bigger than the one in Spain, but far away. Its map is on the device.
        City(10.13, -64.69, {{"default", "Barcelona"}}, 156),
        City(10.65, -61.5, {{"default", "Port of Spain"}, {"es", "Puerto España"}}, 113)};
    BuildWorld([&](TestMwmBuilder & builder)
    {
      for (auto const & city : cities)
        builder.Add(city);
    });

    // Villages are only in the detailed maps.
    TestVillage const spain(mercator::FromLatLon(36.2, -5.5), "Spain", "default", 60);
    BuildCountryAt(36.13, -5.45, [&](TestMwmBuilder & builder)
    {
      for (size_t const i : {0, 2, 3})
        builder.Add(cities[i]);
      builder.Add(spain);
      builder.Add(Poi(36.135, -5.435, "Puerto de Algeciras", {{"landuse", "industrial"}}));
      builder.Add(Poi(36.12, -5.441, "Puerto Deportivo Algeciras", {{"leisure", "marina"}}));
      builder.Add(Poi(36.129, -5.451, "Puerto de Algeciras Norte", {{"highway", "bus_stop"}}));
      // Not in the town.
      builder.Add(Poi(36.4, -5.2, "Port d'Algésiras", {{"leisure", "marina"}}));
      for (size_t i = 0; i < 25; ++i)
        builder.Add(
            Poi(36.13 + 0.001 * i, -5.455, "Port of Algeciras Bar " + strings::to_string(i), {{"amenity", "bar"}}));
      builder.Add(Poi(36.009, -5.604, "Puerto de Tarifa", {{"leisure", "marina"}}));
      builder.Add(Poi(36.541, -6.281, "Puerto de Cádiz", {{"landuse", "industrial"}}));
      builder.Add(Poi(36.53, -6.29, "Port of Cadiz Cafe", {{"amenity", "cafe"}}));
      builder.Add(Poi(36.2, -5.49, "Puerto de Spain", {{"leisure", "marina"}}));
    });
    BuildCountryAt(41.39, 2.17, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[1]);
      builder.Add(Poi(41.35, 2.16, "Port de Barcelona", {{"landuse", "industrial"}}));
      builder.Add(Poi(41.375, 2.18, "Port Vell", {{"leisure", "marina"}}));
      builder.Add(Poi(41.39, 2.171, "Puerto Escondido", {{"amenity", "restaurant"}}));
      builder.Add(Poi(41.38, 2.171, "Port of Barcelona Pub", {{"amenity", "pub"}}));
      builder.Add(Poi(41.374, 2.178, "Terminal de Barcelona", {{"amenity", "ferry_terminal"}}));
    });
    BuildCountryAt(35.889, -5.32, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[4]);
      builder.Add(Poi(35.895, -5.315, "Puerto de Ceuta", {{"natural", "bay"}}));
      builder.Add(Poi(35.889, -5.319, "Estación Marítima", {{"amenity", "ferry_terminal"}}));
    });
    BuildCountryAt(35.293, -2.94, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[5]);
      builder.Add(Poi(35.293, -2.938, "Bar Puerto Melilla", {{"amenity", "bar"}}));
    });
    BuildCountryAt(39.47, -0.376, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[6]);
      builder.Add(Poi(39.44, -0.31, "Terminal Lejana", {{"amenity", "ferry_terminal"}}));
      builder.Add(Poi(39.455, -0.325, "Estació Marítima", {{"amenity", "ferry_terminal"}}));
      builder.Add(Poi(39.47, -0.375, "Bar Puerto de Valencia Centro", {{"amenity", "bar"}}));
    });
    BuildCountryAt(35.777, -5.804, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[7]);
      builder.Add(Poi(35.79, -5.808, "Tanger Ville", {{"amenity", "ferry_terminal"}}));
      builder.Add(Poi(35.885, -5.5, "Tanger Med", {{"amenity", "ferry_terminal"}}));
      builder.Add(Poi(35.885, -5.501, "Port de Tanger", {{"landuse", "industrial"}}));
    });
    BuildCountryAt(10.13, -64.69, [&](TestMwmBuilder & builder)
    {
      builder.Add(cities[9]);
      builder.Add(Poi(10.14, -64.69, "Puerto Barcelona", {{"landuse", "industrial"}}));
    });
    SetViewport(36.13, -5.45);
  }
};

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_ThreeLanguages)
{
  for (auto const & [lat, lon] : {std::pair(36.13, -5.45), {41.39, 2.17}, {40.42, -3.7}, {37.39, -5.99}})
  {
    SetViewport(lat, lon);
    CheckFirst("port of Algeciras", "en", kAlgecirasPort);
    CheckFirst("port d'Algésiras", "fr", kAlgecirasPort);
    CheckFirst("puerto de Algeciras", "es", kAlgecirasPort);
    CheckFirst("port of Barcelona", "en", kBarcelonaPort);
    CheckFirst("port de Barcelone", "fr", kBarcelonaPort);
    CheckFirst("puerto de Barcelona", "es", kBarcelonaPort);
  }
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_Forms)
{
  for (auto const query : {"port of algeciras", "PORT OF ALGECIRAS ", "harbour of Algeciras", "harbor of Algeciras",
                           "port d algesiras", "port d’Algésiras ", "port de Algeciras", "puerto de algeciras "})
    CheckFirst(query, "en", kAlgecirasPort);
  for (auto const query : {"puerto de cadiz", "puerto de Cádiz ", "port of cadiz", "port de Cadix"})
    CheckFirst(query, "es", "Puerto de Cádiz|landuse-industrial");
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_OtherTypes)
{
  CheckFirst("port of Tarifa", "en", "Puerto de Tarifa|leisure-marina");
  CheckFirst("puerto de Tarifa", "es", "Puerto de Tarifa|leisure-marina");
  CheckFirst("port of Ceuta", "en", "Puerto de Ceuta|natural-bay");
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_FerryTerminal)
{
  CheckFirst("puerto de Valencia", "es", "Estació Marítima|amenity-ferry_terminal");
  CheckFirst("port of Valencia", "en", "Estació Marítima|amenity-ferry_terminal");
  // Tanger Med is another town's port in spite of the name.
  CheckFirst("port of Tangier", "en", "Tanger Ville|amenity-ferry_terminal");
  CheckFirst("port de Tanger", "fr", "Port de Tanger|landuse-industrial");
  CheckFirst("puerto de Tánger", "es", "Tanger Ville|amenity-ferry_terminal");
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_NothingChanges)
{
  // No port, no map, a misprint, not a town, unfinished names.
  for (auto const query : {"puerto de Melilla", "port of Melilla", "puerto de La Coruña", "port of Algesira",
                           "port of Vell", "port of alge", "port of algecira", "puerto de barcel"})
    CheckSame(query, "en");
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_SameNamedTowns)
{
  // The ordinary result named exactly like the query matters more for the bigger distant town.
  for (auto const query : {"port of Barcelona", "puerto de Barcelona"})
  {
    SetViewport(41.39, 2.17);
    CheckFirst(query, "es", kBarcelonaPort);
    SetViewport(10.13, -64.69);
    CheckFirst(query, "es", "Puerto Barcelona|landuse-industrial");
  }
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_CapitalNamedLikeTheQuery)
{
  for (auto const locale : {"en", "es", "fr"})
  {
    CheckSame("port of Spain", locale);
    TEST(Find("port of Spain", locale).m_batches.back()[0].find("|place-city") != string::npos, (locale));
  }
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_PortIsFirstInEveryBatch)
{
  auto const batches = Find("port of Algeciras", "en").m_batches;
  TEST_GREATER(batches.size(), 1, ());
  TEST_GREATER(batches.back().size(), 20, ());
  for (auto const & lines : batches)
  {
    TEST(!lines.empty() && lines[0].starts_with(kAlgecirasPort), (lines));
    TEST_EQUAL(std::count_if(lines.begin(), lines.end(), [](auto const & l) { return l.starts_with(kAlgecirasPort); }),
               1, ());
  }
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_NoLookupForOtherQueries)
{
  for (auto const query : {"calle port", "bar port", "port", "port ", "port said", "port vell", "puerto real",
                           "el puerto", "hospital algeciras", "Algeciras port", "puerto algeciras"})
    CheckSame(query, "es");
  TEST_EQUAL(m_api.GetPortLookupsCount(), 0, ());

  Find("port of Algeciras", "en");
  TEST_EQUAL(m_api.GetPortLookupsCount(), 1, ());
  // Categories are searched by their types.
  auto answer = std::make_shared<Answer>();
  m_api.SearchEverywhere({"port of Algeciras", "en", {}, true /* isCategory */, MakeOnResults(answer)});
  Wait(*answer);
  TEST_EQUAL(m_api.GetPortLookupsCount(), 1, ());
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_Viewport)
{
  ViewportSearchParams params;
  params.m_query = "port of Algeciras";
  params.m_inputLocale = "en";
  bool isEnded = false;
  params.m_onCompleted = [&isEnded](Results const & results) { isEnded = isEnded || results.IsEndMarker(); };
  m_api.SearchInViewport(params);
  while (!isEnded)
    m_delegate.RunOne();
  TEST_EQUAL(m_api.GetPortLookupsCount(), 0, ());
  m_api.CancelSearch(Mode::Viewport);
}

// Keeps the only thread of the engine busy.
class BusyEngine
{
public:
  BusyEngine(Engine & engine, m2::RectD const & viewport)
  {
    SearchParams p;
    p.m_query = "bar ";
    p.m_inputLocale = "en";
    p.m_viewport = viewport;
    p.m_onStarted = [released = m_release.get_future().share()] { released.wait(); };
    p.m_onResults = [](Results const &) {};
    engine.Search(std::move(p));
  }

  void Release() { m_release.set_value(); }

private:
  std::promise<void> m_release;
};

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_Cancelled)
{
  auto const expected = FindOrdinary("bar port", "en");
  {
    BusyEngine busy(m_api.GetEngine(), m_viewport);
    auto const old = Start("port of Algeciras", "en");
    // The next keystroke.
    auto const other = Start("bar port", "en");
    busy.Release();
    Wait(*other);
    TEST(old->m_isEnded && old->m_isCancelled, ());
    TEST_EQUAL(old->m_batches, std::vector<Lines>(1), ());
    TEST(*other == expected, (other->m_batches));
  }
  {
    BusyEngine busy(m_api.GetEngine(), m_viewport);
    auto const old = Start("port of Barcelona", "en");
    auto const other = Start("port of Algeciras", "en");
    busy.Release();
    Wait(*other);
    TEST(old->m_isEnded && old->m_isCancelled, ());
    TEST_EQUAL(old->m_batches, std::vector<Lines>(1), ());
    TEST(other->m_batches.back()[0].starts_with(kAlgecirasPort), (other->m_batches));
  }
  {
    BusyEngine busy(m_api.GetEngine(), m_viewport);
    auto const old = Start("port of Barcelona", "en");
    m_api.CancelAllSearches();
    busy.Release();
    Wait(*old);
    TEST(old->m_isCancelled, ());
    TEST_EQUAL(old->m_batches, std::vector<Lines>(1), ());
  }
  // Cancelled at any moment, also in the middle of the lookup: nothing of it is in the next list.
  for (size_t i = 0; i < 40; ++i)
  {
    auto const old = Start("port of Barcelona", "en");
    std::this_thread::sleep_for(std::chrono::microseconds(250 * i));
    auto const other = Start("bar port", "en");
    Wait(*other);
    TEST(old->m_isEnded, ());
    CheckBatches(old->m_batches, "port of Barcelona");
    TEST(*other == expected, (i, other->m_batches));
  }
}

// Cancelled between and during the searches of one request.
UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_SequenceIsCancelled)
{
  std::weak_ptr<ProcessorHandle> handle;
  std::promise<void> started;
  std::promise<void> ended;
  std::vector<bool> cancelled;
  auto const run = [&, canStart = started.get_future().share()]() -> std::optional<SearchParams>
  {
    canStart.wait();
    if (cancelled.size() == 3)
    {
      ended.set_value();
      return {};
    }
    if (cancelled.size() == 1)
      handle.lock()->Cancel();

    SearchParams p;
    p.m_query = "bar ";
    p.m_inputLocale = "en";
    p.m_viewport = m_viewport;
    p.m_onResults = [&cancelled](Results const & results)
    {
      if (results.IsEndMarker())
        cancelled.push_back(results.IsEndedCancelled());
    };
    return p;
  };
  handle = m_api.GetEngine().SearchSequence(run);
  started.set_value();
  ended.get_future().wait();
  TEST_EQUAL(cancelled, std::vector<bool>({false, true, true}), ());
}

// The search waits for the first viewport.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_DelayedUntilViewport)
{
  auto const tarifa = City(36.014, -5.605, {{"default", "Tarifa"}}, 103);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(tarifa); });
  BuildCountryAt(36.014, -5.605, [&](TestMwmBuilder & builder)
  {
    builder.Add(tarifa);
    builder.Add(Poi(36.009, -5.604, "Puerto de Tarifa", {{"leisure", "marina"}}));
  });
  auto const answer = Start("port of Tarifa", "en");
  SetViewport(36.014, -5.605);
  Wait(*answer);
  auto const & lines = answer->m_batches.back();
  TEST(!lines.empty() && lines[0].starts_with("Puerto de Tarifa|leisure-marina"), (lines));
}

// Ordinary results named exactly like the query.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_ExactNames)
{
  auto const malaga = City(36.72, -4.42, {{"default", "Málaga"}}, 139);
  TestVillage const soller(mercator::FromLatLon(39.766, 2.715), "Sóller", "default", 99);
  TestVillage const portSoller(mercator::FromLatLon(39.795, 2.694), "Port de Sóller", "default", 80);
  TestVillage const lobo(mercator::FromLatLon(36.8, -4.6), "El Lobo", "default", 60);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(malaga); });
  BuildCountryAt(36.72, -4.42, [&](TestMwmBuilder & builder)
  {
    builder.Add(malaga);
    builder.Add(lobo);
    builder.Add(Poi(36.71, -4.415, "Puerto de Málaga", {{"landuse", "industrial"}}));
    builder.Add(Poi(36.9, -4.3, "Puerto de Málaga", {{"mountain_pass"}}));
    // A pass, while the lookup finds the marina.
    builder.Add(Poi(36.81, -4.61, "Puerto del Lobo", {{"leisure", "marina"}}));
    builder.Add(Poi(36.85, -4.5, "Puerto de Lobo", {{"mountain_pass"}}));
  });
  BuildCountryAt(39.766, 2.715, [&](TestMwmBuilder & builder)
  {
    builder.Add(soller);
    builder.Add(portSoller);
    builder.Add(Poi(39.796, 2.692, "Port de Sóller", {{"leisure", "marina"}}));
  });

  SetViewport(36.72, -4.42);
  CheckFirst("puerto de Málaga", "es", "Puerto de Málaga|landuse-industrial");
  CheckSame("puerto de Lobo", "es");

  SetViewport(39.766, 2.715);
  CheckSame("port de Sóller", "fr");
  TEST(Find("port de Sóller", "fr").m_batches.back()[0].starts_with("Port de Sóller|place-village"), ());
}

// Writes the results of the queries from the file SCAR_PORT_QUERIES ("locale<tab>lat<tab>lon<tab>query" lines) on the
// maps from the folder SCAR_MAPS to the file SCAR_PORT_OUT. Used to compare versions of the search.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_ListsOnRealMaps)
{
  char const * maps = std::getenv("SCAR_MAPS");
  char const * queries = std::getenv("SCAR_PORT_QUERIES");
  char const * out = std::getenv("SCAR_PORT_OUT");
  if (!maps || !queries || !out)
    return;

  TEST_EQUAL(m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second,
             MwmSet::RegResult::Success, ());
  for (auto const & entry : std::filesystem::directory_iterator(maps))
  {
    if (entry.path().extension() != ".mwm")
      continue;
    platform::LocalCountryFile file(maps, platform::CountryFile(entry.path().stem().string()), 260714);
    file.SyncWithDisk();
    TEST(m_dataSource.RegisterMap(file).second == MwmSet::RegResult::Success, (entry.path().string()));
  }
  m_api.InitAfterWorldLoaded();

  std::ifstream input(queries);
  std::ofstream output(out);
  string line;
  while (std::getline(input, line))
  {
    std::vector<string> fields;
    strings::Tokenize(line, "\t", [&fields](std::string_view s) { fields.emplace_back(s); });
    TEST_EQUAL(fields.size(), 4, (line));
    double lat, lon;
    TEST(strings::to_double(fields[1], lat) && strings::to_double(fields[2], lon), (line));
    SetViewport(lat, lon);

    base::Timer timer;
    auto const answer = Start(fields[3], fields[0]);
    std::optional<double> firstMs;
    while (!answer->m_isEnded)
    {
      m_delegate.RunOne();
      if (!firstMs && !answer->m_batches.empty())
        firstMs = timer.ElapsedSeconds() * 1000.0;
    }
    output << "# " << line << '\t' << *firstMs << '\t' << timer.ElapsedSeconds() * 1000.0 << '\t'
           << answer->m_batches.size() << '\n';
    CheckBatches(answer->m_batches, fields[3]);
    for (auto const & result : answer->m_batches.back())
      output << result << '\n';
  }
}
}  // namespace port_search_tests

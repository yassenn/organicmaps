#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_with_custom_mwms.hpp"

#include "map/everywhere_search_params.hpp"
#include "map/search_api.hpp"
#include "map/viewport_search_params.hpp"

#include "search/port_phrase_search.hpp"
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

  // Lookup of the port of |town| without the engine's queue. |m_results| is what the user gets.
  struct Lookup
  {
    Engine::NextSearch m_next;
    std::shared_ptr<Results> m_results = std::make_shared<Results>();
  };

  Lookup MakeLookup(string const & query, SearchParams::TimeDurationT maxTime = kMaxPortLookupTime)
  {
    SearchParams p;
    p.m_query = query;
    p.m_inputLocale = "es";
    p.m_viewport = m_viewport;
    Lookup lookup;
    p.m_onResults = [res = lookup.m_results](Results const & results) { *res = results; };
    lookup.m_next = MakePortSearch(m_dataSource, *m_infoGetter, GetPortTown(query), std::move(p), maxTime);
    return lookup;
  }

  // Runs one search till its end.
  Results Run(Engine::SequenceSearch params)
  {
    std::promise<void> ended;
    Results res;
    params.m_onResults = [&, onResults = params.m_onResults](Results const & results)
    {
      onResults(results);
      if (!results.IsEndMarker())
        return;
      res = results;
      ended.set_value();
    };
    std::optional<Engine::SequenceSearch> next = std::move(params);
    m_api.GetEngine().SearchSequence([&next] { return std::exchange(next, {}); });
    ended.get_future().wait();
    // The search thread has finished with |next| after this one.
    std::promise<void> finished;
    m_api.GetEngine().SearchSequence([&finished]() -> std::optional<Engine::SequenceSearch>
    {
      finished.set_value();
      return {};
    });
    finished.get_future().wait();
    return res;
  }

  // Runs the lookup, returns the ordinary search that must be the next.
  SearchParams RunLookup(Lookup const & lookup, string const & query, size_t & count)
  {
    for (count = 0;; ++count)
    {
      auto params = lookup.m_next();
      TEST(params, (query));
      if (params->m_query == query && !params->m_onlyFeature.IsValid())
        return *params;
      Run(*params);
    }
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
      // Nearer, but not a port.
      builder.Add(Poi(39.462, -0.34, "Mundo Marino Catamaranes", {{"amenity", "ferry_terminal"}}));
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
  for (auto const query :
       {"puerto de Melilla", "port of Melilla", "puerto de La Coruña", "port of Algesira", "port of Vell",
        "port of alge", "port of algecira", "puerto de barcel", "puerto de Algeciras a Barcelona"})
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
  auto const run = [&, canStart = started.get_future().share()]() -> std::optional<Engine::SequenceSearch>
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

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_LookupsOfUnfinishedNames)
{
  // The World map is enough to know that it is a beginning of a town's name or two towns.
  for (auto const & [query, expected] : {std::pair("puerto de alge", 2),
                                         {"puerto de Algeciras a Barcelona", 1},
                                         {"puerto de Algeciras", 2},
                                         {"puerto de Vell", 3},
                                         {"puerto de alge ", 2}})
  {
    auto const lookup = MakeLookup(query);
    size_t count = 0;
    RunLookup(lookup, query, count);
    TEST_EQUAL(count, expected, (query));
  }
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_LookupTimeout)
{
  string const query = "puerto de Algeciras";
  auto constexpr kMaxTime = std::chrono::milliseconds(200);
  auto const lookup = MakeLookup(query, kMaxTime);

  auto params = lookup.m_next();
  TEST(params && params->m_query != query, ());
  TEST_LESS_OR_EQUAL(params->m_timeout, kMaxTime, ());
  std::this_thread::sleep_for(kMaxTime);
  Run(*params);

  params = lookup.m_next();
  TEST(params && params->m_query == query && !params->m_onlyFeature.IsValid(), ());
  TEST(params->m_timeout == SearchParams::kDefaultTimeout, ());
  auto const ordinary = Run(*params);
  TEST_EQUAL(ToLines(*lookup.m_results), ToLines(ordinary), ());
  TEST(!lookup.m_next(), ());
}

// The time is over when the search of the town has just started.
UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_TimeoutDuringSearch)
{
  string const query = "puerto de Algeciras";
  auto const lookup = MakeLookup(query);
  auto params = lookup.m_next();
  TEST(params, ());
  params->m_onStarted = [timeout = params->m_timeout] { std::this_thread::sleep_for(timeout); };
  Run(*params);

  params = lookup.m_next();
  TEST(params && params->m_query == query && !params->m_onlyFeature.IsValid(), ());
  auto const ordinary = Run(*params);
  TEST_EQUAL(ToLines(*lookup.m_results), ToLines(ordinary), ());
}

class SlowInfoGetter : public storage::CountryInfoGetterForTesting
{
public:
  SlowInfoGetter(storage::CountryDef const & country, SearchParams::TimeDurationT delay)
    : storage::CountryInfoGetterForTesting({country})
    , m_delay(delay)
  {}

protected:
  bool BelongsToRegion(m2::PointD const & pt, RegionId id) const override
  {
    std::this_thread::sleep_for(m_delay);
    return storage::CountryInfoGetterForTesting::BelongsToRegion(pt, id);
  }

private:
  SearchParams::TimeDurationT const m_delay;
};

// The time is over after the town is found, before its port is read from the index.
UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_TimeoutDuringIndexRead)
{
  auto const center = mercator::FromLatLon(36.13, -5.45);
  storage::CountryDef const country(m_infoGetter->GetRegionCountryId(center),
                                    m2::RectD(center - m2::PointD(1, 1), center + m2::PointD(1, 1)));
  auto const isPortFound = [&](SearchParams::TimeDurationT delay, SearchParams::TimeDurationT maxTime)
  {
    SlowInfoGetter const infoGetter(country, delay);
    SearchParams p;
    p.m_query = "puerto de Algeciras";
    p.m_inputLocale = "es";
    p.m_viewport = m_viewport;
    p.m_onResults = [](Results const &) {};
    auto const next = MakePortSearch(m_dataSource, infoGetter, GetPortTown(p.m_query), p, maxTime);
    Run(*next());
    return next()->m_onlyFeature.IsValid();
  };
  TEST(isPortFound(std::chrono::seconds(0), std::chrono::minutes(1)), ());
  TEST(!isPortFound(std::chrono::seconds(1), std::chrono::seconds(1)), ());
}

UNIT_CLASS_TEST(PortsOfSpainTest, PortSearch_ViewportIsAdjusted)
{
  auto const lookup = MakeLookup("port of Algeciras");
  size_t count = 0;
  Run(RunLookup(lookup, "port of Algeciras", count));
  auto const & results = *lookup.m_results;
  TEST_GREATER(results.GetCount(), 1, ());
  TEST_EQUAL(results[0].GetString(), "Puerto de Algeciras", ());
  TEST_EQUAL(results[0].GetErrorsMade().m_errorsMade, 0, ());

  m2::AnyRectD viewport(mercator::RectByCenterLatLonAndSizeInMeters(40.42, -3.7, 10000.0));
  TEST(AdjustViewportToSearchResults(results, viewport), ());
  TEST(viewport.IsPointInside(results[0].GetFeatureCenter()), ());
}

UNIT_CLASS_TEST(PortSearchTest, PortSearch_MaxNumResults)
{
  auto const tarifa = City(36.014, -5.605, {{"default", "Tarifa"}}, 103);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(tarifa); });
  BuildCountryAt(36.014, -5.605, [&](TestMwmBuilder & builder)
  {
    builder.Add(tarifa);
    builder.Add(Poi(36.009, -5.604, "Puerto Tarifa", {{"leisure", "marina"}}));
    for (size_t i = 0; i < 60; ++i)
      builder.Add(
          Poi(36.013 + 0.0005 * i, -5.605, "Port of Tarifa Bar " + strings::to_string(i), {{"amenity", "bar"}}));
  });
  SetViewport(36.014, -5.605);

  auto ordinary = FindOrdinary("port of Tarifa", "en").m_batches.back();
  TEST_EQUAL(ordinary.size(), SearchParams::kDefaultNumResultsEverywhere, ());
  // Batches are checked in Find().
  auto lines = Find("port of Tarifa", "en").m_batches.back();
  TEST_EQUAL(lines.size(), SearchParams::kDefaultNumResultsEverywhere, ());
  TEST(lines[0].starts_with("Puerto Tarifa|leisure-marina"), (lines));
  std::erase(ordinary, lines[0]);
  lines.erase(lines.begin());
  ordinary.resize(lines.size());
  TEST_EQUAL(lines, ordinary, ());
}

// The suggestions are counted too.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_MaxNumResultsWithSuggests)
{
  auto const tarifa = City(36.014, -5.605, {{"default", "Tarifa"}}, 103);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(tarifa); });
  BuildCountryAt(36.014, -5.605, [&](TestMwmBuilder & builder)
  {
    builder.Add(tarifa);
    builder.Add(Poi(36.009, -5.604, "Puerto Tarifa", {{"leisure", "marina"}}));
    for (size_t i = 0; i < 60; ++i)
    {
      double const lat = 36.013 + 0.0005 * i;
      auto const number = strings::to_string(i);
      builder.Add(Poi(lat, -5.605, "Port of Tarifa Bar " + number, {{"amenity", "bar"}}));
      builder.Add(TestStreet({mercator::FromLatLon(lat, -5.606), mercator::FromLatLon(lat, -5.607)},
                             "Port of Tarifana " + number, "default"));
    }
  });
  SetViewport(36.014, -5.605);

  auto const ordinary = FindOrdinary("port of Tarifa", "en").m_batches.back();
  auto const isSuggest = [](string const & line) { return line.find("|SuggestFromFeature|") != string::npos; };
  size_t const suggestsCount = std::count_if(ordinary.begin(), ordinary.end(), isSuggest);
  TEST_GREATER(suggestsCount, 0, (ordinary));

  auto const answer = Start("port of Tarifa", "en");
  Wait(*answer);
  auto const & lines = answer->m_batches.back();
  TEST_EQUAL(lines.size(), std::max(ordinary.size(), SearchParams::kDefaultNumResultsEverywhere), ());
  TEST(std::equal(ordinary.begin(), ordinary.begin() + suggestsCount, lines.begin()), (lines));
  TEST(lines[suggestsCount].starts_with("Puerto Tarifa|leisure-marina"), (lines));
}

// There are many bigger towns with names that start like the whole name of this one.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_ShortNameOfTown)
{
  std::vector<TestCity> cities;
  for (auto const name :
       {"Barcelona", "Bari", "Barnaul", "Barakaldo", "Barinas", "Barletta", "Barranquilla", "Barreiro", "Barnsley",
        "Bareilly", "Barueri", "Bardejov", "Barcelos", "Barysaw", "Barquisimeto"})
    cities.push_back(City(40.0 + 0.1 * cities.size(), -3.7, {{"default", name}}, 140));
  auto const bar = City(36.13, -5.45, {{"default", "Bar"}}, 95);
  BuildWorld([&](TestMwmBuilder & builder)
  {
    for (auto const & city : cities)
      builder.Add(city);
    builder.Add(bar);
  });
  BuildCountryAt(36.13, -5.45, [&](TestMwmBuilder & builder)
  {
    builder.Add(bar);
    builder.Add(Poi(36.13, -5.44, "Port Bar", {{"leisure", "marina"}}));
    builder.Add(Poi(36.13, -5.45, "Port of Bar Cafe", {{"amenity", "cafe"}}));
  });
  SetViewport(40.42, -3.7);
  for (auto const query : {"port of Bar", "port of Bar "})
    CheckFirst(query, "en", "Port Bar|leisure-marina");
}

// The name of the village looks like a route.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_VillageNamedLikeRoute)
{
  auto const cala = City(36.7, -5.0, {{"default", "Cala"}}, 130);
  TestVillage const village(mercator::FromLatLon(36.13, -5.45), "Cala a Mare", "default", 60);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(cala); });
  BuildCountryAt(36.13, -5.45, [&](TestMwmBuilder & builder)
  {
    builder.Add(village);
    builder.Add(Poi(36.13, -5.44, "Porto Cala a Mare", {{"leisure", "marina"}}));
    builder.Add(Poi(36.13, -5.45, "Bar Puerto de Cala a Mare", {{"amenity", "bar"}}));
  });
  SetViewport(36.13, -5.45);
  CheckFirst("puerto de Cala a Mare ", "es", "Porto Cala a Mare|leisure-marina");
}

// Without a named port only a terminal with a suitable name is taken, not every stop of a city boat.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_NamesOfFerryTerminals)
{
  struct Case
  {
    char const * m_town;
    char const * m_terminal;
    bool m_isPort;
  };
  std::vector<Case> const cases = {{"Alfara", "Pío Baroja plaza", false},
                                   {"Bermeo", "Mundo Marino Catamaranes", false},
                                   {"Carboneras", "Carbonerasko geltokia", false},
                                   {"Denia", "Denia", true},
                                   {"El Hierro", "Ferry Hierro - La Gomera", true},
                                   {"Formentera", "Terminal portuaria", true},
                                   {"Getaria", "FRS Terminal", true},
                                   {"Huelva", "Gare Maritime", true},
                                   {"Ibiza", "Estación Marítima", true},
                                   {"Jandia", "Harbour ferries", true}};
  auto const getCenter = [](size_t i) { return ms::LatLon(37.1 + 0.1 * (i / 5), -5.9 + 0.1 * (i % 5)); };
  auto const addTowns = [&](TestMwmBuilder & builder)
  {
    for (size_t i = 0; i < cases.size(); ++i)
    {
      auto const center = getCenter(i);
      builder.Add(City(center.m_lat, center.m_lon, {{"default", cases[i].m_town}}, 100));
    }
  };
  BuildWorld(addTowns);
  BuildCountryAt(37.1, -5.9, [&](TestMwmBuilder & builder)
  {
    addTowns(builder);
    for (size_t i = 0; i < cases.size(); ++i)
    {
      auto const center = getCenter(i);
      builder.Add(Poi(center.m_lat + 0.001, center.m_lon, cases[i].m_terminal, {{"amenity", "ferry_terminal"}}));
      builder.Add(
          Poi(center.m_lat, center.m_lon + 0.001, string("Port of ") + cases[i].m_town + " Bar", {{"amenity", "bar"}}));
    }
  });
  SetViewport(37.1, -5.9);
  for (auto const & [town, terminal, isPort] : cases)
  {
    auto const query = string("port of ") + town;
    if (isPort)
      CheckFirst(query, "en", string(terminal) + "|amenity-ferry_terminal");
    else
      CheckSame(query, "en");
  }
}

// The best town has no map: a smaller one with the same name must not replace it.
UNIT_CLASS_TEST(PortSearchTest, PortSearch_NamesakeWithoutMap)
{
  auto const big = City(43.46, -3.81, {{"default", "Santander"}}, 126);
  TestVillage const small(mercator::FromLatLon(36.2, -5.5), "Santander", "default", 60);
  BuildWorld([&](TestMwmBuilder & builder) { builder.Add(big); });
  BuildCountryAt(36.2, -5.5, [&](TestMwmBuilder & builder)
  {
    builder.Add(small);
    builder.Add(Poi(36.2, -5.49, "Puerto Santander", {{"leisure", "marina"}}));
    builder.Add(Poi(36.2, -5.5, "Puerto de Santander Bar", {{"amenity", "bar"}}));
  });
  SetViewport(36.13, -5.45);
  CheckSame("puerto de Santander", "es");
}

UNIT_CLASS_TEST(PortSearchTest, PortSearch_Articles)
{
  auto const selva = City(42.0, 2.8, {{"default", "La Selva"}}, 90);
  auto const santaMaria = City(36.3, -5.7, {{"default", "Santa María"}}, 90);
  auto const elPuerto = City(36.6, -6.23, {{"default", "El Puerto de Santa María"}}, 119);
  auto const elPort = City(42.336, 3.2, {{"default", "El Port de la Selva"}}, 80);
  TestVillage const grove(mercator::FromLatLon(42.49, -8.86), "O Grove", "default", 95);
  TestVillage const grado(mercator::FromLatLon(39.47, -0.376), "El Grado", "default", 60);
  BuildWorld([&](TestMwmBuilder & builder)
  {
    for (auto const & city : {selva, santaMaria, elPuerto, elPort})
      builder.Add(city);
  });
  BuildCountryAt(36.3, -5.7, [&](TestMwmBuilder & builder)
  {
    builder.Add(santaMaria);
    builder.Add(elPuerto);
    builder.Add(Poi(36.301, -5.701, "Puerto Santa María", {{"leisure", "marina"}}));
  });
  BuildCountryAt(39.47, -0.376, [&](TestMwmBuilder & builder)
  {
    builder.Add(grado);
    builder.Add(Poi(39.475, -0.37, "Puerto del Grado", {{"leisure", "marina"}}));
    builder.Add(Poi(39.47, -0.375, "Bar Puerto de Grado", {{"amenity", "bar"}}));
  });
  BuildCountryAt(42.0, 2.8, [&](TestMwmBuilder & builder)
  {
    builder.Add(selva);
    builder.Add(elPort);
    builder.Add(Poi(42.001, 2.801, "Port La Selva", {{"leisure", "marina"}}));
  });
  BuildCountryAt(42.49, -8.86, [&](TestMwmBuilder & builder)
  {
    builder.Add(grove);
    builder.Add(Poi(42.495, -8.86, "Porto do Grove", {{"leisure", "marina"}}));
    builder.Add(Poi(42.49, -8.861, "Bar Puerto de Grove", {{"amenity", "bar"}}));
  });

  // The article of the town is joined with the preposition in the name of its port.
  SetViewport(39.47, -0.376);
  for (auto const query : {"puerto de Grado", "port of Grado", "puerto de El Grado"})
    CheckFirst(query, "es", "Puerto del Grado|leisure-marina");
  SetViewport(42.49, -8.86);
  for (auto const query : {"puerto de Grove", "port of O Grove"})
    CheckFirst(query, "es", "Porto do Grove|leisure-marina");

  // These are names of towns.
  SetViewport(36.3, -5.7);
  CheckSame("puerto de Santa María", "es");
  CheckFirst("port of Santa María", "es", "Puerto Santa María|leisure-marina");
  SetViewport(42.0, 2.8);
  CheckSame("port de la Selva", "es");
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
    builder.Add(Poi(36.721, -4.421, "Port of Málaga", {{"highway", "bus_stop"}}));
    builder.Add(Poi(36.722, -4.421, "Port of Málaga", {{"shop", "gift"}}));
    builder.Add(TestStreet({mercator::FromLatLon(36.72, -4.42), mercator::FromLatLon(36.721, -4.42)}, "Port of Málaga",
                           "default"));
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
  // The pass has this name.
  CheckSame("puerto de Málaga", "es");
  CheckSame("puerto de Lobo", "es");
  // It is found by the lookup.
  CheckFirst("port of Lobo", "es", "Puerto del Lobo|leisure-marina");
  // The bus stop, the shop and the street don't matter.
  CheckFirst("port of Málaga", "es", "Puerto de Málaga|landuse-industrial");

  for (bool const isPassFirst : {true, false})
  {
    string const query = "puerto de Málaga";
    auto const lookup = MakeLookup(query);
    size_t count = 0;
    auto const params = RunLookup(lookup, query, count);
    auto ordinary = params;
    ordinary.m_onResults = [](Results const &) {};
    std::vector<Result> exact;
    for (auto const & result : Run(ordinary))
      if (result.GetString() == "Puerto de Málaga")
        exact.push_back(result);
    TEST_EQUAL(exact.size(), 2, ());
    auto const pass = classif().GetTypeByPath({"mountain_pass"});
    if ((exact[0].GetFeatureType() == pass) != isPassFirst)
      std::swap(exact[0], exact[1]);
    Results results;
    for (auto const & result : exact)
      results.AddResultNoChecks(Result(result));
    results.SetEndMarker(false /* isCancelled */);
    params.m_onResults(results);
    TEST_EQUAL(ToLines(*lookup.m_results), ToLines(results), ());
  }

  SetViewport(39.766, 2.715);
  CheckSame("port de Sóller", "fr");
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
           << answer->m_batches.size() << '\t' << m_api.GetPortLookupsCount() << '\n';
    for (auto const & result : answer->m_batches.back())
      output << result << '\n';
  }
}
}  // namespace port_search_tests

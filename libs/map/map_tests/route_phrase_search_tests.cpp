#include "testing/testing.hpp"

#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_with_custom_mwms.hpp"

#include "map/everywhere_search_params.hpp"
#include "map/framework.hpp"
#include "map/search_api.hpp"

#include "search/result.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/routing_helpers.hpp"
#include "storage/storage.hpp"

#include "platform/gui_thread.hpp"
#include "platform/local_country_file.hpp"
#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/timer.hpp"

#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <filesystem>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <queue>
#include <string>
#include <utility>
#include <vector>

// None of these tests needs a network, so they can be run without it: "unshare -rn map_tests --filter=.*RoutePhrase.*".
namespace route_phrase_search_tests
{
using namespace generator::tests_support;
using namespace search;
using std::string;

// Tasks of the UI are run on the test thread, like in the app.
class Tasks
{
public:
  void Push(std::function<void()> fn)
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

class UiDelegate : public SearchAPI::Delegate
{
public:
  void RunUITask(std::function<void()> fn) override { m_tasks.Push(std::move(fn)); }

  Tasks m_tasks;
};

auto constexpr kTimeout = std::chrono::seconds(60);
auto constexpr kNoAnswerTimeout = std::chrono::milliseconds(300);

std::vector<string> GetOrdinaryResults(SearchAPI & api, Tasks & tasks, string const & query, string const & locale)
{
  std::optional<std::vector<string>> found;
  api.SearchEverywhere({query,
                        locale,
                        {} /* timeout */,
                        false /* isCategory */,
                        [&found](Results results)
  {
    if (!results.IsEndMarker())
      return;
    found.emplace();
    for (auto const & result : results)
      found->push_back(result.GetString() + '|' + result.GetAddress() + '|' + DebugPrint(result.GetResultType()) + '|' +
                       (result.HasPoint() ? DebugPrint(result.GetFeatureCenter()) : ""));
  }});
  while (!found)
    TEST(tasks.RunOne(kTimeout), (query));
  return *found;
}

string ToString(std::optional<PhraseRoute> const & route)
{
  if (!route)
    return "none";
  return route->m_from.m_name + " (" + route->m_from.m_countryId + ") - " + route->m_to.m_name + " (" +
         route->m_to.m_countryId + ')';
}

class RoutePhraseTest : public TestWithCustomMwms
{
public:
  RoutePhraseTest()
    : m_infoGetter(storage::CountryInfoReader::CreateCountryInfoGetter(GetPlatform()))
    , m_api(m_dataSource, m_storage, *m_infoGetter, 1 /* numThreads */, m_delegate)
  {
    m_infoGetter->SetAffiliations(m_storage.GetAffiliations());
    // Barcelona.
    SetViewport(41.4, 2.17);
  }

protected:
  void SetViewport(double lat, double lon)
  {
    m_api.OnViewportChanged(mercator::RectByCenterLatLonAndSizeInMeters(lat, lon, 10000.0));
  }

  void RegisterWorld()
  {
    TEST_EQUAL(m_dataSource.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second,
               DataSource::RegResult::Success, ());
  }

  static TestCity City(double lat, double lon, string const & name, uint8_t rank)
  {
    return TestCity(mercator::FromLatLon(lat, lon), name, "default", rank);
  }

  // Empty if |query| is not a phrase, "none" if the places are not found.
  string Find(string const & query, string const & locale = "es")
  {
    std::optional<string> found;
    if (!m_api.FindPhraseRoute(query, locale,
                               [&found](std::optional<PhraseRoute> const & route) { found = ToString(route); }))
      return {};
    while (!found)
      TEST(m_delegate.m_tasks.RunOne(kTimeout), (query));
    return *found;
  }

  storage::Storage m_storage;
  std::unique_ptr<storage::CountryInfoGetter> m_infoGetter;
  UiDelegate m_delegate;
  SearchAPI m_api;
};

string const kTerrassaAlgeciras =
    "Terrassa (Spain_Catalonia_Provincia de Barcelona) - Algeciras (Spain_Andalusia_Sevilla)";

UNIT_CLASS_TEST(RoutePhraseTest, RoutePhrase_TestWorld)
{
  auto const terrassa = City(41.56, 2.01, "Terrassa", 129);
  auto const algeciras = City(36.13, -5.45, "Algeciras", 123);
  auto const coruna = City(43.37, -8.41, "A Coruña", 131);
  auto const vigo = City(42.23, -8.71, "Vigo", 132);
  auto const vic = City(41.93, 2.25, "Vic", 112);
  auto const victoriaVe = City(10.23, -67.33, "La Victoria", 124);
  BuildWorld([&](TestMwmBuilder & builder)
  {
    for (auto const & city : {terrassa, algeciras, coruna, vigo, vic, victoriaVe})
      builder.Add(city);
  });
  // A village is only in the detailed map.
  TestVillage const mura(mercator::FromLatLon(41.7, 1.97), "Mura", "default", 60);
  // Has a big namesake far away.
  TestVillage const victoria(mercator::FromLatLon(41.8, 1.9), "La Victoria", "default", 80);
  BuildCountry("Spain_Catalonia_Provincia de Barcelona", [&](TestMwmBuilder & builder)
  {
    builder.Add(mura);
    builder.Add(victoria);
  });

  for (auto const query : {"Terrassa to Algeciras", "from terrassa to ALGECIRAS ", "de Terrassa a Algeciras",
                           "desde Terrassa hasta Algeciras", "Terrassa -> Algeciras", "Terrassa a Algec"})
    TEST_EQUAL(Find(query), kTerrassaAlgeciras, (query));

  string const galicia = "A Coruña (Spain_Galicia_North) - Vigo (Spain_Galicia_South)";
  TEST_EQUAL(Find("A Coruña to Vigo"), galicia, ());
  TEST_EQUAL(Find("de A Coruña a Vigo"), galicia, ());
  TEST_EQUAL(Find("coruña a vigo"), galicia, ());
  TEST_EQUAL(Find("Vigo a A Coruña"), "Vigo (Spain_Galicia_South) - A Coruña (Spain_Galicia_North)", ());
  TEST_EQUAL(Find("Terrassa to Mura"),
             "Terrassa (Spain_Catalonia_Provincia de Barcelona) - Mura (Spain_Catalonia_Provincia de Barcelona)", ());

  TEST_EQUAL(Find("Terrassa to La Victoria"),
             "Terrassa (Spain_Catalonia_Provincia de Barcelona) - La Victoria (Spain_Catalonia_Provincia de Barcelona)",
             ());

  // Not a phrase.
  for (auto const query : {"A Coruña", "calle a", "Terrassa", "Terrassa to", ""})
    TEST_EQUAL(Find(query), "", (query));
  // Not towns, the same one, an unfinished first one, a misprint.
  for (auto const query : {"Stairway to heaven", "Terrassa to Terrassa", "Terrassa to heaven", "heaven to Terrassa",
                           "Terra to Algeciras", "Terrassa to Algec ", "Terrassa to Algesiras", "Terrassa to Al"})
    TEST_EQUAL(Find(query), "none", (query));
}

UNIT_CLASS_TEST(RoutePhraseTest, RoutePhrase_Cancelled)
{
  RegisterWorld();

  size_t calls = 0;
  auto const onEnd = [&calls](std::optional<PhraseRoute> const &) { ++calls; };
  auto const runAll = [this]
  {
    while (m_delegate.m_tasks.RunOne(kNoAnswerTimeout))
      ;
  };

  // The query is changed before the answer.
  TEST(m_api.FindPhraseRoute("Terrassa to Algeciras", "es", onEnd), ());
  m_api.CancelAllSearches();
  runAll();
  TEST_EQUAL(calls, 0, ());

  // In the middle of the request, when its first answer is already waiting.
  TEST(m_api.FindPhraseRoute("Terrassa to Algeciras", "es", onEnd), ());
  TEST(m_delegate.m_tasks.RunOne(kTimeout), ());
  m_api.CancelAllSearches();
  runAll();
  TEST_EQUAL(calls, 0, ());

  // Only the last request is answered.
  TEST(m_api.FindPhraseRoute("Terrassa to Algeciras", "es", onEnd), ());
  TEST(m_api.FindPhraseRoute("Terrassa to Algecira", "es", onEnd), ());
  runAll();
  TEST_EQUAL(calls, 1, ());

  // Not a phrase cancels the previous one too.
  TEST(m_api.FindPhraseRoute("Terrassa to Algeciras", "es", onEnd), ());
  TEST(!m_api.FindPhraseRoute("Terrassa", "es", onEnd), ());
  runAll();
  TEST_EQUAL(calls, 1, ());
}

UNIT_CLASS_TEST(RoutePhraseTest, RoutePhrase_RealWorld)
{
  RegisterWorld();

  auto const check = [this](string const & query, string const & from, string const & to, string const & locale)
  {
    auto const found = Find(query, locale);
    auto const dash = found.find(" - ");
    TEST(dash != string::npos, (query, found));
    TEST(found.substr(0, dash).find('(' + from) != string::npos, (query, found));
    TEST(found.substr(dash).find('(' + to) != string::npos, (query, found));
  };
  string const kBarcelona = "Spain_Catalonia_Provincia de Barcelona";
  string const kSevilla = "Spain_Andalusia_Sevilla";
  check("Terrassa to Algeciras", kBarcelona, kSevilla, "en");
  check("de Terrassa a Algeciras", kBarcelona, kSevilla, "es");
  check("A Coruña a Vigo", "Spain_Galicia_North", "Spain_Galicia_South", "es");
  check("de A Coruña a Vigo", "Spain_Galicia_North", "Spain_Galicia_South", "es");
  check("La Coruña to San Sebastian", "Spain_Galicia_North", "Spain_Basque Country", "es");
  check("L'Hospitalet de Llobregat a Madrid", kBarcelona, "Spain_Community of Madrid", "es");
  check("De Haan to Gent", "Belgium", "Belgium", "en");
  check("Londres a París", "UK_England", "France_Ile-de-France", "es");
  check("London to Paris", "UK_England", "France_Ile-de-France", "en");
  // The bigger namesakes are in America.
  check("Barcelona to Valencia", kBarcelona, "Spain_Valencian Community", "en");
  check("Madrid a Córdoba", "Spain_Community of Madrid", "Spain_Andalusia", "es");
  check("Barcelona a Mérida", kBarcelona, "Spain_Extremadura", "es");
  check("Barcelona a Cartagena", kBarcelona, "Spain_Region de Murcia", "es");
  check("Tarifa to Rabat", kSevilla, "Morocco_Rabat", "en");

  for (auto const query : {"Stairway to heaven", "Paris to Paris", "Londres to London", "Terrassa to Qwertyuiop",
                           "how to cook", "calle a mano", "back to black"})
    TEST_EQUAL(Find(query, "en"), "none", (query));
}

// The ordinary search has the same results with the phrase looked up before it, during it and without it.
UNIT_CLASS_TEST(RoutePhraseTest, RoutePhrase_OrdinaryResults)
{
  RegisterWorld();
  auto const onEnd = [](std::optional<PhraseRoute> const &) {};
  size_t count = 0;
  for (string const query : {"Terrassa to Algeciras", "de Terrassa a Algeciras", "A Coruña", "A Coruña a Vigo",
                             "calle a", "Paris to Lon", "Algeciras", "Stairway to heaven"})
  {
    auto const expected = GetOrdinaryResults(m_api, m_delegate.m_tasks, query, "es");
    count += expected.size();
    Find(query);
    TEST_EQUAL(GetOrdinaryResults(m_api, m_delegate.m_tasks, query, "es"), expected, (query));
    m_api.FindPhraseRoute(query, "es", onEnd);
    TEST_EQUAL(GetOrdinaryResults(m_api, m_delegate.m_tasks, query, "es"), expected, (query));
  }
  TEST_GREATER(count, 10, ());
}

class GuiTasks : public base::TaskLoop
{
public:
  explicit GuiTasks(Tasks & tasks) : m_tasks(tasks) {}

  PushResult Push(Task && task) override { return PushTask(std::move(task)); }
  PushResult Push(Task const & task) override { return PushTask(task); }

private:
  PushResult PushTask(Task task)
  {
    m_tasks.Push(std::move(task));
    return {true, kNoId};
  }

  Tasks & m_tasks;
};

// From the phrase to the route, on real maps, when SCAR_MAPS names their folder ("Spain_*.mwm" of all regions between
// Terrassa and Algeciras).
UNIT_TEST(RoutePhrase_RouteOnRealMaps)
{
  char const * maps = std::getenv("SCAR_MAPS");
  if (!maps)
    return;

  Tasks tasks;
  GetPlatform().SetGuiThread(std::make_unique<GuiTasks>(tasks));
  {
    Framework frm(FrameworkParams(false /* m_enableDiffs */), false /* loadMaps */);
    TEST(frm.RegisterMap(platform::LocalCountryFile::MakeForTesting("World")).second == MwmSet::RegResult::Success, ());
    for (auto const & entry : std::filesystem::directory_iterator(maps))
    {
      if (entry.path().extension() != ".mwm")
        continue;
      platform::LocalCountryFile file(maps, platform::CountryFile(entry.path().stem().string()), 260714);
      file.SyncWithDisk();
      TEST(frm.RegisterMap(file).second == MwmSet::RegResult::Success, (entry.path().string()));
    }

    auto & api = frm.GetSearchAPI();
    api.OnViewportChanged(mercator::RectByCenterLatLonAndSizeInMeters(41.56, 2.01, 10000.0));

    std::optional<PhraseRoute> route;
    auto const find = [&](string const & query)
    {
      base::Timer timer;
      bool ended = false;
      TEST(api.FindPhraseRoute(query, "es",
                               [&](std::optional<PhraseRoute> const & r)
      {
        route = r;
        ended = true;
      }),
           (query));
      while (!ended)
        TEST(tasks.RunOne(kTimeout), (query));
      LOG(LINFO, (query, ToString(route), timer.ElapsedMilliseconds(), "ms"));
    };

    for (string const query : {"Terrassa to Algeciras", "Terrassa a Mura", "Stairway to heaven", "calle a mano"})
    {
      auto const expected = GetOrdinaryResults(api, tasks, query, "es");
      find(query);
      TEST_EQUAL(GetOrdinaryResults(api, tasks, query, "es"), expected, (query));
    }
    TEST(!route, ());
    find("Terrassa a Mura");
    TEST(route, ());
    TEST_LESS(mercator::DistanceOnEarth(route->m_from.m_center, route->m_to.m_center), 30000.0, ());
    find("Terrassa to Algeciras");
    TEST_EQUAL(ToString(route), kTerrassaAlgeciras, ());

    auto & manager = frm.GetRoutingManager();
    manager.Init(routing::CreateNumMwmIds(frm.GetStorage()));
    manager.SetRouter(routing::RouterType::Vehicle);
    std::optional<routing::RouterResultCode> code;
    storage::CountriesSet absent;
    manager.SetRouteBuildingListener([&](routing::RouterResultCode c, storage::CountriesSet const & countries)
    {
      code = c;
      absent = countries;
    });
    manager.RemoveRoutePoints();
    for (auto const type : {RouteMarkType::Start, RouteMarkType::Finish})
    {
      RouteMarkData point;
      point.m_pointType = type;
      point.m_position = type == RouteMarkType::Start ? route->m_from.m_center : route->m_to.m_center;
      TEST(manager.AddRoutePoint(std::move(point), false /* optimize */), ());
    }
    manager.BuildRoute();
    while (!code)
      TEST(tasks.RunOne(std::chrono::minutes(5)), ());
    LOG(LINFO, ("Route:", *code, "absent maps:", absent));
    TEST_EQUAL(*code, routing::RouterResultCode::NoError, (absent));
    TEST(manager.RoutingSession().IsRouteValid(), ());
    manager.CloseRouting(true /* removeRoutePoints */);
  }
  GetPlatform().SetGuiThread(std::make_unique<platform::GuiThread>());
}
}  // namespace route_phrase_search_tests

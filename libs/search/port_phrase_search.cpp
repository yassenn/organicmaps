#include "search/port_phrase_search.hpp"

#include "search/mode.hpp"
#include "search/ranking_utils.hpp"
#include "search/result.hpp"
#include "search/route_phrase_finder.hpp"

#include "storage/country_info_getter.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_impl.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/search_string_utils.hpp"

#include "platform/country_file.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/stl_helpers.hpp"
#include "base/string_utils.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <chrono>
#include <initializer_list>
#include <limits>
#include <optional>
#include <utility>
#include <vector>

namespace search
{
namespace
{
using Tokens = std::vector<strings::UniString>;

// "Santa Cruz de la Palma" and the like. Longer queries are hardly names of towns.
size_t constexpr kMaxWords = 8;
// The usual search must not wait longer on a slow device.
auto constexpr kMaxLookupTime = std::chrono::milliseconds(1500);
// The port of a big town is some kilometers away from its center, the port named after a small one may be there too.
double constexpr kMinPortRadiusMeters = 5000.0;
// A ferry terminal has its own name, so it must be really in the town.
double constexpr kMinFerryRadiusMeters = 2500.0;

bool IsOneOf(strings::UniString const & word, std::initializer_list<std::string_view> words)
{
  return base::IsExist(words, strings::ToUtf8(word));
}

std::string Join(Tokens::const_iterator begin, Tokens::const_iterator end)
{
  std::string res;
  for (; begin != end; ++begin)
  {
    if (!res.empty())
      res += ' ';
    res += strings::ToUtf8(*begin);
  }
  return res;
}

template <typename Fn>
void ForEachNamePart(FeatureType & ft, Fn && fn)
{
  ft.ForEachName([&fn](int8_t, std::string_view names)
  { strings::Tokenize(names, ";/", [&fn](std::string_view name) { fn(name); }); });
}

// What a port may be on the map, the most important types are the first.
class IsPortChecker : public ftypes::BaseCheckerEx
{
  IsPortChecker()
    : ftypes::BaseCheckerEx({{"landuse", "industrial"},
                             {"landuse", "commercial"},
                             {"leisure", "marina"},
                             {"natural", "bay"},
                             {"amenity", "ferry_terminal"}})
  {}

public:
  DECLARE_CHECKER_INSTANCE(IsPortChecker);

  // The less, the more important.
  std::optional<size_t> GetOrder(feature::TypesHolder const & types) const
  {
    for (size_t i = 0; i < m_types.size(); ++i)
      for (uint32_t const type : types)
        if (ftype::Trunc(type, m_types[i].second) == m_types[i].first)
          return i;
    return {};
  }
};

class IsFerryTerminalChecker : public ftypes::BaseCheckerEx
{
  IsFerryTerminalChecker() : ftypes::BaseCheckerEx({{"amenity", "ferry_terminal"}}) {}

public:
  DECLARE_CHECKER_INSTANCE(IsFerryTerminalChecker);
};

// "Puerto de Algeciras", "Port d'Algésiras": a word for a port and the whole name of the town.
bool IsPortName(std::string_view name, std::vector<std::string> const & townNames)
{
  auto const tokens = NormalizeAndTokenizeString(name);
  if (tokens.size() < 2 || !IsOneOf(tokens[0], {"port", "puerto", "porto", "harbour", "harbor"}))
    return false;
  size_t const start = IsOneOf(tokens[1], {"of", "de", "d", "del", "du", "do", "da", "di"}) ? 2 : 1;
  auto const town = Join(tokens.begin() + start, tokens.end());
  return !town.empty() && base::AnyOf(townNames, [&town](std::string const & townName)
  { return MatchPlaceName(townName, town, true /* isFinished */) >= PlaceMatch::Part; });
}

// Runs on the search thread only.
class PortSearch
{
public:
  PortSearch(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter, std::string town,
             SearchParams params)
    : m_dataSource(dataSource)
    , m_infoGetter(infoGetter)
    , m_queryTokens(NormalizeAndTokenizeString(params.m_query))
    , m_params(std::move(params))
  {
    m_townQuery.m_name = std::move(town);
  }

  // Returns the next search of the request, the usual search with |onResults| is the last one.
  std::optional<SearchParams> Next(std::shared_ptr<PortSearch> const & self)
  {
    if (m_step == Step::End)
      return {};
    if (m_step == Step::Start)
      m_timer.Reset();

    if (!m_isCancelled && m_timer.TimeElapsed() < kMaxLookupTime)
    {
      if (auto params = NextLookup())
      {
        m_results.Clear();
        params->m_onStarted = nullptr;
        params->m_onResults = [self](Results const & results)
        {
          if (!results.IsEndMarker())
            return;
          self->m_isCancelled = results.IsEndedCancelled();
          self->m_results = results;
        };
        return params;
      }
    }

    LOG(LINFO, ("Port lookup:", m_timer.ElapsedMilliseconds(), "ms, found:", m_port.has_value()));
    m_step = Step::End;
    m_results.Clear();
    auto params = m_params;
    params.m_onResults = [self](Results const & results) { self->OnOrdinaryResults(results); };
    return params;
  }

private:
  enum class Step
  {
    Start,
    WorldTowns,
    AllTowns,
    Ports,
    Ferries,
    End
  };

  std::optional<SearchParams> NextLookup()
  {
    switch (m_step)
    {
    case Step::Start: m_step = Step::WorldTowns; return MakePlaceSearchParams(m_params, m_townQuery, Mode::Downloader);

    case Step::WorldTowns:
      AddTowns();
      if (!HasKnownTownNearby(m_towns, GetUserPoints(m_params)))
      {
        m_step = Step::AllTowns;
        return MakePlaceSearchParams(m_params, m_townQuery, Mode::Everywhere);
      }
      return StartPorts();

    case Step::AllTowns: AddTowns(); return StartPorts();

    case Step::Ports: m_port = FindPort(); return m_port ? std::nullopt : NextPort();

    case Step::Ferries:
      m_port = FindFerryTerminal();
      m_isNamedPort = false;
      return {};

    case Step::End: break;
    }
    return {};
  }

  void AddTowns()
  {
    for (auto & town : GetRoutePlaces(m_results, m_townQuery, m_dataSource, m_infoGetter))
      m_towns.push_back(std::move(town));
  }

  std::optional<SearchParams> StartPorts()
  {
    auto const town = ChoosePlace(m_towns, GetUserPoints(m_params));
    if (!town || town->m_match < PlaceMatch::Part)
      return {};
    // A less suitable town must not replace the one without a map.
    if (!m_dataSource.GetMwmIdByCountryFile(platform::CountryFile(town->m_countryId)).IsAlive())
      return {};

    FeaturesLoaderGuard const loader(m_dataSource, town->m_featureId.m_mwmId);
    auto ft = loader.GetFeatureByIndex(town->m_featureId.m_index);
    if (!ft)
      return {};

    m_townCenter = town->m_center;
    m_townRadius = ftypes::GetRadiusByPopulationForRouting(ftypes::GetPopulation(*ft),
                                                           ftypes::IsLocalityChecker::Instance().GetType(*ft));
    ft->ForEachName([this](int8_t, std::string_view name) { m_townNames.emplace_back(name); });

    // The port has the local name of the town, or rarely the typed one.
    std::vector<std::string> names;
    auto const addName = [&names](std::string_view name)
    {
      auto const tokens = NormalizeAndTokenizeString(name);
      auto joined = Join(tokens.begin(), tokens.end());
      if (!joined.empty() && !base::IsExist(names, joined))
        names.push_back(std::move(joined));
    };
    strings::Tokenize(ft->GetName(StringUtf8Multilang::kDefaultCode), ";/", addName);
    addName(m_townQuery.m_name);

    // The local word is the first.
    std::vector<std::string_view> words = {"port", "puerto", "porto"};
    if (town->m_countryId.starts_with("Spain"))
      std::swap(words[0], words[1]);
    // The last one is taken first.
    for (auto word = words.rbegin(); word != words.rend(); ++word)
      for (auto name = names.rbegin(); name != names.rend(); ++name)
        m_portQueries.push_back(std::string(*word) + ' ' + *name + ' ');

    m_step = Step::Ports;
    return NextPort();
  }

  std::optional<SearchParams> NextPort()
  {
    if (m_portQueries.empty())
    {
      m_step = Step::Ferries;
      auto params = MakeTownParams("ferry ", GetFerryRadius());
      params.m_categorialRequest = true;
      return params;
    }
    auto params = MakeTownParams(std::move(m_portQueries.back()), GetPortRadius());
    m_portQueries.pop_back();
    return params;
  }

  double GetPortRadius() const { return std::max(m_townRadius, kMinPortRadiusMeters); }
  double GetFerryRadius() const { return std::max(m_townRadius, kMinFerryRadiusMeters); }

  // The result is shown to the user, so it has the address and so on.
  SearchParams MakeTownParams(std::string query, double radius) const
  {
    auto params = m_params;
    params.m_query = std::move(query);
    params.m_mode = Mode::Viewport;
    params.m_viewport = mercator::RectByCenterXYAndSizeInMeters(m_townCenter, radius);
    params.m_maxNumResults = SearchParams::kDefaultNumResultsInViewport;
    params.m_minDistanceOnMapBetweenResults = {0, 0};
    params.m_suggestsEnabled = false;
    return params;
  }

  // Calls |fn(result, feature, distance to the center)| for features not farther than |radius|.
  template <typename Fn>
  void ForEachFeature(double radius, Fn && fn) const
  {
    for (auto const & result : m_results)
    {
      if (result.GetResultType() != Result::Type::Feature)
        continue;
      double const distance = mercator::DistanceOnEarth(result.GetFeatureCenter(), m_townCenter);
      if (distance > radius)
        continue;
      LoadFeature(result, [&](FeatureType & ft) { fn(result, ft, distance); });
    }
  }

  template <typename Fn>
  void LoadFeature(Result const & result, Fn && fn) const
  {
    auto const & id = result.GetFeatureID();
    FeaturesLoaderGuard const loader(m_dataSource, id.m_mwmId);
    if (auto ft = loader.GetFeatureByIndex(id.m_index))
      fn(*ft);
  }

  // The most important type, then the nearest one.
  std::optional<Result> FindPort() const
  {
    std::optional<Result> port;
    std::pair<size_t, double> best;
    ForEachFeature(GetPortRadius(), [&](Result const & result, FeatureType & ft, double distance)
    {
      auto const order = IsPortChecker::Instance().GetOrder(feature::TypesHolder(ft));
      if (!order)
        return;
      std::pair<size_t, double> const current(*order, distance);
      if (port && !(current < best))
        return;
      bool isNamed = false;
      ForEachNamePart(ft, [&](std::string_view name) { isNamed = isNamed || IsPortName(name, m_townNames); });
      if (!isNamed)
        return;
      best = current;
      port = result;
    });
    return port;
  }

  std::optional<Result> FindFerryTerminal() const
  {
    std::optional<Result> ferry;
    double best = std::numeric_limits<double>::max();
    ForEachFeature(GetFerryRadius(), [&](Result const & result, FeatureType & ft, double distance)
    {
      if (distance >= best || result.GetString().empty() ||
          !IsFerryTerminalChecker::Instance()(feature::TypesHolder(ft)))
        return;
      best = distance;
      ferry = result;
    });
    return ferry;
  }

  // What is put first is chosen once, when the first results are known: later the list must only grow.
  void OnOrdinaryResults(Results const & results)
  {
    bool const hasResults =
        std::any_of(results.begin(), results.end(), [](Result const & result) { return !result.IsSuggest(); });
    if (!m_isChosen && (hasResults || results.IsEndedNormal()))
    {
      m_isChosen = true;
      ChooseFirst(results);
    }

    if (!m_isChosen || !m_port)
    {
      m_params.m_onResults(results);
      return;
    }

    Results res;
    bool isAdded = false;
    auto const addPort = [&]
    {
      if (!isAdded)
        res.AddResultNoChecks(Result(*m_port));
      isAdded = true;
    };
    for (auto const & result : results)
    {
      if (!result.IsSuggest())
        addPort();
      if (result.GetResultType() != Result::Type::Feature ||
          (result.GetFeatureID() != m_port->GetFeatureID() && !result.IsEqualFeature(*m_port)))
        res.AddResultNoChecks(Result(result));
    }
    addPort();
    for (auto const & bookmark : results.GetBookmarksResults())
      res.AddBookmarkResult(bookmark);
    if (results.IsEndMarker())
      res.SetEndMarker(results.IsEndedCancelled());
    m_params.m_onResults(res);
  }

  void ChooseFirst(Results const & results)
  {
    for (auto const & result : results)
    {
      if (result.GetResultType() != Result::Type::Feature)
        continue;

      bool isExact = false;
      bool isPort = false;
      LoadFeature(result, [&](FeatureType & ft)
      {
        ForEachNamePart(
            ft, [&](std::string_view name) { isExact = isExact || NormalizeAndTokenizeString(name) == m_queryTokens; });
        isPort = IsPortChecker::Instance()(feature::TypesHolder(ft));
      });
      if (!isExact)
        continue;

      // "Port of Spain" is a city, "Puerto de Málaga" may be a mountain pass.
      if (!isPort)
        m_port.reset();
      else if (!m_port || !m_isNamedPort)
        m_port = result;
      return;
    }
  }

  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  Tokens const m_queryTokens;
  SearchParams m_params;
  PlaceQuery m_townQuery;

  Step m_step = Step::Start;
  base::Timer m_timer;
  // Of the last lookup.
  Results m_results;
  bool m_isCancelled = false;

  std::vector<RoutePlace> m_towns;
  std::vector<std::string> m_townNames;
  m2::PointD m_townCenter;
  double m_townRadius = 0.0;
  std::vector<std::string> m_portQueries;

  // What is shown first.
  std::optional<Result> m_port;
  bool m_isNamedPort = true;
  bool m_isChosen = false;
};
}  // namespace

std::string GetPortTown(std::string_view query)
{
  auto const tokens = NormalizeAndTokenizeString(query);
  if (tokens.size() < 3 || tokens.size() > kMaxWords)
    return {};

  bool const isPhrase = IsOneOf(tokens[0], {"port", "harbour", "harbor"})
                          ? IsOneOf(tokens[1], {"of", "de", "d"})
                          : IsOneOf(tokens[0], {"puerto"}) && IsOneOf(tokens[1], {"de"});
  auto const town = tokens.begin() + 2;
  // The name is not typed yet: "puerto de la".
  if (!isPhrase || std::all_of(town, tokens.end(), &IsStopWord) || (tokens.size() == 3 && town->size() == 1))
    return {};
  return Join(town, tokens.end());
}

std::weak_ptr<ProcessorHandle> SearchWithPort(Engine & engine, DataSource const & dataSource,
                                              storage::CountryInfoGetter const & infoGetter, std::string town,
                                              SearchParams params)
{
  auto const search = std::make_shared<PortSearch>(dataSource, infoGetter, std::move(town), std::move(params));
  return engine.SearchSequence([search] { return search->Next(search); });
}
}  // namespace search

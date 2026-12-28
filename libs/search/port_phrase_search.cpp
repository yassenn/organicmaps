#include "search/port_phrase_search.hpp"

#include "search/categories_cache.hpp"
#include "search/feature_offset_match.hpp"
#include "search/mode.hpp"
#include "search/mwm_context.hpp"
#include "search/ranking_utils.hpp"
#include "search/result.hpp"
#include "search/retrieval.hpp"
#include "search/route_phrase_finder.hpp"

#include "storage/country_info_getter.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_impl.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/search_string_utils.hpp"

#include "platform/country_file.hpp"

#include "geometry/mercator.hpp"

#include "coding/string_utf8_multilang.hpp"

#include "base/cancellable.hpp"
#include "base/checked_cast.hpp"
#include "base/logging.hpp"
#include "base/stl_helpers.hpp"
#include "base/string_utils.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <chrono>
#include <initializer_list>
#include <optional>
#include <set>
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

double constexpr kShownPortRectMeters = 50.0;

std::initializer_list<std::string_view> constexpr kPortWords = {"port", "puerto", "porto", "harbour", "harbor"};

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

std::vector<uint32_t> FerryTerminals()
{
  return {classif().GetTypeByPath({"amenity", "ferry_terminal"})};
}

// "Puerto de Algeciras", "Port d'Algésiras": a word for a port and the whole name of the town.
bool IsPortName(std::string_view name, std::vector<std::string> const & townNames)
{
  auto const tokens = NormalizeAndTokenizeString(name);
  if (tokens.size() < 2 || !base::IsExist(kPortWords, strings::ToUtf8(tokens[0])))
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
    ShownPort,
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
      return FindPortOfTown();

    case Step::AllTowns: AddTowns(); return FindPortOfTown();

    case Step::ShownPort: TakeShownPort(); return {};

    case Step::End: break;
    }
    return {};
  }

  void AddTowns()
  {
    for (auto & town : GetRoutePlaces(m_results, m_townQuery, m_dataSource, m_infoGetter))
      m_towns.push_back(std::move(town));
  }

  std::optional<SearchParams> FindPortOfTown()
  {
    auto const town = ChoosePlace(m_towns, GetUserPoints(m_params));
    if (!town || town->m_match < PlaceMatch::Part)
      return {};
    // A less suitable town must not replace the one without a map.
    auto handle =
        m_dataSource.GetMwmHandleById(m_dataSource.GetMwmIdByCountryFile(platform::CountryFile(town->m_countryId)));
    if (!handle.IsAlive() || !handle.GetValue()->HasSearchIndex())
      return {};

    std::vector<std::string> townNames;
    double radius = 0.0;
    LoadFeature(town->m_featureId, [&](FeatureType & ft)
    {
      ft.ForEachName([&townNames](int8_t, std::string_view name) { townNames.emplace_back(name); });
      radius = ftypes::GetRadiusByPopulationForRouting(ftypes::GetPopulation(ft),
                                                       ftypes::IsLocalityChecker::Instance().GetType(ft));
    });

    MwmContext const context(std::move(handle));
    auto found = FindNamedPort(context, townNames, town->m_center, std::max(radius, kMinPortRadiusMeters));
    if (!found)
    {
      found = FindFerryTerminal(context, town->m_center, std::max(radius, kMinFerryRadiusMeters));
      m_isNamedPort = false;
    }
    if (!found)
      return {};

    // The usual search makes the result as it is shown to the user: the name in the right language, the address etc.
    m_step = Step::ShownPort;
    m_shownId = found->m_id;
    auto params = m_params;
    params.m_query = found->m_name + ' ';
    params.m_mode = Mode::Viewport;
    params.m_viewport = mercator::RectByCenterXYAndSizeInMeters(found->m_center, kShownPortRectMeters);
    params.m_maxNumResults = SearchParams::kDefaultNumResultsInViewport;
    params.m_minDistanceOnMapBetweenResults = {0, 0};
    params.m_suggestsEnabled = false;
    return params;
  }

  void TakeShownPort()
  {
    for (auto const & result : m_results)
      if (result.GetResultType() == Result::Type::Feature && result.GetFeatureID() == m_shownId)
        m_port = result;
  }

  struct FoundPort
  {
    FeatureID m_id;
    m2::PointD m_center;
    std::string m_name;
  };

  template <typename Fn>
  void LoadFeature(FeatureID const & id, Fn && fn) const
  {
    FeaturesLoaderGuard const loader(m_dataSource, id.m_mwmId);
    if (auto ft = loader.GetFeatureByIndex(id.m_index))
      fn(*ft);
  }

  // The most important type, then the nearest one. Reads the search index directly: a search in the rect of a big town
  // takes almost as long as the usual one.
  std::optional<FoundPort> FindNamedPort(MwmContext const & context, std::vector<std::string> const & townNames,
                                         m2::PointD const & center, double radius) const
  {
    Retrieval const retrieval(context, m_neverCancelled);
    auto const retrieve = [&retrieval](auto const & words)
    {
      SearchTrieRequest<strings::UniStringDFA> request;
      for (auto const & word : words)
        request.m_names.emplace_back(word);
      for (int8_t lang = 0; lang < StringUtf8Multilang::kMaxSupportedLanguages; ++lang)
        request.m_langs.insert(lang);
      return retrieval.RetrieveAddressFeatures(request).m_features;
    };

    Tokens portWords;
    for (auto const word : kPortWords)
      portWords.push_back(NormalizeAndSimplifyString(word));
    auto const ports = retrieve(portWords);

    std::optional<FoundPort> port;
    std::pair<size_t, double> best;
    std::set<Tokens> checked;
    for (auto const & townName : townNames)
    {
      strings::Tokenize(townName, ";/", [&](std::string_view name)
      {
        auto tokens = NormalizeAndTokenizeString(name);
        base::EraseIf(tokens, &IsStopWord);
        if (tokens.empty() || !checked.insert(tokens).second)
          return;

        auto features = ports;
        for (auto const & token : tokens)
        {
          if (features.IsEmpty())
            return;
          features = features.Intersect(retrieve(Tokens{token}));
        }
        features.ForEach([&](uint64_t index)
        {
          LoadFeature(FeatureID(context.GetId(), base::asserted_cast<uint32_t>(index)), [&](FeatureType & ft)
          {
            auto const order = IsPortChecker::Instance().GetOrder(feature::TypesHolder(ft));
            if (!order)
              return;
            auto const ftCenter = feature::GetCenter(ft);
            std::pair<size_t, double> const current(*order, mercator::DistanceOnEarth(ftCenter, center));
            if (current.second > radius || (port && !(current < best)))
              return;
            std::string portName;
            ForEachNamePart(ft, [&](std::string_view n)
            {
              if (portName.empty() && IsPortName(n, townNames))
                portName = n;
            });
            if (portName.empty())
              return;
            best = current;
            port = {ft.GetID(), ftCenter, std::move(portName)};
          });
        });
      });
    }
    return port;
  }

  // The nearest one.
  std::optional<FoundPort> FindFerryTerminal(MwmContext const & context, m2::PointD const & center, double radius) const
  {
    std::optional<FoundPort> ferry;
    double best = radius;
    CategoriesCache cache(FerryTerminals(), m_neverCancelled);
    cache.Get(context).ForEach([&](uint64_t index)
    {
      LoadFeature(FeatureID(context.GetId(), base::asserted_cast<uint32_t>(index)), [&](FeatureType & ft)
      {
        auto const ftCenter = feature::GetCenter(ft);
        double const distance = mercator::DistanceOnEarth(ftCenter, center);
        auto const name = ft.GetReadableName();
        if (distance > best || name.empty())
          return;
        best = distance;
        ferry = {ft.GetID(), ftCenter, std::string(name)};
      });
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
      LoadFeature(result.GetFeatureID(), [&](FeatureType & ft)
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
  // The index is read fast enough.
  base::Cancellable const m_neverCancelled;

  std::vector<RoutePlace> m_towns;
  FeatureID m_shownId;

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

#include "search/port_phrase_search.hpp"

#include "search/cancel_exception.hpp"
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

using Clock = std::chrono::steady_clock;

// "Santa Cruz de la Palma" and the like. Longer queries are hardly names of towns.
size_t constexpr kMaxWords = 8;
// The port of a big town is some kilometers away from its center, the port named after a small one may be there too.
double constexpr kMinPortRadiusMeters = 5000.0;
// A ferry terminal has its own name, so it must be really in the town.
double constexpr kMinFerryRadiusMeters = 2500.0;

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

// Settlements and natural places, which may be named like a port: "Port of Spain", mountain pass "Puerto de Málaga".
class IsPlaceChecker : public ftypes::BaseCheckerEx
{
  IsPlaceChecker()
    : ftypes::BaseCheckerEx({{"place"}, {"boundary", "administrative"}, {"mountain_pass"}, {"natural"}})
    , m_other({{"place", "square"}, {"natural", "water"}, {"natural", "bay"}})
  {}

  // Not settlements or parts of a port.
  ftypes::BaseCheckerEx const m_other;

public:
  DECLARE_CHECKER_INSTANCE(IsPlaceChecker);

  bool operator()(feature::TypesHolder const & types) const
  {
    return base::AnyOf(types, [this](uint32_t type) { return BaseCheckerEx::operator()(type) && !m_other(type); });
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

void DropArticle(Tokens & name)
{
  if (name.size() > 1 && IsArticle(name[0]))
    name.erase(name.begin());
}

// Boats also stop at the places that are not ports, e.g. river boats or tours.
bool IsFerryPort(FeatureType & ft, std::vector<std::string> const & townNames)
{
  std::vector<Tokens> towns;
  for (auto const & names : townNames)
    strings::Tokenize(names, ";/", [&towns](std::string_view name)
    {
      towns.push_back(NormalizeAndTokenizeString(name));
      DropArticle(towns.back());
    });

  // "Terminal portuaria", "Gare Maritime", "Estació Marítima".
  auto const isPortWord = [](strings::UniString const & token)
  {
    auto const word = strings::ToUtf8(token);
    return base::IsExist(kPortWords, word) || word.starts_with("terminal") || word.starts_with("maritim") ||
           word.starts_with("portuari");
  };

  bool isPort = false;
  ForEachNamePart(ft, [&](std::string_view name)
  {
    auto const tokens = NormalizeAndTokenizeString(name);
    auto const hasTown = [&tokens](Tokens const & town)
    { return !town.empty() && std::search(tokens.begin(), tokens.end(), town.begin(), town.end()) != tokens.end(); };
    isPort = isPort || base::AnyOf(tokens, isPortWord) || base::AnyOf(towns, hasTown);
  });
  return isPort;
}

// Runs on the search thread only.
class PortSearch
{
public:
  PortSearch(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter, std::string town,
             SearchParams params, SearchParams::TimeDurationT maxTime)
    : m_dataSource(dataSource)
    , m_infoGetter(infoGetter)
    , m_params(std::move(params))
    , m_maxTime(maxTime)
  {
    m_townQuery.m_name = std::move(town);

    // One or two letters are too few for a beginning of a name.
    size_t letters = 0;
    for (auto const & token : NormalizeAndTokenizeString(m_townQuery.m_name))
      letters += token.size();
    m_isTownFinished = m_params.m_query.ends_with(' ') || letters < 3;
  }

  // Returns the next search of the request, the usual search with |onResults| is the last one.
  std::optional<Engine::SequenceSearch> Next(std::shared_ptr<PortSearch> const & self)
  {
    if (m_step == Step::End)
      return {};
    if (m_step == Step::Start)
    {
      m_timer.Reset();
      m_deadline = Clock::now() + m_maxTime;
      m_cancellable.SetDeadline(m_deadline);
    }

    // The port which is already found is taken in any case.
    if (!m_isCancelled && (m_step == Step::ShownPort || Clock::now() < m_deadline))
    {
      if (auto params = NextLookup())
      {
        m_results.Clear();
        params->m_onStarted = nullptr;
        params->m_timeout = std::max(SearchParams::TimeDurationT(0), m_deadline - Clock::now());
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
    LongerNames,
    AllTowns,
    ShownPort,
    End
  };

  std::optional<Engine::SequenceSearch> NextLookup()
  {
    switch (m_step)
    {
    case Step::Start: m_step = Step::WorldTowns; return MakePlaceSearchParams(m_params, m_townQuery, Mode::Downloader);

    case Step::WorldTowns:
      AddTowns();
      if (HasKnownTownNearby(m_towns, GetUserPoints(m_params)))
        return FindPortOfTown();
      // It is not worth looking for a village with this name in all maps after every letter.
      if (!m_isTownFinished && !HasFullName())
      {
        // "puerto de Algeciras a Sevilla".
        if (!SplitRoutePhrase(m_townQuery.m_name).empty())
          return {};
        m_step = Step::LongerNames;
        return MakePlaceSearchParams(m_params, GetUnfinishedQuery(), Mode::Downloader);
      }
      return FindInAllMaps();

    case Step::LongerNames:
      // "puerto de Barcel".
      if (HasKnownTownNearby(GetRoutePlaces(m_results, GetUnfinishedQuery(), m_dataSource, m_infoGetter),
                             GetUserPoints(m_params), PlaceMatch::Prefix))
        return {};
      return FindInAllMaps();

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

  bool HasFullName() const
  {
    return base::AnyOf(m_towns, [](RoutePlace const & town) { return town.m_match >= PlaceMatch::Part; });
  }

  PlaceQuery GetUnfinishedQuery() const
  {
    auto query = m_townQuery;
    query.m_isFinished = false;
    return query;
  }

  SearchParams FindInAllMaps()
  {
    m_step = Step::AllTowns;
    return MakePlaceSearchParams(m_params, m_townQuery, Mode::Everywhere);
  }

  std::optional<Engine::SequenceSearch> FindPortOfTown()
  {
    auto const town = ChoosePlace(m_towns, GetUserPoints(m_params));
    if (!town || town->m_match < PlaceMatch::Part)
      return {};
    // A smaller or more distant town must not replace the one without a map: the user is offered to download it.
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

    std::optional<FeatureID> found;
    try
    {
      MwmContext const context(std::move(handle));
      found = FindNamedPort(context, townNames, town->m_center, std::max(radius, kMinPortRadiusMeters));
      if (!found)
      {
        found = FindFerryTerminal(context, townNames, town->m_center, std::max(radius, kMinFerryRadiusMeters));
        m_isNamedPort = false;
      }
    }
    catch (CancelException const &)
    {
      // Out of time.
      return {};
    }
    if (!found)
      return {};

    // The search engine makes the result as it is shown to the user: the name in the right language, the address etc.
    m_step = Step::ShownPort;
    Engine::SequenceSearch search(m_params);
    search.m_onlyFeature = *found;
    return search;
  }

  void TakeShownPort()
  {
    if (m_results.GetCount() == 1)
      m_port = m_results[0];
  }

  template <typename Fn>
  void LoadFeature(FeatureID const & id, Fn && fn) const
  {
    FeaturesLoaderGuard const loader(m_dataSource, id.m_mwmId);
    if (auto ft = loader.GetFeatureByIndex(id.m_index))
      fn(*ft);
  }

  // The most important type, then the nearest one. Reads the search index directly: a search in the rect of a big town
  // takes almost as long as the usual one.
  std::optional<FeatureID> FindNamedPort(MwmContext const & context, std::vector<std::string> const & townNames,
                                         m2::PointD const & center, double radius) const
  {
    Retrieval const retrieval(context, m_cancellable);
    auto const retrieve = [&](auto const & words)
    {
      BailIfCancelled(m_cancellable);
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

    std::optional<FeatureID> port;
    std::pair<size_t, double> best;
    std::set<Tokens> checked;
    for (auto const & townName : townNames)
    {
      strings::Tokenize(townName, ";/", [&](std::string_view name)
      {
        auto tokens = NormalizeAndTokenizeString(name);
        // "Porto do Grove" is the port of "O Grove".
        DropArticle(tokens);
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
            std::pair<size_t, double> const current(*order, mercator::DistanceOnEarth(feature::GetCenter(ft), center));
            if (current.second > radius || (port && !(current < best)))
              return;
            bool isPortName = false;
            ForEachNamePart(ft, [&](std::string_view part) { isPortName = isPortName || IsPortName(part, townNames); });
            if (!isPortName)
              return;
            best = current;
            port = ft.GetID();
          });
        });
      });
    }
    return port;
  }

  // The nearest one with a suitable name.
  std::optional<FeatureID> FindFerryTerminal(MwmContext const & context, std::vector<std::string> const & townNames,
                                             m2::PointD const & center, double radius) const
  {
    std::optional<FeatureID> ferry;
    double best = radius;
    BailIfCancelled(m_cancellable);
    CategoriesCache cache(FerryTerminals(), m_cancellable);
    cache.Get(context).ForEach([&](uint64_t index)
    {
      LoadFeature(FeatureID(context.GetId(), base::asserted_cast<uint32_t>(index)), [&](FeatureType & ft)
      {
        double const distance = mercator::DistanceOnEarth(feature::GetCenter(ft), center);
        if (distance > best || !IsFerryPort(ft, townNames))
          return;
        best = distance;
        ferry = ft.GetID();
      });
    });
    return ferry;
  }

  // What is put first is chosen once, when the first results are known: later the list must only grow. So a place named
  // like the query doesn't matter in the next batches.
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

    // The list is not longer than without the port or than the limit.
    size_t const maxCount = std::max(results.GetCount(), m_params.m_maxNumResults);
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
      if (res.GetCount() == maxCount)
        break;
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
    std::optional<Result> exactPort;
    for (auto const & result : results)
    {
      if (result.GetResultType() != Result::Type::Feature)
        continue;

      bool isPlace = false;
      LoadFeature(result.GetFeatureID(), [&](FeatureType & ft)
      {
        // "El Puerto de Santa María" is the exact name for "puerto de Santa María".
        bool isExact = false;
        ft.ForEachName([&](int8_t, std::string_view name)
        { isExact = isExact || MatchPlaceName(name, m_params.m_query, true /* isFinished */) == PlaceMatch::Full; });
        if (!isExact)
          return;

        feature::TypesHolder const types(ft);
        isPlace = IsPlaceChecker::Instance()(types);
        if (!isPlace && !exactPort && IsPortChecker::Instance()(types))
          exactPort = result;
      });
      if (isPlace)
      {
        m_port.reset();
        return;
      }
    }

    // The port of the nearest town is better than another port with this name, but a ferry terminal is not.
    if (exactPort && (!m_port || !m_isNamedPort))
      m_port = exactPort;
  }

  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  SearchParams m_params;
  SearchParams::TimeDurationT const m_maxTime;
  PlaceQuery m_townQuery;
  bool m_isTownFinished = true;

  Step m_step = Step::Start;
  base::Timer m_timer;
  // Of the last lookup.
  Results m_results;
  bool m_isCancelled = false;
  // Stops reading of the index in time.
  base::Cancellable m_cancellable;
  Clock::time_point m_deadline;

  std::vector<RoutePlace> m_towns;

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

Engine::NextSearch MakePortSearch(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter,
                                  std::string town, SearchParams params, SearchParams::TimeDurationT maxTime)
{
  auto const search = std::make_shared<PortSearch>(dataSource, infoGetter, std::move(town), std::move(params), maxTime);
  return [search] { return search->Next(search); };
}

std::weak_ptr<ProcessorHandle> SearchWithPort(Engine & engine, DataSource const & dataSource,
                                              storage::CountryInfoGetter const & infoGetter, std::string town,
                                              SearchParams params)
{
  return engine.SearchSequence(MakePortSearch(dataSource, infoGetter, std::move(town), std::move(params)));
}
}  // namespace search

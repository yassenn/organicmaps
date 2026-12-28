#include "search/route_phrase_finder.hpp"

#include "search/mode.hpp"
#include "search/result.hpp"
#include "search/search_params.hpp"

#include "storage/country_info_getter.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_impl.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/search_string_utils.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/stl_helpers.hpp"
#include "base/string_utils.hpp"

#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <iterator>
#include <limits>
#include <sstream>
#include <utility>

namespace search
{
namespace
{
// Longer queries are hardly about two towns, and every split costs several searches.
size_t constexpr kMaxWords = 16;
size_t constexpr kMaxPhrases = 5;
// One or two letters are the beginning of too many names. They may be a whole name in Chinese.
size_t constexpr kMinUnfinishedLatinLetters = 3;
// The same place is a different feature in the World and in the detailed map.
double constexpr kSamePlaceMeters = 1000.0;
// Closer places are equally close.
double constexpr kMinDistanceMeters = 100000.0;
// Of the rank: as if the population was 2.6 times smaller.
double constexpr kPartPenalty = 10.0;
uint64_t constexpr kKnownTownPopulation = 50000;
double constexpr kNearMeters = 1000000.0;

std::string_view constexpr kArrow = "→";

bool IsOneOf(std::string_view word, std::initializer_list<std::string_view> words)
{
  auto const normalized = strings::ToUtf8(NormalizeAndSimplifyString(word));
  return base::IsExist(words, normalized);
}

bool IsSeparator(std::string_view word)
{
  return IsOneOf(word, {"to", "a", "hasta"});
}

bool IsFromPreposition(std::string_view word)
{
  return IsOneOf(word, {"from", "de", "desde"});
}

template <typename Iter>
std::string Join(Iter begin, Iter end)
{
  std::string res;
  for (; begin != end; ++begin)
  {
    if (!res.empty())
      res += ' ';
    res += *begin;
  }
  return res;
}

bool HasLetters(std::string_view s)
{
  return !NormalizeAndTokenizeString(s).empty();
}

using Tokens = std::vector<strings::UniString>;

bool StartsWithTokens(Tokens const & name, size_t offset, Tokens const & typed)
{
  if (name.size() < offset + typed.size())
    return false;
  size_t const last = typed.size() - 1;
  return std::equal(typed.begin(), typed.begin() + last, name.begin() + offset) &&
         strings::StartsWith(name[offset + last], typed[last]);
}

PlaceMatch MatchTokens(Tokens const & name, Tokens const & typed, bool isFinished)
{
  auto match = PlaceMatch::None;
  for (size_t const offset : {0, 1})
  {
    if (name.size() <= offset || (offset == 1 && !IsArticle(name[0])))
      break;
    if (name.size() - offset == typed.size() && std::equal(typed.begin(), typed.end(), name.begin() + offset))
      return PlaceMatch::Full;
    if (!isFinished && StartsWithTokens(name, offset, typed))
      match = PlaceMatch::Prefix;
  }
  return match;
}

bool IsTooShort(Tokens const & typed)
{
  size_t count = 0;
  for (auto const & token : typed)
  {
    for (auto const c : token)
      if (c >= 0x250)  // Not Latin.
        return false;
    count += token.size();
  }
  return count < kMinUnfinishedLatinLetters;
}

bool IsSamePlace(RoutePlace const & lhs, RoutePlace const & rhs)
{
  return mercator::DistanceOnEarth(lhs.m_center, rhs.m_center) < kSamePlaceMeters;
}

// Unfinished names don't matter if there are finished ones. "San Sebastian" is rather "Donostia-San Sebastián" than
// a small town with exactly this name at the other side of the ocean, so a half of the name isn't dropped here.
std::vector<RoutePlace> GetBestMatches(std::vector<RoutePlace> const & places)
{
  auto const isFinished = [](RoutePlace const & place) { return place.m_match >= PlaceMatch::Part; };
  if (std::none_of(places.begin(), places.end(), isFinished))
    return places;

  std::vector<RoutePlace> res;
  std::copy_if(places.begin(), places.end(), std::back_inserter(res), isFinished);
  return res;
}

// Rank (logarithm of the population), lower if only a half of the name was typed.
double GetWeight(RoutePlace const & place)
{
  return place.m_match == PlaceMatch::Part ? place.m_rank - kPartPenalty : place.m_rank;
}

RoutePlace const & GetBiggest(std::vector<RoutePlace> const & places)
{
  return *std::max_element(places.begin(), places.end(),
                           [](auto const & lhs, auto const & rhs) { return GetWeight(lhs) < GetWeight(rhs); });
}

double GetDistanceToUser(RoutePlace const & place, std::vector<m2::PointD> const & userPoints)
{
  double distance = std::numeric_limits<double>::max();
  for (auto const & point : userPoints)
    distance = std::min(distance, mercator::DistanceOnEarth(point, place.m_center));
  return distance;
}

// Rank (logarithm of the population) that is lost with the distance.
double GetDistancePenalty(double meters)
{
  // The base of the rank, see feature::PopulationToRank().
  static double const kLogBase = std::log(1.1);
  return std::log(std::max(meters, kMinDistanceMeters) / kMinDistanceMeters) / kLogBase;
}

// Logarithm of the attraction between the towns: product of populations divided by the squared distance.
// It is also divided by the distance from the user, or Barcelona and Mérida are in Venezuela for a driver in Spain.
double GetScore(RoutePlace const & from, RoutePlace const & to, std::vector<m2::PointD> const & userPoints)
{
  double score =
      GetWeight(from) + GetWeight(to) - 2.0 * GetDistancePenalty(mercator::DistanceOnEarth(from.m_center, to.m_center));
  if (!userPoints.empty())
    score -= GetDistancePenalty(std::min(GetDistanceToUser(from, userPoints), GetDistanceToUser(to, userPoints)));
  return score;
}
}  // namespace

bool IsArticle(strings::UniString const & word)
{
  auto const s = strings::ToUtf8(word);
  return base::IsExist(std::initializer_list<std::string_view>{"the", "el", "la", "los", "las", "l", "le", "les", "a",
                                                               "o", "as", "os", "al"},
                       s);
}

std::vector<RoutePlace> GetRoutePlaces(Results const & results, PlaceQuery const & query, DataSource const & dataSource,
                                       storage::CountryInfoGetter const & infoGetter)
{
  std::vector<RoutePlace> places;
  std::vector<RoutePlace> placesWithPreposition;
  for (auto const & result : results)
  {
    if (result.GetResultType() != Result::Type::Feature)
      continue;

    auto const & id = result.GetFeatureID();
    FeaturesLoaderGuard const loader(dataSource, id.m_mwmId);
    auto ft = loader.GetFeatureByIndex(id.m_index);
    if (!ft)
      continue;

    auto const type = ftypes::IsLocalityChecker::Instance().GetType(*ft);
    if (type != ftypes::LocalityType::City && type != ftypes::LocalityType::Town &&
        type != ftypes::LocalityType::Village)
      continue;

    auto match = PlaceMatch::None;
    bool matchedWithPreposition = false;
    ft->ForEachName([&](int8_t, std::string_view name)
    {
      match = std::max(match, MatchPlaceName(name, query.m_name, query.m_isFinished));
      if (!query.m_nameWithPreposition.empty() && !matchedWithPreposition)
        matchedWithPreposition =
            MatchPlaceName(name, query.m_nameWithPreposition, true /* isFinished */) == PlaceMatch::Full;
    });
    if (match == PlaceMatch::None && !matchedWithPreposition)
      continue;

    auto countryId = infoGetter.GetRegionCountryId(result.GetFeatureCenter());
    if (!storage::IsCountryIdValid(countryId))
      continue;

    RoutePlace place{result.GetString(), result.GetFeatureCenter(), std::move(countryId), ft->GetRank(), match, id};
    if (matchedWithPreposition)
    {
      place.m_match = PlaceMatch::Full;
      placesWithPreposition.push_back(std::move(place));
    }
    else
      places.push_back(std::move(place));
  }
  return placesWithPreposition.empty() ? places : placesWithPreposition;
}

std::vector<m2::PointD> GetUserPoints(SearchParams const & params)
{
  std::vector<m2::PointD> points = {params.m_viewport.Center()};
  if (params.m_position)
    points.push_back(*params.m_position);
  return points;
}

SearchParams MakePlaceSearchParams(SearchParams params, PlaceQuery const & query, Mode mode)
{
  params.m_mode = mode;
  // The search treats the last word as an unfinished one if there is no space after it.
  params.m_query = query.m_isFinished ? query.m_name + ' ' : query.m_name;
  params.m_suggestsEnabled = false;
  params.m_needAddress = false;
  params.m_needHighlighting = false;
  params.m_categorialRequest = false;
  return params;
}

bool HasKnownTownNearby(std::vector<RoutePlace> const & places, std::vector<m2::PointD> const & userPoints,
                        PlaceMatch match)
{
  return base::AnyOf(places, [&userPoints, match](RoutePlace const & place)
  {
    return place.m_match == match && place.m_rank >= feature::PopulationToRank(kKnownTownPopulation) &&
           GetDistanceToUser(place, userPoints) < kNearMeters;
  });
}

std::optional<RoutePlace> ChoosePlace(std::vector<RoutePlace> const & places,
                                      std::vector<m2::PointD> const & userPoints)
{
  auto const best = GetBestMatches(places);
  auto const getScore = [&userPoints](RoutePlace const & place)
  { return GetWeight(place) - GetDistancePenalty(GetDistanceToUser(place, userPoints)); };
  auto const it = std::max_element(best.begin(), best.end(), [&getScore](auto const & lhs, auto const & rhs)
  { return getScore(lhs) < getScore(rhs); });
  if (it == best.end())
    return {};
  return *it;
}

std::vector<RoutePhrase> SplitRoutePhrase(std::string_view query)
{
  std::string text(query);
  for (std::string_view const arrow : {std::string_view("->"), kArrow})
  {
    std::string const spaced = ' ' + std::string(kArrow) + ' ';
    for (size_t pos = 0; (pos = text.find(arrow, pos)) != std::string::npos; pos += spaced.size())
      text.replace(pos, arrow.size(), spaced);
  }

  std::vector<std::string> words;
  strings::Tokenize(text, " \t\n\r\u00A0", [&words](std::string_view word) { words.emplace_back(word); });
  if (words.size() < 3 || words.size() > kMaxWords)
    return {};

  bool const hasArrow = base::IsExist(words, kArrow);
  bool const isToFinished = query.ends_with(' ');

  std::vector<RoutePhrase> phrases;
  for (auto it = std::next(words.begin()); std::next(it) != words.end() && phrases.size() < kMaxPhrases; ++it)
  {
    if (hasArrow ? *it != kArrow : !IsSeparator(*it))
      continue;

    RoutePhrase phrase;
    auto begin = words.begin();
    if (IsFromPreposition(*begin))
    {
      if (strings::ToUtf8(NormalizeAndSimplifyString(*begin)) == "de")
        phrase.m_fromWithPreposition = Join(begin, it);
      ++begin;
    }
    phrase.m_from = Join(begin, it);
    phrase.m_to = Join(std::next(it), words.end());
    phrase.m_isToFinished = isToFinished;
    if (HasLetters(phrase.m_from) && HasLetters(phrase.m_to))
      phrases.push_back(std::move(phrase));
  }
  return phrases;
}

PlaceMatch MatchPlaceName(std::string_view name, std::string_view typed, bool isFinished)
{
  auto const typedTokens = NormalizeAndTokenizeString(typed);
  if (typedTokens.empty() || (!isFinished && IsTooShort(typedTokens)))
    return PlaceMatch::None;

  auto match = PlaceMatch::None;
  strings::Tokenize(name, ";/", [&](std::string_view n)
  {
    match = std::max(match, MatchTokens(NormalizeAndTokenizeString(n), typedTokens, isFinished));

    auto const hyphen = n.find('-');
    if (hyphen == std::string_view::npos || n.find('-', hyphen + 1) != std::string_view::npos)
      return;
    for (auto const part : {n.substr(0, hyphen), n.substr(hyphen + 1)})
      if (NormalizeAndTokenizeString(part) == typedTokens)
        match = std::max(match, PlaceMatch::Part);
  });
  return match;
}

std::optional<PhraseRoute> ChooseRoute(std::vector<RoutePlace> const & from, std::vector<RoutePlace> const & to,
                                       std::vector<m2::PointD> const & userPoints)
{
  if (from.empty() || to.empty())
    return {};

  auto const bestFrom = GetBestMatches(from);
  auto const bestTo = GetBestMatches(to);
  // "Paris to Paris" is not about Paris in Texas.
  if (IsSamePlace(GetBiggest(bestFrom), GetBiggest(bestTo)))
    return {};

  std::optional<PhraseRoute> best;
  double bestScore = 0.0;
  for (auto const & f : bestFrom)
  {
    for (auto const & t : bestTo)
    {
      if (IsSamePlace(f, t))
        continue;
      double const score = GetScore(f, t, userPoints);
      if (!best || score > bestScore)
      {
        best = PhraseRoute{f, t};
        bestScore = score;
      }
    }
  }
  return best;
}

// RoutePhraseFinder -------------------------------------------------------------------------------
struct RoutePhraseFinder::Request
{
  // Towns of the whole world are in the World map, villages are only in the downloaded ones. The second search is
  // slower and is skipped if the first one is enough.
  static Mode constexpr kModes[] = {Mode::Downloader, Mode::Everywhere};

  ~Request()
  {
    if (auto const handle = m_handle.lock())
      handle->Cancel();
  }

  SearchParams m_params;
  OnEnd m_onEnd;
  std::vector<RoutePhrase> m_phrases;

  // What is searched now.
  size_t m_phrase = 0;
  bool m_isTo = false;
  size_t m_mode = 0;
  std::weak_ptr<ProcessorHandle> m_handle;

  std::vector<RoutePlace> m_from;
  std::vector<RoutePlace> m_to;
};

RoutePhraseFinder::RoutePhraseFinder(Engine & engine, DataSource const & dataSource,
                                     storage::CountryInfoGetter const & infoGetter, RunUITask runUITask)
  : m_engine(engine)
  , m_dataSource(dataSource)
  , m_infoGetter(infoGetter)
  , m_runUITask(std::move(runUITask))
{}

RoutePhraseFinder::~RoutePhraseFinder() = default;

bool RoutePhraseFinder::Find(SearchParams params, OnEnd onEnd)
{
  Cancel();

  auto phrases = SplitRoutePhrase(params.m_query);
  if (phrases.empty())
    return false;

  m_request = std::make_shared<Request>();
  m_request->m_params = std::move(params);
  m_request->m_onEnd = std::move(onEnd);
  m_request->m_phrases = std::move(phrases);
  SearchNext();
  return true;
}

void RoutePhraseFinder::Cancel()
{
  m_request.reset();
}

void RoutePhraseFinder::SearchNext()
{
  auto const & phrase = m_request->m_phrases[m_request->m_phrase];

  PlaceQuery query;
  if (m_request->m_isTo)
  {
    query.m_name = phrase.m_to;
    query.m_isFinished = phrase.m_isToFinished;
  }
  else
  {
    query.m_name = phrase.m_from;
    query.m_nameWithPreposition = phrase.m_fromWithPreposition;
  }

  SearchParams params = MakePlaceSearchParams(m_request->m_params, query, Request::kModes[m_request->m_mode]);

  std::weak_ptr<Request> const weak = m_request;
  params.m_onResults = [this, weak, query = std::move(query), runUITask = m_runUITask, &dataSource = m_dataSource,
                        &infoGetter = m_infoGetter](Results const & results)
  {
    if (!results.IsEndedNormal())
      return;
    runUITask([this, weak, places = GetRoutePlaces(results, query, dataSource, infoGetter)]() mutable
    {
      // Skip the answer if the request was cancelled or replaced by another one, or if the finder is destroyed.
      if (auto const request = weak.lock())
        OnPlacesFound(std::move(places));
    });
  };
  m_request->m_handle = m_engine.Search(std::move(params));
}

void RoutePhraseFinder::OnPlacesFound(std::vector<RoutePlace> && places)
{
  auto & request = *m_request;
  auto & found = request.m_isTo ? request.m_to : request.m_from;
  std::move(places.begin(), places.end(), std::back_inserter(found));

  std::optional<PhraseRoute> route;
  // No need to search all downloaded maps for a well known town. A small or a distant one may have a namesake nearby.
  auto const userPoints = GetUserPoints(request.m_params);
  bool const isFound = HasKnownTownNearby(found, userPoints);
  if (isFound || ++request.m_mode == std::size(Request::kModes))
  {
    request.m_mode = 0;
    if (!request.m_isTo && !found.empty())
    {
      request.m_isTo = true;
    }
    else
    {
      route = ChooseRoute(request.m_from, request.m_to, userPoints);
      request.m_from.clear();
      request.m_to.clear();
      request.m_isTo = false;
      ++request.m_phrase;
    }
  }

  if (!route && request.m_phrase < request.m_phrases.size())
  {
    SearchNext();
    return;
  }

  // The callback may start a new request.
  auto const finished = std::move(m_request);
  finished->m_onEnd(route);
}

std::string DebugPrint(RoutePhrase const & phrase)
{
  std::ostringstream out;
  out << "RoutePhrase [" << phrase.m_from << " | " << phrase.m_fromWithPreposition << " | " << phrase.m_to << " | "
      << (phrase.m_isToFinished ? "finished" : "unfinished") << ']';
  return out.str();
}

std::string DebugPrint(PlaceMatch match)
{
  switch (match)
  {
  case PlaceMatch::None: return "None";
  case PlaceMatch::Prefix: return "Prefix";
  case PlaceMatch::Part: return "Part";
  case PlaceMatch::Full: return "Full";
  }
  UNREACHABLE();
}
}  // namespace search

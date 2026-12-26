#include "search/place_map_finder.hpp"

#include "search/ranking_utils.hpp"
#include "search/result.hpp"

#include "storage/country_info_getter.hpp"

#include "indexer/categories_holder.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_utils.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/search_string_utils.hpp"

#include "platform/preferred_languages.hpp"

#include "base/stl_helpers.hpp"

#include <algorithm>
#include <iterator>
#include <set>
#include <utility>

namespace search
{
namespace
{
// Every name is a separate search, so limit their number for long queries.
size_t constexpr kMaxPlaceWords = 3;
size_t constexpr kMaxQueryWords = 8;
uint64_t constexpr kMinGuessPopulation = 100000;

struct Word
{
  strings::UniString m_text;
  bool m_isPreposition = false;
  bool m_isAfterPreposition = false;
  bool m_isCategory = false;
  // Doesn't name a place on its own.
  bool m_isCommon = false;
};

// Prepositions of place in the languages with translated names of places in most of the queries.
bool IsPreposition(strings::UniString const & word)
{
  static std::set<strings::UniString> const kPrepositions = []
  {
    std::set<strings::UniString> res;
    for (char const * s : {"of", "in", "at", "near",        // English
                           "de", "del", "en",               // Spanish
                           "d", "du", "des", "au", "aux",   // French, "à" is the same as the English article
                           "da", "do", "di", "im", "bei"})  // Portuguese, Italian, German
      res.insert(strings::MakeUniString(s));
    return res;
  }();
  return kPrepositions.contains(word);
}

bool IsCategoryWord(strings::UniString const & word, std::string_view inputLocale)
{
  bool found = false;
  auto const onType = [&found](uint32_t) { found = true; };
  for (auto const locale : {CategoriesHolder::kEnglishCode, CategoriesHolder::MapLocaleToInteger(inputLocale),
                            CategoriesHolder::MapLocaleToInteger(languages::GetCurrentOrig())})
  {
    if (locale == CategoriesHolder::kUnsupportedLocaleCode)
      continue;
    GetDefaultCategories().ForEachTypeByName(locale, word, onType);
    GetDefaultCuisineCategories().ForEachTypeByName(locale, word, onType);
  }
  return found;
}

std::vector<Word> GetWords(std::string_view query, std::string_view inputLocale)
{
  std::vector<Word> words;
  bool isAfterPreposition = false;
  for (auto & text : NormalizeAndTokenizeString(query))
  {
    bool const isPreposition = IsPreposition(text);
    // Names are compared without stop words, see IsSamePlaceName().
    if (!IsStopWord(text))
    {
      Word word;
      word.m_isPreposition = isPreposition;
      word.m_isAfterPreposition = isAfterPreposition;
      word.m_isCategory = !isPreposition && IsCategoryWord(text, inputLocale);
      word.m_isCommon = isPreposition || word.m_isCategory || strings::IsASCIINumeric(text) || IsStreetSynonym(text);
      word.m_text = std::move(text);
      words.push_back(std::move(word));
      isAfterPreposition = false;
    }
    isAfterPreposition = isAfterPreposition || isPreposition;
  }
  return words;
}

// Returns true if some result has all the words that tell what is searched: "Calle de Toledo" for "calle toledo",
// but not "Calle de Algeciras" for "puerto de algeciras".
bool HasFullResult(Results const & results, std::vector<Word> const & words, bool isLastWordFinished)
{
  return std::any_of(results.begin(), results.end(), [&](Result const & result)
  {
    if (result.IsSuggest())
      return false;
    auto const resultWords = NormalizeAndTokenizeString(result.GetString() + ' ' + result.GetAddress());
    return std::all_of(words.begin(), words.end(), [&](Word const & word)
    {
      if (word.m_isCommon)
        return true;
      bool const isPrefix = !isLastWordFinished && &word == &words.back();
      return std::any_of(resultWords.begin(), resultWords.end(), [&](strings::UniString const & resultWord)
      { return isPrefix ? strings::StartsWith(resultWord, word.m_text) : resultWord == word.m_text; });
    });
  });
}
}  // namespace

std::vector<PlaceCandidate> GetPlaceCandidates(std::string_view query, std::string_view inputLocale,
                                               Results const & results)
{
  auto const words = GetWords(query, inputLocale);
  size_t const count = words.size();
  if (count < 2 || count > kMaxQueryWords || HasFullResult(results, words, query.ends_with(' ')))
    return {};

  bool const canGuess = results.GetCount() == results.GetSuggestsCount() &&
                        std::none_of(words.begin(), words.end(), [](Word const & word) { return word.m_isCategory; });

  std::vector<PlaceCandidate> candidates;
  for (bool const isGuess : {false, true})
  {
    if (isGuess && !canGuess)
      break;
    for (size_t size = std::min(kMaxPlaceWords, count - 1); size > 0; --size)
    {
      for (size_t i = 0; i + size <= count; ++i)
      {
        auto const begin = words.begin() + i;
        auto const end = begin + size;
        if (isGuess ? i != 0 : (end != words.end() && !begin->m_isAfterPreposition))
          continue;
        if (begin->m_isPreposition || std::prev(end)->m_isPreposition ||
            std::all_of(begin, end, [](Word const & word) { return word.m_isCommon; }))
          continue;

        PlaceCandidate candidate;
        candidate.m_isGuess = isGuess;
        for (auto it = begin; it != end; ++it)
          candidate.m_name.push_back(it->m_text);
        if (!base::IsExistIf(candidates, [&](auto const & c) { return c.m_name == candidate.m_name; }))
          candidates.push_back(std::move(candidate));
      }
    }
  }
  return candidates;
}

std::string ToSearchQuery(PlaceName const & place)
{
  std::string query;
  for (auto const & word : place)
    query += strings::ToUtf8(word) + ' ';
  return query;
}

bool IsSamePlaceName(std::string_view name, PlaceName const & place)
{
  bool same = false;
  strings::Tokenize(name, ";", [&](std::string_view n) { same = same || TokensVector(n).GetTokens() == place; });
  return same;
}

bool IsGoodPlace(PlaceCandidate const & candidate, PlaceMap const & placeMap)
{
  return !candidate.m_isGuess || feature::RankToPopulation(placeMap.m_rank) >= kMinGuessPopulation;
}

PlaceMapCallback::PlaceMapCallback(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter,
                                   PlaceName place, OnEnd onEnd)
  : m_dataSource(dataSource)
  , m_infoGetter(infoGetter)
  , m_place(std::move(place))
  , m_onEnd(std::move(onEnd))
{}

void PlaceMapCallback::operator()(Results const & results) const
{
  if (results.IsEndedNormal())
    m_onEnd(Find(results));
}

std::optional<PlaceMap> PlaceMapCallback::Find(Results const & results) const
{
  for (auto const & result : results)
  {
    if (result.GetResultType() != Result::Type::Feature)
      continue;

    auto const & id = result.GetFeatureID();
    FeaturesLoaderGuard const loader(m_dataSource, id.m_mwmId);
    auto ft = loader.GetFeatureByIndex(id.m_index);
    if (!ft)
      continue;

    auto const type = ftypes::IsLocalityChecker::Instance().GetType(*ft);
    if (type != ftypes::LocalityType::City && type != ftypes::LocalityType::Town)
      continue;

    // The search finds names with misprints and with extra words too.
    bool same = false;
    ft->ForEachName([&](int8_t, std::string_view name) { same = same || IsSamePlaceName(name, m_place); });
    if (!same)
      continue;

    auto countryId = m_infoGetter.GetRegionCountryId(result.GetFeatureCenter());
    if (storage::IsCountryIdValid(countryId))
      return PlaceMap{std::move(countryId), ft->GetRank()};
  }
  return {};
}
}  // namespace search

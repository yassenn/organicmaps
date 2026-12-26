#include "search/place_map_finder.hpp"

#include "search/ranking_utils.hpp"
#include "search/result.hpp"

#include "storage/country_info_getter.hpp"

#include "indexer/categories_holder.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/search_string_utils.hpp"

#include "platform/preferred_languages.hpp"

#include "base/stl_helpers.hpp"

#include <algorithm>
#include <utility>

namespace search
{
namespace
{
// Every name is a separate search, so limit their number for long queries.
size_t constexpr kMaxPlaceWords = 3;
size_t constexpr kMaxQueryWords = 8;

bool IsCategoryWord(strings::UniString const & word, std::vector<int8_t> const & locales,
                    CategoriesHolder const & categories)
{
  bool found = false;
  for (auto const locale : locales)
    categories.ForEachTypeByName(locale, word, [&found](uint32_t) { found = true; });
  return found;
}
}  // namespace

std::vector<PlaceName> GetPlaceNames(std::string_view query, std::string_view inputLocale,
                                     CategoriesHolder const & categories)
{
  std::vector<int8_t> locales = {CategoriesHolder::kEnglishCode};
  for (auto const code : {CategoriesHolder::MapLocaleToInteger(inputLocale),
                          CategoriesHolder::MapLocaleToInteger(languages::GetCurrentOrig())})
    if (code != CategoriesHolder::kUnsupportedLocaleCode)
      locales.push_back(code);

  TokensVector const queryWords(query);
  auto const & words = queryWords.GetTokens();
  size_t const count = words.size();
  if (count > kMaxQueryWords)
    return {};

  std::vector<bool> maybePlace;
  for (auto const & word : words)
    maybePlace.push_back(!strings::IsASCIINumeric(word) && !IsCategoryWord(word, locales, categories));

  std::vector<PlaceName> places;
  for (size_t size = std::min(kMaxPlaceWords, count); size > 0; --size)
  {
    if (size == count)
      continue;
    for (size_t i = 0; i + size <= count; ++i)
    {
      auto const flags = maybePlace.begin() + i;
      if (std::find(flags, flags + size, true) == flags + size)
        continue;
      PlaceName place(words.begin() + i, words.begin() + i + size);
      if (!base::IsExist(places, place))
        places.push_back(std::move(place));
    }
  }
  return places;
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

bool HasResultWithPlace(Results const & results, PlaceName const & place)
{
  return std::any_of(results.begin(), results.end(), [&place](Result const & result)
  {
    if (result.IsSuggest())
      return false;
    auto const words = NormalizeAndTokenizeString(result.GetString() + ' ' + result.GetAddress());
    return std::all_of(place.begin(), place.end(), [&words](auto const & word) { return base::IsExist(words, word); });
  });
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

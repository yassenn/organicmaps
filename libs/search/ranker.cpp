#include "search/ranker.hpp"

#include "search/emitter.hpp"
#include "search/geometry_utils.hpp"
#include "search/highlighting.hpp"
#include "search/model.hpp"
#include "search/pre_ranking_info.hpp"
#include "search/ranking_utils.hpp"
#include "search/token_slice.hpp"
#include "search/utils.hpp"

#include "indexer/brands_holder.hpp"
#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/road_shields_parser.hpp"
#include "indexer/search_string_utils.hpp"

#include "platform/localization.hpp"

#include "coding/string_utf8_multilang.hpp"

#include "base/logging.hpp"
#include "base/string_utils.hpp"

#include <algorithm>
#include <map>
#include <memory>
#include <numeric>
#include <optional>
#include <tuple>
#include <utility>
#include <vector>

namespace search
{
namespace
{
template <typename Slice>
void UpdateNameScores(std::string_view name, uint8_t lang, Slice const & slice, NameScores & bestScores)
{
  if (StringUtf8Multilang::IsAltOrOldName(lang))
    strings::Tokenize(name, ";", [&](std::string_view n) { bestScores.UpdateIfBetter(GetNameScores(n, lang, slice)); });
  else
    bestScores.UpdateIfBetter(GetNameScores(name, lang, slice));
}

template <typename Slice>
void UpdateNameScores(TokensVector & tokens, uint8_t lang, Slice const & slice, NameScores & bestScores)
{
  bestScores.UpdateIfBetter(GetNameScores(tokens, lang, slice));
}

// This function supports only street names like "abcdstrasse"/"abcd strasse".
/// @see Also FeatureNameInserter::AddDACHNames
std::vector<std::vector<strings::UniString>> ModifyDACHStreet(std::vector<strings::UniString> const & streetTokens)
{
  auto const size = streetTokens.size();
  ASSERT_GREATER(size, 0, ());

  std::vector<std::vector<strings::UniString>> result;
  for (auto const & sx : GetDACHStreets())
  {
    if (!strings::EndsWith(streetTokens.back(), sx.first))
      continue;

    if (streetTokens.back() == sx.first)
    {
      if (size == 1)
        return {};

      // "Abcd strasse" -> "abcdstrasse".
      result.emplace_back(streetTokens.begin(), streetTokens.end() - 1);
      result.back().back() += sx.first;

      // "Abcd strasse" -> "abcdstr".
      result.emplace_back(streetTokens.begin(), streetTokens.end() - 1);
      result.back().back() += sx.second;
      return result;
    }

    // "Abcdstrasse" -> "abcd strasse".
    auto const name = strings::UniString(streetTokens.back().begin(), streetTokens.back().end() - sx.first.size());
    result.push_back(streetTokens);
    result.back().back() = name;
    result.back().push_back(sx.first);

    // "Abcdstrasse" -> "abcdstr".
    result.push_back(streetTokens);
    result.back().back() = name + sx.second;
  }

  return result;
}

std::vector<strings::UniString> RemoveStreetSynonyms(std::vector<strings::UniString> const & tokens)
{
  std::vector<strings::UniString> res;
  for (auto const & e : tokens)
    if (!IsStreetSynonym(e))
      res.push_back(e);
  return res;
}

void RemoveDuplicatingLinear(std::vector<RankerResult> & results)
{
  // "Молодечно первомайская ул"; "Тюрли первомайская ул" should remain both :)
  double constexpr kDistSameStreetMeters = 3000.0;

  /// @todo This kind of filtering doesn't work properly in 2-dimension.
  /// - less makes X, Y, Z by GetLinearModelRank
  /// - equal doesn't recognize X == Z by PointDistance because of middle Y
  /// * Update Result::IsEqualFeature when will be fixed.

  auto const lessCmp = [](RankerResult const & r1, RankerResult const & r2)
  {
    if (r1.GetGeomType() != r2.GetGeomType())
      return r1.GetGeomType() < r2.GetGeomType();

    auto const & ri1 = r1.GetRankingInfo();
    auto const & ri2 = r2.GetRankingInfo();

    if (ri1.m_type != ri2.m_type)
      return ri1.m_type < ri2.m_type;

    if (r1.GetName() != r2.GetName())
      return r1.GetName() < r2.GetName();

    if (ri1.m_type == Model::TYPE_STREET)
    {
      if (ri1.m_classifType.street != ri2.m_classifType.street)
        return ri1.m_classifType.street < ri2.m_classifType.street;
    }
    else
    {
      uint32_t const t1 = r1.GetBestType();
      uint32_t const t2 = r2.GetBestType();
      if (t1 != t2)
        return t1 < t2;
    }

    // After unique, the better feature should be kept.
    return r1.GetLinearModelRank() > r2.GetLinearModelRank();
  };

  auto const equalCmp = [](RankerResult const & r1, RankerResult const & r2)
  {
    if (r1.GetGeomType() != feature::GeomType::Line || !r1.IsEqualBasic(r2))
      return false;

    auto const & ri1 = r1.GetRankingInfo();
    auto const & ri2 = r2.GetRankingInfo();
    if (ri1.m_type == Model::TYPE_STREET)
    {
      if (ri1.m_classifType.street != ri2.m_classifType.street)
        return false;
    }
    else
    {
      if (r1.GetBestType() != r2.GetBestType())
        return false;
    }

    // Note! Do compare for distance when filtering linear objects.
    // Otherwise we will skip the results for different parts of the map.
    return PointDistance(r1.GetCenter(), r2.GetCenter()) < kDistSameStreetMeters;
  };

  base::SortUnique(results, lessCmp, equalCmp);
}

bool IsCountryOrCity(ftypes::LocalityType type)
{
  switch (type)
  {
    using enum ftypes::LocalityType;
  case Country:  // fallthrough
  case City:     // fallthrough
  case Town: return true;
  default: return false;
  }
  UNREACHABLE();
}

// Another city can have the same name.
bool IsSameCity(m2::PointD const & p1, m2::PointD const & p2)
{
  double constexpr kMaxDistanceM = 25.0E3;
  return mercator::DistanceOnEarth(p1, p2) <= kMaxDistanceM;
}

}  // namespace

class RankerResultMaker
{
public:
  RankerResultMaker(Ranker & ranker, DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter,
                    ReverseGeocoder const & reverseGeocoder, Geocoder::Params const & params)
    : m_ranker(ranker)
    , m_dataSource(dataSource)
    , m_infoGetter(infoGetter)
    , m_reverseGeocoder(reverseGeocoder)
    , m_params(params)
    , m_isViewportMode(m_params.m_mode == Mode::Viewport)
  {}

  NameScores GetNameScores(FeatureType & ft, TokenRange const & range, Model::Type type) const
  {
    NameScores bestScores;

    TokenSlice const slice(m_params, range);
    TokenSliceNoCategories const sliceNoCategories(m_params, range);

    for (auto const lang : m_params.GetLangs())
    {
      std::string_view const name = ft.GetName(lang);
      if (name.empty())
        continue;

      auto const updateScore = [&](std::string_view name)
      {
        TokensVector vec(name);
        // Name consists of stop words only.
        if (vec.Size() == 0)
          return;

        UpdateNameScores(vec, lang, slice, bestScores);
        UpdateNameScores(vec, lang, sliceNoCategories, bestScores);

        /// @todo
        /// 1. Make sure that this conversion also happens for Address and POI results,
        /// where street is only one component.
        /// 2. Make an optimization: If there are no synonyms or "strasse", skip this step.
        /// 3. Short street synonym should be scored like full synonym ("AV.SAENZ 459" -> "Avenida SAENZ 459")
        if (type == Model::TYPE_STREET)
        {
          // Searching for "Santa Fe" should rank "Avenida Santa Fe" like FULL_MATCH or FULL_PREFIX, but not SUBSTRING.
          {
            TokensVector cleaned(RemoveStreetSynonyms(vec.GetTokens()));
            UpdateNameScores(cleaned, lang, slice, bestScores);
            UpdateNameScores(cleaned, lang, sliceNoCategories, bestScores);
          }

          for (auto & variant : ModifyDACHStreet(vec.GetTokens()))
          {
            TokensVector modified(std::move(variant));
            UpdateNameScores(modified, lang, slice, bestScores);
            UpdateNameScores(modified, lang, sliceNoCategories, bestScores);
          }
        }
      };

      if (StringUtf8Multilang::IsAltOrOldName(lang))
        strings::Tokenize(name, ";", [&updateScore](std::string_view n) { updateScore(n); });
      else
        updateScore(name);
    }

    if (type == Model::TYPE_BUILDING)
    {
      if (ft.GetGeomType() == feature::GeomType::Line)
      {
        // Sometimes we can get linear matches with postcode (instead of house number) here.
        // Because of _fake_ TYPE_BUILDING layer in MatchPOIsAndBuildings.
        if (m_ranker.m_reverseGeocoder.m_isAddressInterpol(ft))
        {
          // Separate case for addr:interpolation (Building + Line).
          ASSERT(!ft.GetRef().empty(), ());
          // Just assign SUBSTRING with no errors (was checked in HouseNumbersMatch).
          bestScores.UpdateIfBetter(NameScores(NameScore::SUBSTRING, ErrorsMade(0), false, 4));
        }
      }
      else
        UpdateNameScores(ft.GetHouseNumber(), StringUtf8Multilang::kDefaultCode, sliceNoCategories, bestScores);
    }

    if (m_ranker.m_typeResolver.m_isAirport(ft))
    {
      auto const iata = ft.GetMetadata(feature::Metadata::FMD_AIRPORT_IATA);
      if (!iata.empty())
        UpdateNameScores(iata, StringUtf8Multilang::kDefaultCode, sliceNoCategories, bestScores);
    }

    auto const op = ft.GetMetadata(feature::Metadata::FMD_OPERATOR);
    if (!op.empty())
      UpdateNameScores(op, StringUtf8Multilang::kDefaultCode, sliceNoCategories, bestScores);

    auto const brand = ft.GetMetadata(feature::Metadata::FMD_BRAND);
    if (!brand.empty())
    {
      indexer::ForEachLocalizedBrands(brand, [&](indexer::BrandsHolder::Brand::Name const & name)
      { UpdateNameScores(name.m_name, name.m_locale, sliceNoCategories, bestScores); });
    }

    if (type == Model::TYPE_STREET)
      for (auto const & shield : ftypes::GetRoadShieldsNames(ft))
        UpdateNameScores(shield, StringUtf8Multilang::kDefaultCode, sliceNoCategories, bestScores);

    return bestScores;
  }

  using Tokens = std::vector<strings::UniString>;

  struct CityNames
  {
    // True if one of the names is equal to the requested tokens.
    bool m_isMatched = false;
    // In all languages, the longest is the first.
    std::vector<Tokens> m_names;
    m2::PointD m_center;
  };

  // There are a lot of results in the same city, so load it once.
  CityNames const & GetCityNames(FeatureID const & id, TokenRange const & range)
  {
    auto const [it, isInserted] = m_cityNames.try_emplace({id, range});
    auto & res = it->second;
    if (!isInserted)
      return res;

    auto const city = LoadFeature(id);
    if (!city)
      return res;

    res.m_center = city->GetCenter();
    city->ForEachName([&](int8_t lang, std::string_view name)
    {
      if (StringUtf8Multilang::IsAltOrOldName(lang))
        return;

      auto tokens = TokensVector(name).GetTokens();
      if (tokens.empty())
        return;

      // Do not allow misprints and partly typed names here: "bar madr" is not about Madrid yet.
      if (!res.m_isMatched && tokens.size() == range.Size())
      {
        res.m_isMatched = true;
        for (size_t i = 0; i < tokens.size() && res.m_isMatched; ++i)
          res.m_isMatched = IsEqualToken(range.Begin() + i, tokens[i]);
      }
      res.m_names.push_back(std::move(tokens));
    });

    std::stable_sort(res.m_names.begin(), res.m_names.end(),
                     [](Tokens const & l, Tokens const & r) { return l.size() > r.size(); });
    return res;
  }

  bool IsEqualToken(size_t idx, strings::UniString const & text) const
  {
    return m_params.GetToken(idx).AnyOfOriginalOrSynonyms([&text](strings::UniString const & s) { return s == text; });
  }

  // Types of all categories that have the token in their names.
  std::vector<uint32_t> const & GetCategoryTypes(size_t idx)
  {
    if (m_categoryTypes.empty())
    {
      m_categoryTypes.resize(m_params.GetNumTokens());
      TokenSlice const allTokens(m_params, TokenRange(0, m_params.GetNumTokens()));
      ForEachCategoryType(QuerySlice(allTokens), m_ranker.m_params.m_categoryLocales, m_ranker.m_categories,
                          [this](size_t i, uint32_t type) { m_categoryTypes[i].push_back(type); });
      for (auto & types : m_categoryTypes)
        base::SortUnique(types);
    }

    return m_categoryTypes[idx];
  }

  // True if the token is a name of some categories, but the feature has no one of them.
  bool IsOtherCategoryToken(size_t idx, feature::TypesHolder const & featureTypes)
  {
    auto const & types = GetCategoryTypes(idx);
    return !types.empty() &&
           std::none_of(types.begin(), types.end(), [&](uint32_t t) { return featureTypes.HasWithSubclass(t); });
  }

  struct NameMatch
  {
    // True if the name has no other words, except the requested ones.
    bool IsFull() const { return m_isAllNameUsed && !m_isPrefixUsed; }

    // Less is better: misprints, then not finished word.
    size_t GetMismatch() const { return 2 * m_errorsMade.m_errorsMade + (m_isPrefixUsed ? 1 : 0); }

    ErrorsMade m_errorsMade{0};
    bool m_isAltOrOldName = false;
    bool m_isPrefixUsed = false;
    bool m_isAllNameUsed = false;
    // True if the first word of the name is matched.
    bool m_isFirstWordUsed = false;
  };

  // Checks that all |queryTokens| are matched by the different words of the |name| in any order.
  std::optional<NameMatch> MatchName(std::vector<size_t> const & queryTokens, TokensVector name)
  {
    NameMatch match;
    std::vector<bool> isUsed(name.Size(), false);
    size_t usedCount = 0;
    for (size_t const idx : queryTokens)
    {
      ErrorsMade errors;
      size_t bestIdx = 0;
      bool isPrefix = false;
      auto const update = [&](ErrorsMade const & e, size_t i, bool prefix)
      {
        if (e.IsBetterThan(errors))
        {
          errors = e;
          bestIdx = i;
          isPrefix = prefix;
        }
      };

      // Exact match is the most common and does not need the expensive DFA.
      for (size_t i = 0; i < name.Size() && !errors.IsValid(); ++i)
        if (!isUsed[i] && IsEqualToken(idx, name.Token(i)))
          update(ErrorsMade(0), i, false /* prefix */);

      if (!errors.IsValid())
      {
        auto const & token = m_params.GetToken(idx);
        for (size_t i = 0; i < name.Size(); ++i)
        {
          if (isUsed[i])
            continue;
          update(impl::GetErrorsMade(token, name.Token(i), name.DFA(i)), i, false /* prefix */);
          if (m_params.IsPrefixToken(idx))
            update(impl::GetPrefixErrorsMade(token, name.Token(i), name.DFA(i)), i, true /* prefix */);
        }
        if (!errors.IsValid())
          return {};
      }

      isUsed[bestIdx] = true;
      ++usedCount;
      match.m_isPrefixUsed |= isPrefix;
      match.m_errorsMade += errors;
    }
    match.m_isAllNameUsed = usedCount == name.Size();
    match.m_isFirstWordUsed = !isUsed.empty() && isUsed.front();
    return match;
  }

  // Checks that the feature's name has the city's name inside and that other tokens from |range| are matched by the
  // rest of the name.
  // City's name in the feature may be in another language: "Aéroport de Séville" for the "aéroport sevilla" query.
  std::optional<NameMatch> MatchCityInName(FeatureType & ft, CityNames const & city, TokenRange const & range,
                                           TokenRange const & cityRange)
  {
    std::vector<size_t> otherTokens;
    for (size_t const i : range)
      if (i < cityRange.Begin() || i >= cityRange.End())
        otherTokens.push_back(i);
    if (otherTokens.empty())
      return {};

    std::optional<NameMatch> best;
    auto const processName = [&](std::string_view name, bool isAltOrOldName)
    {
      Tokens rest = TokensVector(name).GetTokens();
      auto const isCityCut = std::any_of(city.m_names.begin(), city.m_names.end(), [&rest](Tokens const & cityName)
      {
        auto const it = std::search(rest.begin(), rest.end(), cityName.begin(), cityName.end());
        if (it == rest.end())
          return false;
        rest.erase(it, it + cityName.size());
        return true;
      });
      if (!isCityCut)
        return;

      auto match = MatchName(otherTokens, TokensVector(std::move(rest)));
      if (!match)
        return;
      match->m_isAltOrOldName = isAltOrOldName;

      auto const getKey = [](NameMatch const & m)
      { return std::make_tuple(m.m_isAltOrOldName, m.m_errorsMade.m_errorsMade, !m.IsFull()); };
      if (!best || getKey(*match) < getKey(*best))
        best = match;
    };

    for (auto const lang : m_params.GetLangs())
    {
      std::string_view const name = ft.GetName(lang);
      if (name.empty())
        continue;

      if (StringUtf8Multilang::IsAltOrOldName(lang))
        strings::Tokenize(name, ";", [&processName](std::string_view n) { processName(n, true); });
      else
        processName(name, false);
    }
    return best;
  }

  // Matches the whole query with the beginning of the name, so the "Sevilla" metro stop is not a match for "sevilla
  // station". "Pizzeria Napoli Gràcia" is a match for "pizzeria napoli", but other words before the requested ones mean
  // another object: "Bar Puerto de Algeciras".
  void SetNearNameMismatch(FeatureType & ft, RankerResult & res)
  {
    size_t const count = m_params.GetNumTokens();
    if (count < 2)
      return;

    std::vector<size_t> tokens(count);
    std::iota(tokens.begin(), tokens.end(), 0);

    for (auto const lang : m_params.GetLangs())
    {
      if (StringUtf8Multilang::IsAltOrOldName(lang))
        continue;
      auto name = TokensVector(ft.GetName(lang)).GetTokens();
      if (name.size() < count)
        continue;
      bool const isLonger = name.size() > count;
      name.resize(count);
      auto const match = MatchName(tokens, TokensVector(std::move(name)));
      if (!match)
        continue;

      auto const mismatch = match->GetMismatch();
      if (!res.m_nearNameMismatch ||
          std::tie(mismatch, isLonger) < std::tie(*res.m_nearNameMismatch, res.m_isNearNameLonger))
      {
        res.m_nearNameMismatch = mismatch;
        res.m_isNearNameLonger = isLonger;
      }
    }
  }

  void SetExactNameFlags(FeatureType & ft, m2::PointD const & center, RankingInfo const & info, RankerResult & res)
  {
    if (m_isViewportMode || info.m_categorialRequest)
      return;

    if (!Model::IsPoiOrBuilding(info.m_type) && info.m_type != Model::TYPE_UNCLASSIFIED)
      return;

    double constexpr kNearDistanceM = 50.0E3;
    if (mercator::DistanceOnEarth(center, m_ranker.m_params.m_pivot) <= kNearDistanceM)
      SetNearNameMismatch(ft, res);
    else if (info.m_cityInName)
      res.m_farNameMismatch = m_cityInNameMismatch;
  }

  // City (village) requested together with the feature.
  struct RequestedCity
  {
    FeatureID m_id;
    TokenRange m_range;
    // False, if the city's tokens are a part of the feature's tokens, because its name has them too.
    bool m_isSeparate = false;
  };

  static RequestedCity GetRequestedCity(PreRankingInfo const & preInfo)
  {
    if (!preInfo.m_cityId.IsValid())
      return {preInfo.m_cityInNameId, preInfo.m_cityInNameRange, false /* m_isSeparate */};

    auto range = preInfo.m_tokenRanges[Model::TYPE_CITY];
    if (range.Empty())
      range = preInfo.m_tokenRanges[Model::TYPE_VILLAGE];
    return {preInfo.m_cityId, range, true /* m_isSeparate */};
  }

  // The city can be followed by its region and country. Any other words mean another place.
  bool IsOnlyInCity(PreRankingInfo const & preInfo, RequestedCity const & city) const
  {
    size_t count = preInfo.InnermostTokenRange().Size();
    if (city.m_isSeparate)
      count += city.m_range.Size();
    for (auto const type : {Model::TYPE_STATE, Model::TYPE_COUNTRY})
      count += preInfo.m_tokenRanges[type].Size();
    return preInfo.m_isOnlyInCity || (city.m_id.IsValid() && !city.m_range.Empty() && count == m_params.GetNumTokens());
  }

  // True if the tokens are the main name of the hospital category: "hospital", "hôpital", but not "clinic".
  bool IsHospitalRequested(TokenRange const & range)
  {
    auto const [it, isInserted] = m_isHospitalRequested.try_emplace(range, false);
    if (isInserted)
    {
      uint32_t const type = classif().GetTypeByPath({"amenity", "hospital"});
      it->second = base::AnyOf(m_ranker.m_params.m_categoryLocales, [&](auto locale)
      {
        std::string name;
        if (!m_ranker.m_categories.GetNameByType(type, static_cast<int8_t>(locale), name))
          return false;
        auto const tokens = TokensVector(name).GetTokens();
        if (tokens.size() != range.Size())
          return false;
        for (size_t i = 0; i < tokens.size(); ++i)
          if (!IsEqualToken(range.Begin() + i, tokens[i]))
            return false;
        return true;
      });
    }
    return it->second;
  }

  // True for the hospital from the requested city, when only a hospital and a city are requested: "hospital madrid".
  bool IsHospitalInRequestedCity(m2::PointD const & center, feature::TypesHolder types, PreRankingInfo const & preInfo,
                                 RankingInfo const & info)
  {
    if (m_isViewportMode || info.m_categorialRequest || !info.m_allTokensUsed)
      return false;

    // Museums in the former hospitals can have both types.
    types.SortBySpec();
    if (!ResultTypeResolver::IsHospital(types.GetBestType()))
      return false;

    auto range = preInfo.InnermostTokenRange();
    auto const city = GetRequestedCity(preInfo);
    if (city.m_id.IsValid() && !city.m_isSeparate)
    {
      // Name with the city inside is matched by all the words, so leave only the words of the hospital.
      if (city.m_range.Begin() == range.Begin())
        range = TokenRange(city.m_range.End(), range.End());
      else if (city.m_range.End() == range.End())
        range = TokenRange(range.Begin(), city.m_range.Begin());
      else
        return false;
    }
    if (!IsOnlyInCity(preInfo, city) || !IsHospitalRequested(range))
      return false;

    // Features are matched by the limit rect of the city, which has neighbour cities inside.
    auto const * locality = m_ranker.m_localities.GetBestLocality(center);
    if (!locality)
      return false;
    if (city.m_id.IsValid())
      return locality->m_id == city.m_id;

    // Feature is matched by the street called after the city.
    size_t const count = m_params.GetNumTokens();
    TokenRange const cityRange = range.Begin() == 0 ? TokenRange(range.End(), count) : TokenRange(0, range.Begin());
    return cityRange.Size() + range.Size() == count && GetCityNames(locality->m_id, cityRange).m_isMatched;
  }

  // True if one of the names has all the requested words and nothing else.
  bool HasExactName(FeatureType & ft, std::vector<size_t> const & queryTokens)
  {
    auto const isExact = [&](std::string_view name)
    {
      auto const match = MatchName(queryTokens, TokensVector(name));
      return match && match->IsFull() && match->m_errorsMade.IsZero();
    };

    bool res = false;
    for (auto const lang : m_params.GetLangs())
    {
      std::string_view const name = ft.GetName(lang);
      if (StringUtf8Multilang::IsAltOrOldName(lang))
        strings::Tokenize(name, ";", [&](std::string_view n) { res = res || isExact(n); });
      else if (!name.empty())
        res = res || isExact(name);
    }
    return res;
  }

  // Sets flags for DemoteStops, when only a category and a city are requested: "hospital algeciras".
  void SetCategoryInCityFlags(FeatureType & ft, PreRankingInfo const & preInfo, RankingInfo const & info,
                              RankerResult & res)
  {
    if (m_isViewportMode || info.m_categorialRequest || !info.m_allTokensUsed)
      return;
    if (!Model::IsPoiOrBuilding(info.m_type) && info.m_type != Model::TYPE_UNCLASSIFIED)
      return;

    auto const city = GetRequestedCity(preInfo);
    std::vector<size_t> tokens;
    for (size_t const i : preInfo.InnermostTokenRange())
      if (!city.m_id.IsValid() || i < city.m_range.Begin() || i >= city.m_range.End())
        tokens.push_back(i);
    if (tokens.empty())
      return;

    auto const & featureTypes = res.GetTypes();
    bool isCategory = true;
    bool isOtherCategory = true;
    bool isStopRequested = false;
    // Types that have all the words in their names: only a fuel station for the "gas station".
    std::vector<uint32_t> commonTypes = GetCategoryTypes(tokens.front());
    for (size_t const i : tokens)
    {
      auto const & types = GetCategoryTypes(i);
      // Not a category, so it's a name.
      if (types.empty())
        return;

      isCategory &= base::AnyOf(types, [&](uint32_t t) { return featureTypes.HasWithSubclass(t); });
      isOtherCategory &= IsOtherCategoryToken(i, featureTypes);
      isStopRequested |= base::AnyOf(types, &ResultTypeResolver::IsStreetStop);
      base::EraseIf(commonTypes, [&](uint32_t t) { return !std::binary_search(types.begin(), types.end(), t); });
    }

    // "parada hospital", "taxi algeciras".
    if (isStopRequested)
      return;

    // Stops near airports and stations are useful too, so keep the order.
    if (base::AnyOf(commonTypes, &ResultTypeResolver::IsAirportOrStation))
      return;

    if (isCategory)
    {
      res.m_isCategoryInCity = IsOnlyInCity(preInfo, city);
    }
    else if (isOtherCategory && base::AnyOf(featureTypes, &ResultTypeResolver::IsStreetStop) &&
             !m_ranker.m_typeResolver.IsStation(featureTypes))
    {
      // Only hospitals from the requested city are above the stop, so it doesn't matter how the other words are
      // matched: the stop can be near the street called after the city. Two words can be the whole name of the stop,
      // but "hospital" is not enough.
      res.m_isStopByCategory = tokens.size() == 1 || !HasExactName(ft, tokens);
    }
  }

  // Feature with the city in its own name should be ranked not worse than other features in this city, so distance is
  // measured from the city's center for both. Near features with the same name are processed in PreferExactNames.
  // Streets are skipped, because "Calle Algeciras" is usually not in Algeciras.
  void UpdateByCityInName(FeatureType & ft, feature::TypesHolder const & featureTypes, m2::PointD const & center,
                          PreRankingInfo const & preInfo, RankingInfo & info)
  {
    // Distance doesn't matter for the viewport search, and all features are already in the viewport.
    if (m_isViewportMode || !ft.HasName() ||
        !(Model::IsPoiOrBuilding(info.m_type) || info.m_type == Model::TYPE_UNCLASSIFIED))
    {
      return;
    }

    auto const [cityId, cityRange, isSeparateCity] = GetRequestedCity(preInfo);
    if (!cityId.IsValid())
      return;

    // All the requested words should be in the feature's name or in the city, without streets, suburbs or missed words.
    auto const & range = preInfo.InnermostTokenRange();
    if (range.Size() + (isSeparateCity ? cityRange.Size() : 0) != m_params.GetNumTokens())
      return;

    auto const & cityNames = GetCityNames(cityId, cityRange);
    if (!cityNames.m_isMatched)
      return;

    auto const match = MatchCityInName(ft, cityNames, range, cityRange);
    if (!match)
      return;

    // The word is a category's name, but the feature has another type: car park or bus stop for the "hotel barcelona".
    for (size_t const i : range)
      if ((i < cityRange.Begin() || i >= cityRange.End()) && IsOtherCategoryToken(i, featureTypes))
        return;

    RankingInfo updated = info;
    updated.m_pureCats = false;

    updated.m_cityInName = true;
    updated.m_distanceToPivot = std::min(mercator::DistanceOnEarth(center, m_ranker.m_params.m_pivot),
                                         mercator::DistanceOnEarth(center, cityNames.m_center));

    if (match->IsFull())
      updated.m_nameScore = NameScore::FULL_MATCH;
    else if (match->m_isAltOrOldName != info.m_isAltOrOldName)
      updated.m_nameScore = NameScore::SUBSTRING;  // Previous score is for the other name.
    updated.m_errorsMade = match->m_errorsMade;
    // The same as for the pure categories: "Hôpital de Nice" is not a misprint for "hospital nice".
    if (!match->m_errorsMade.IsZero() && match->m_isFirstWordUsed && !match->m_isAltOrOldName &&
        IsHospitalInRequestedCity(center, featureTypes, preInfo, info))
    {
      updated.m_errorsMade = ErrorsMade(0);
    }
    updated.m_isAltOrOldName = match->m_isAltOrOldName;
    updated.m_matchedFraction = 1.0f;

    // The name can be matched better without the city: name = "Santa Justa", alt_name = "Sevilla-Santa Justa".
    if (updated.GetLinearModelRank() > info.GetLinearModelRank())
    {
      info = updated;
      m_cityInNameMismatch = match->GetMismatch();
    }
  }

  std::optional<RankerResult> operator()(PreRankerResult const & preResult)
  {
    m2::PointD center;
    std::string name;
    std::string country;

    auto ft = LoadFeature(preResult.GetId(), center, name, country);
    if (!ft)
      return {};

    RankerResult res(*ft, center, std::move(name), country);
    res.FillDetails(*ft, m_ranker.m_typeResolver.m_isBuilding(res.GetTypes()),
                    m_ranker.m_typeResolver.m_isHotel(res.GetTypes()));

    RankingInfo info;
    InitRankingInfo(*ft, center, preResult, info);

    if (info.m_type == Model::TYPE_STREET)
    {
      uint32_t const bestType = res.GetBestType(&m_params.m_preferredTypes);
      info.m_classifType.street = m_reverseGeocoder.m_isStreetOrSquare.GetSearchRank(bestType);

      /// @see Arbat_Address test.
      // "2" is a NameScore::FULL_PREFIX for "2-й Обыденский переулок", which is *very* high,
      // and suppresses building's rank, matched by house number.
      if (info.m_nameScore > NameScore::SUBSTRING)
      {
        auto const & range = info.m_tokenRanges[info.m_type];
        if (range.Size() == 1 && m_params.IsNumberTokens(range))
          info.m_nameScore = NameScore::SUBSTRING;
      }
    }
    else if (Model::IsPoiOrBuilding(info.m_type))
    {
      if (m_params.IsCategorialRequest())
      {
        // Update info.m_classifType.poi with the _best preferred_ type. Important for categorial request,
        // when the Feature maybe a restaurant and a toilet simultaneously.
        uint32_t const bestType = res.GetBestType(&m_params.m_preferredTypes);
        feature::TypesHolder typesHolder;
        typesHolder.Assign(bestType);
        info.m_classifType.poi = m_ranker.m_typeResolver.GetPoiType(typesHolder);

        // We do not compare result name and request for categorial requests, but we prefer named features
        // for Eat, Hotel or Shop categories. Toilets, stops, defibrillators, ... are equal w/wo names.

        if (info.m_classifType.poi != PoiType::Eat && info.m_classifType.poi != PoiType::Hotel &&
            info.m_classifType.poi != PoiType::ShopOrAmenity)
        {
          info.m_hasName = false;
        }
      }
      else
      {
        auto const & range = info.m_tokenRanges[Model::TYPE_BUILDING];
        if (m_params.IsRangeWithPrefix(range))
          res.SetHNPrefixMatch();
      }
    }

    info.m_rank = NormalizeRank(info.m_rank, info.m_type, center, country, m_ranker.m_typeResolver.m_isCapital(*ft),
                                !info.m_allTokensUsed);

    if (preResult.GetInfo().m_isCommonMatchOnly)
    {
      // Count tokens in Feature's name.
      auto normalized = NormalizeAndSimplifyString(res.GetName());
      PreprocessBeforeTokenization(normalized);
      int count = 0;
      SplitUniString(normalized, [&count](strings::UniString const &) { ++count; }, Delimiters());

      // Factor is a number of the rest, not common matched tokens in Feature' name. Bigger is worse.
      // Example when count == 0: UTH airport has empty name, but "ut" is a _common_ token.
      info.m_commonTokensFactor = std::min(3, std::max(0, count - int(info.m_tokenRanges[info.m_type].Size())));
    }

    SetExactNameFlags(*ft, center, info, res);
    SetCategoryInCityFlags(*ft, preResult.GetInfo(), info, res);
    res.SetRankingInfo(info, m_isViewportMode);
    if (m_params.m_useDebugInfo)
      res.m_dbgInfo = std::make_shared<RankingInfo>(std::move(info));

#ifdef SEARCH_USE_PROVENANCE
    res.m_provenance = preResult.GetProvenance();
#endif

    return res;
  }

private:
  bool IsSameLoader(FeatureID const & id) const { return (m_loader && m_loader->GetId() == id.m_mwmId); }

  std::unique_ptr<FeatureType> LoadFeature(FeatureID const & id)
  {
    if (!IsSameLoader(id))
      m_loader = std::make_unique<FeaturesLoaderGuard>(m_dataSource, id.m_mwmId);
    return LoadFeatureImpl(id, *m_loader);
  }

  static std::unique_ptr<FeatureType> LoadFeatureImpl(FeatureID const & id, FeaturesLoaderGuard & loader)
  {
    auto ft = loader.GetFeatureByIndex(id.m_index);
    if (ft)
    {
      ASSERT(id.IsValid(), ());
      ft->SetID(id);
    }
    return ft;
  }

  // For the best performance, incoming ids should be sorted by id.first (mwm file id).
  std::unique_ptr<FeatureType> LoadFeature(FeatureID const & id, m2::PointD & center, std::string & name,
                                           std::string & country)
  {
    auto ft = LoadFeature(id);
    if (!ft)
      return ft;

    // Country (region) name is a file name if feature isn't from World.mwm.
    ASSERT(m_loader && m_loader->GetId() == id.m_mwmId, ());
    if (m_loader->IsWorld())
      country.clear();
    else
      country = m_loader->GetCountryFileName();

    center = feature::GetCenter(*ft);
    m_ranker.GetBestMatchName(*ft, name);

    // Use brand instead of empty result name. If no brand try to use operator.
    if (!m_isViewportMode && name.empty())
    {
      if (auto const brand = ft->GetMetadata(feature::Metadata::FMD_BRAND); !brand.empty())
        name = platform::GetLocalizedBrandName(std::string{brand});
      else if (auto const op = ft->GetMetadata(feature::Metadata::FMD_OPERATOR); !op.empty())
        name = op;
    }

    /// @todo Ensure that we actually need to get and assign address here? Needed for the ranking?
    /// Why not to prolong until MakeResult? If yes, avoid reading street's FeatureType,
    /// since we already have addr.m_street.m_multilangName

    // Insert exact address (street and house number) instead of empty result name.
    if (!m_isViewportMode && name.empty())
    {
      feature::TypesHolder featureTypes(*ft);
      featureTypes.SortBySpec();

      if (!m_ranker.m_typeResolver.m_isAddress(featureTypes.GetBestType()))
        return ft;

      ReverseGeocoder::Address addr;
      if (m_reverseGeocoder.GetFeatureAddress(*ft, addr))
      {
        std::unique_ptr<FeatureType> streetFeature;

        // We can't change m_loader here, because of the following RankerResult. So do this trick:
        if (IsSameLoader(addr.m_street.m_id))
        {
          streetFeature = LoadFeatureImpl(addr.m_street.m_id, *m_loader);
        }
        else
        {
          auto loader = std::make_unique<FeaturesLoaderGuard>(m_dataSource, addr.m_street.m_id.m_mwmId);
          streetFeature = LoadFeatureImpl(addr.m_street.m_id, *loader);
        }

        if (streetFeature)
        {
          std::string streetName;
          m_ranker.GetBestMatchName(*streetFeature, streetName);
          name = addr.FormatStreetHN(streetName);
        }
      }
    }

    return ft;
  }

  void InitRankingInfo(FeatureType & ft, m2::PointD const & center, PreRankerResult const & res, RankingInfo & info)
  {
    auto const & preInfo = res.GetInfo();
    auto const & pivot = m_ranker.m_params.m_pivot;

    feature::TypesHolder featureTypes(ft);

    info.m_distanceToPivot = mercator::DistanceOnEarth(center, pivot);
    info.m_rank = preInfo.m_rank;
    info.m_popularity = preInfo.m_popularity;
    info.m_type = preInfo.m_type;
    if (Model::IsPoi(info.m_type))
      info.m_classifType.poi = m_ranker.m_typeResolver.GetPoiType(featureTypes);
    info.m_allTokensUsed = preInfo.m_allTokensUsed;
    info.m_numTokens = m_params.GetNumTokens();
    info.m_exactMatch = preInfo.m_exactMatch;
    info.m_categorialRequest = m_params.IsCategorialRequest();
    info.m_tokenRanges = preInfo.m_tokenRanges;

    // Own name of the feature, without names of its street, city, etc.
    NameScores ownScores;

    size_t totalLength = 0;
    for (size_t i = 0; i < m_params.GetNumTokens(); ++i)
      totalLength += m_params.GetToken(i).GetOriginal().size();
    // Avoid division by zero.
    if (totalLength == 0)
      totalLength = 1;

    if (m_params.IsCategorialRequest())
    {
      info.m_hasName = ft.HasName();
      if (!info.m_hasName)
      {
        info.m_hasName =
            ft.HasMetadata(feature::Metadata::FMD_OPERATOR) || ft.HasMetadata(feature::Metadata::FMD_BRAND);
      }
    }
    else
    {
      ownScores = GetNameScores(ft, preInfo.InnermostTokenRange(), info.m_type);

      auto nameScore = ownScores.m_nameScore;
      auto errorsMade = ownScores.m_errorsMade;
      bool isAltOrOldName = ownScores.m_isAltOrOldName;
      auto matchedLength = ownScores.m_matchedLength;

      // Check if the feature's postcode matches the postcode tokens in the query.
      // This distinguishes "Nero with postcode G4 9HS" from "Nero near postcode G4 9HS area".
      if (!preInfo.m_postcodeRange.Empty())
      {
        auto const & innerRange = preInfo.InnermostTokenRange();
        bool const postcodeOverlapsInnerRange =
            innerRange.Begin() < preInfo.m_postcodeRange.End() && preInfo.m_postcodeRange.Begin() < innerRange.End();

        if (!postcodeOverlapsInnerRange)
        {
          auto const postcode = ft.GetMetadata(feature::Metadata::FMD_POSTCODE);
          if (!postcode.empty())
          {
            TokenSlice const slice(m_params, preInfo.m_postcodeRange);
            NameScores pcScores;
            UpdateNameScores(postcode, StringUtf8Multilang::kDefaultCode, slice, pcScores);

            /// @todo Still not sure, put min (like for matched Streets/Cities below) or max (like LLM advises) here :)
            // nameScore = std::max(pcScores.m_nameScore, nameScore);
            errorsMade += pcScores.m_errorsMade;
            matchedLength += pcScores.m_matchedLength;
          }
        }
      }

      /// @note! All calls to ft.GetMetadata() or similar getters is UB after this moment.
      /// updateDependScore -> LoadFeature calls inside, which may replace m_loader and invalidate ft
      /// loader state (like m_loadInfo->m_metaDeserializer).

      auto const updateScoreForFeature = [&](FeatureType & ft, Model::Type type)
      {
        auto const & range = preInfo.m_tokenRanges[type];
        ASSERT(!range.Empty(), ());
        auto const scores = GetNameScores(ft, range, type);

        nameScore = std::min(nameScore, scores.m_nameScore);
        errorsMade += scores.m_errorsMade;
        if (scores.m_isAltOrOldName)
          isAltOrOldName = true;
        matchedLength += scores.m_matchedLength;
        return scores.m_nameScore;
      };

      auto const updateDependScore = [&](Model::Type type, uint32_t dependID)
      {
        if (info.m_type != type && dependID != IntersectionResult::kInvalidId)
        {
          if (auto p = LoadFeature({ft.GetID().m_mwmId, dependID}))
            updateScoreForFeature(*p, type);
        }
      };

      updateDependScore(Model::TYPE_STREET, preInfo.m_geoParts.m_street);
      updateDependScore(Model::TYPE_SUBURB, preInfo.m_geoParts.m_suburb);
      updateDependScore(Model::TYPE_COMPLEX_POI, preInfo.m_geoParts.m_complexPoi);

      if (preInfo.m_cityId.IsValid())
      {
        if (auto city = LoadFeature(preInfo.m_cityId))
        {
          auto type = Model::TYPE_CITY;
          if (preInfo.m_tokenRanges[type].Empty())
            type = Model::TYPE_VILLAGE;
          else
          {
            /// @todo Possible match by city AND village? What will be in preInfo.m_cityId?
            ASSERT(preInfo.m_tokenRanges[Model::TYPE_VILLAGE].Empty(), ());
          }

          NameScore cityNameScore = NameScore::ZERO;
          if (Model::IsLocalityType(info.m_type))
          {
            // Hack to promote results like "Nice France".
            // Otherwise, POIs with "France" token in name around the "Nice" city will be always on top.
            if (preInfo.m_allTokensUsed && preInfo.m_cityId == res.GetId() &&
                !(preInfo.m_tokenRanges[Model::TYPE_STATE].Empty() &&
                  preInfo.m_tokenRanges[Model::TYPE_COUNTRY].Empty()))
            {
              cityNameScore = GetNameScores(ft, preInfo.m_tokenRanges[type], type).m_nameScore;
            }
          }
          else
            cityNameScore = updateScoreForFeature(*city, type);

          // Update distance with matched city pivot if we have a _good_ city name score.
          // A bit controversial distance score reset, but lets try.
          // Other option is to combine old pivot distance and city distance.
          // See 'Barcelona_Carrers' test.
          // "San Francisco" query should not update rank for "Francisco XXX" street in "San YYY" village.
          if (cityNameScore == NameScore::FULL_MATCH)
            info.m_distanceToPivot = mercator::DistanceOnEarth(center, city->GetCenter());
        }
      }

      info.m_geoParts = preInfo.m_geoParts;

      info.m_nameScore = nameScore;
      info.m_errorsMade = errorsMade;
      info.m_isAltOrOldName = isAltOrOldName;
      info.m_matchedFraction = matchedLength / static_cast<float>(totalLength);

      /// @todo Also should add POI + nearby Street/Suburb/City.
      info.m_nearbyMatch = preInfo.m_geoParts.IsPoiAndComplexPoi();
    }

    CategoriesInfo const categoriesInfo(featureTypes, TokenSlice(m_params, preInfo.InnermostTokenRange()),
                                        m_ranker.m_params.m_categoryLocales, m_ranker.m_categories);

    info.m_pureCats = categoriesInfo.IsPureCategories();
    if (info.m_pureCats)
    {
      // Compare with previous values, in case if was assigned by street or locality.

      info.m_nameScore = NameScore::SUBSTRING;
      if (m_params.GetNumTokens() == preInfo.InnermostTokenRange().Size())
        info.m_nameScore = NameScore::FULL_PREFIX;

      ASSERT_LESS_OR_EQUAL(categoriesInfo.GetMatchedLength(), totalLength, (featureTypes));
      info.m_matchedFraction =
          std::max(info.m_matchedFraction, categoriesInfo.GetMatchedLength() / static_cast<float>(totalLength));
      if (!info.m_errorsMade.IsValid())
        info.m_errorsMade = ErrorsMade(0);

      // "Hospital Clínic" should not be worse than buildings and shops called "Hospital ...".
      if (info.m_nameScore == NameScore::SUBSTRING && ownScores.m_nameScore >= NameScore::FULL_PREFIX &&
          !ownScores.m_isAltOrOldName && IsHospitalInRequestedCity(center, featureTypes, preInfo, info))
      {
        info.m_nameScore = NameScore::FULL_PREFIX;
        // The category is matched exactly, so "Hôpital" is not a misprint for "hospital".
        ASSERT(ownScores.m_errorsMade.IsValid(), ());
        info.m_errorsMade.m_errorsMade -= ownScores.m_errorsMade.m_errorsMade;
      }
    }
    info.m_falseCats = categoriesInfo.IsFalseCategories();

    if (!info.m_categorialRequest)
      UpdateByCityInName(ft, featureTypes, center, preInfo, info);
  }

  uint16_t NormalizeRank(uint16_t rank, Model::Type type, m2::PointD const & center, std::string const & country,
                         bool isCapital, bool isRelaxed)
  {
    // Do not prioritize objects with population < 800. Same as RankToPopulation(rank) < 800, but faster.
    if (rank <= 70)
      return 0;

    if (isRelaxed)
      rank /= 5.0;

    switch (type)
    {
    case Model::TYPE_VILLAGE: return rank / 2.5;
    case Model::TYPE_CITY:
    {
      /// @todo Tried to reduce more (1.5), but important Famous_Cities_Rank test fails.
      if (isCapital || m_ranker.m_params.m_viewport.IsPointInside(center))
        return rank * 1.8;

      storage::CountryInfo info;
      if (country.empty())
        m_infoGetter.GetRegionInfo(center, info);
      else
        m_infoGetter.GetRegionInfo(country, info);
      if (!info.m_name.empty() && info.m_name == m_ranker.m_params.m_pivotRegion)
        return rank * 1.7;

      // Fallthrough like "STATE" for cities without info.
    }
      [[fallthrough]];
    case Model::TYPE_STATE: return rank / 1.5;
    case Model::TYPE_COUNTRY: return rank;

    default: return rank;
    }
  }

  Ranker & m_ranker;
  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  ReverseGeocoder const & m_reverseGeocoder;
  Geocoder::Params const & m_params;
  bool m_isViewportMode;
  // For the last feature with RankingInfo::m_cityInName.
  size_t m_cityInNameMismatch = 0;

  std::map<std::pair<FeatureID, TokenRange>, CityNames> m_cityNames;
  // Category types for each token of the query, filled on demand.
  std::vector<std::vector<uint32_t>> m_categoryTypes;
  std::map<TokenRange, bool> m_isHospitalRequested;

  std::unique_ptr<FeaturesLoaderGuard> m_loader;
};

Ranker::Ranker(DataSource const & dataSource, CitiesBoundariesTable const & boundariesTable,
               storage::CountryInfoGetter const & infoGetter, KeywordLangMatcher & keywordsScorer, Emitter & emitter,
               CategoriesHolder const & categories, std::vector<Suggest> const & suggests,
               VillagesCache & villagesCache, base::Cancellable const & cancellable)
  : m_reverseGeocoder(dataSource)
  , m_cancellable(cancellable)
  , m_keywordsScorer(keywordsScorer)
  , m_localities(dataSource, boundariesTable, villagesCache)
  , m_dataSource(dataSource)
  , m_infoGetter(infoGetter)
  , m_emitter(emitter)
  , m_categories(categories)
  , m_suggests(suggests)
{}

void Ranker::Init(Params const & params, Geocoder::Params const & geocoderParams)
{
  m_params = params;
  m_geocoderParams = geocoderParams;
  m_preRankerResults.clear();
  m_tentativeResults.clear();
  m_shownPlaces.clear();
  m_noSuggests = false;
}

void Ranker::Finish(bool cancelled)
{
  // The results should be updated by Geocoder before Finish call.
  m_emitter.Finish(cancelled);
}

std::string Ranker::ResolveAddress(RankerResult const & res) const
{
  std::string region, st_hn_post;

  storage::CountryId countryID;
  if (!m_typeResolver.IsSkipRegionInfo(res.GetBestType()) && res.GetCountryId(m_infoGetter, countryID))
    region = m_regionInfoGetter.GetLocalizedFullName(countryID);

  // Format full address only for suitable results.
  if (m_typeResolver.m_isAddressObject(res.GetTypes()))
  {
    ReverseGeocoder::Address addr;
    if (!(res.GetID().IsValid() && m_reverseGeocoder.GetExactAddress(res.GetID(), addr)))
      m_reverseGeocoder.GetNearbyAddress(res.GetCenter(), addr);

    /// @todo Print "near" for not exact addresses.
    /// Add some threshold for addr:interpolation or refactor ReverseGeocoder?
    if (addr.GetDistance() == 0)
      st_hn_post = addr.FormatAddress();
  }

  if (LocalityItem const * pLoc = m_localities.GetBestLocality(res.GetCenter()); pLoc)
  {
    /// @todo https://github.com/organicmaps/organicmaps/issues/2613
    std::string_view cityDefName;
    if (countryID.starts_with("China_") && pLoc->GetName(StringUtf8Multilang::kDefaultCode, cityDefName) &&
        (cityDefName.contains("Macau") || cityDefName.contains("Hong Kong")))
      region.clear();

    if (m_reverseGeocoder.m_isLocality.GetType(res.GetTypes()) == ftypes::LocalityType::None)
    {
      std::string city;
      if (pLoc->GetReadableName(city))
      {
        if (!region.empty())
          city += ", ";
        if (!region.starts_with(city))
          region = city + region;
      }
    }
  }

  return ReverseGeocoder::Join(st_hn_post, region);
}

Result Ranker::MakeResult(RankerResult const & rankerResult, bool needAddress, bool needHighlighting) const
{
  Result res(rankerResult.GetCenter(), rankerResult.m_str);

  if (needAddress)
    res.SetAddress(ResolveAddress(rankerResult));

  switch (rankerResult.GetResultType())
  {
  case RankerResult::Type::Feature:
  case RankerResult::Type::Building:
    res.FromFeature(rankerResult.GetID(), rankerResult.GetBestType(),
                    rankerResult.GetBestType(&m_params.m_preferredTypes), rankerResult.m_details);
    break;
  case RankerResult::Type::LatLon: res.SetType(Result::Type::LatLon); break;
  case RankerResult::Type::Postcode: res.SetType(Result::Type::Postcode); break;
  }

  // Coordinates and postcodes are parsed from the query as is.
  bool const isFeature = res.GetResultType() == Result::Type::Feature;
  res.SetErrorsMade(isFeature ? rankerResult.GetRankingInfo().m_errorsMade : ErrorsMade(0));

  if (needHighlighting)
    HighlightResult(m_params.m_query.m_tokens, m_params.m_query.m_prefix, res);

  res.SetRankingInfo(rankerResult.m_dbgInfo);

#ifdef SEARCH_USE_PROVENANCE
  res.SetProvenance(std::move(rankerResult.m_provenance));
#endif

  return res;
}

Result Ranker::MakeResult(FeatureType & ft, std::string const & countryFileName) const
{
  std::string name;
  GetBestMatchName(ft, name);

  RankerResult res(ft, feature::GetCenter(ft), std::move(name), countryFileName);
  res.FillDetails(ft, m_typeResolver.m_isBuilding(res.GetTypes()), m_typeResolver.m_isHotel(res.GetTypes()));
  auto result = MakeResult(res, m_params.m_needAddress, m_params.m_needHighlighting);
  // The query was not matched, so there is nothing to count misprints in.
  result.SetErrorsMade(ErrorsMade(0));
  return result;
}

void Ranker::SuggestStrings()
{
  // Prefix is only empty when tokens exceeds the max allowed. No point in giving suggestions then.
  if (m_params.m_query.m_prefix.empty() || !m_params.m_suggestsEnabled)
    return;

  std::string const prologue = DropLastToken(m_params.m_query.m_query);

  for (auto const locale : m_params.m_categoryLocales)
    MatchForSuggestions(m_params.m_query.m_prefix, locale, prologue);
}

void Ranker::UpdateResults(bool lastUpdate)
{
  /// @todo Looks strange to throw cancel exception here, because Search loop is quite simple (return is enough).
  /// Ranker->PreRanker->Geocoder->Processor.
  if (!lastUpdate)
    BailIfCancelled();

  /// @todo Unroll this function into loop here with Cancelled check.
  MakeRankerResults();
  PreferExactNames();
  RemoveDuplicatingLinear(m_tentativeResults);

  if (m_tentativeResults.empty())
    return;

  if (m_params.m_viewportSearch)
  {
    // https://github.com/organicmaps/organicmaps/issues/5566
    /// @todo https://github.com/organicmaps/organicmaps/issues/5251 Should review later
    // https://github.com/organicmaps/organicmaps/issues/4325
    // https://github.com/organicmaps/organicmaps/issues/4190
    // https://github.com/organicmaps/organicmaps/issues/3677

    auto & resV = m_tentativeResults;
    auto it = std::max_element(resV.begin(), resV.end(), base::LessBy(&RankerResult::GetLinearModelRank));
    double const lowestAllowed = it->GetLinearModelRank() - RankingInfo::GetLinearRankViewportThreshold();

    it = std::partition(resV.begin(), resV.end(),
                        [lowestAllowed](RankerResult const & r) { return r.GetLinearModelRank() >= lowestAllowed; });
    if (it != resV.end())
    {
      LOG(LDEBUG, ("Removed", std::distance(it, resV.end()), "viewport results."));
      resV.erase(it, resV.end());
    }
  }
  else
  {
    // Can get same Town features (from World) when searching in many MWMs.
    base::SortUnique(m_tentativeResults, [](RankerResult const & r1, RankerResult const & r2)
    {
      // Expect that linear rank is equal for the same features.
      return r1.GetLinearModelRank() > r2.GetLinearModelRank();
    }, base::EqualsBy(&RankerResult::GetID));

    ProcessSuggestions(m_tentativeResults);
    // Suggests are counted in the limit, so they should be already added.
    DemoteStops();
  }

  // Emit feature results.
  size_t count = m_emitter.GetResults().GetCount();
  size_t i = 0;
  for (; i < m_tentativeResults.size(); ++i)
  {
    if (!lastUpdate && count >= m_params.m_batchSize && !m_params.m_viewportSearch && !m_params.m_categorialRequest)
      break;

    if (!lastUpdate)
    {
      BailIfCancelled();

      // For categorial requests, it is usual that several batches arrive
      // in the first call to UpdateResults(). Emit them as soon as they are available
      // to improve responsiveness.
      if (count != 0 && count % m_params.m_batchSize == 0)
        m_emitter.Emit();
    }

    if (count >= m_params.m_limit)
      break;

    auto const & rankerResult = m_tentativeResults[i];

    /// @DebugNote
    // Uncomment for extended ranking print.
    // if (!m_params.m_viewportSearch)
    //  LOG(LDEBUG, (rankerResult));

    // Don't make move here in case of BailIfCancelled() throw. Objects in m_tentativeResults should remain valid.
    Result result = MakeResult(rankerResult, m_params.m_needAddress, m_params.m_needHighlighting);

    if (m_params.m_viewportSearch)
    {
      m_emitter.AddResultNoChecks(std::move(result));
      ++count;
    }
    else
    {
      if (m_emitter.AddResult(std::move(result)))
      {
        ++count;
        if (rankerResult.m_isCategoryInCity)
          m_shownPlaces.push_back(MakePlace(rankerResult));
      }
    }
  }

  /// @todo Use deque for m_tentativeResults?
  m_tentativeResults.erase(m_tentativeResults.begin(), m_tentativeResults.begin() + i);

  // The last update must be handled by a call to Finish().
  if (!lastUpdate)
  {
    BailIfCancelled();
    m_emitter.Emit();
  }
}

void Ranker::ClearCaches()
{
  m_localities.ClearCache();
}

void Ranker::SetLocale(std::string const & locale)
{
  m_regionInfoGetter.SetLocale(locale);
}

void Ranker::LoadCountriesTree()
{
  m_regionInfoGetter.LoadCountriesTree();
}

void Ranker::MakeRankerResults()
{
  LOG(LDEBUG, ("PreRankerResults number =", m_preRankerResults.size()));

  RankerResultMaker maker(*this, m_dataSource, m_infoGetter, m_reverseGeocoder, m_geocoderParams);
  for (auto const & r : m_preRankerResults)
  {
    auto p = maker(r);
    if (!p)
      continue;

    ASSERT(m_geocoderParams.m_mode != Mode::Viewport || m_geocoderParams.m_pivot.IsPointInside(p->GetCenter()), (r));

    // Do not filter any _duplicates_ here. Leave it for high level Results class.
    m_tentativeResults.push_back(std::move(*p));
  };

  m_preRankerResults.clear();
}

void Ranker::PreferExactNames()
{
  // Some results can be left from the previous batch, start from their own ranks.
  for (auto & r : m_tentativeResults)
  {
    r.m_finalRank -= r.m_exactNameBonus;
    r.m_exactNameBonus = 0.0;
  }

  // Moves all |isPreferred| results above the best |isOther| one and keeps their order.
  auto const prefer = [this](auto && isPreferred, auto && isOther)
  {
    std::optional<double> preferred, other;
    for (auto const & r : m_tentativeResults)
    {
      if (isPreferred(r))
        preferred = std::max(preferred.value_or(r.m_finalRank), r.m_finalRank);
      else if (isOther(r))
        other = std::max(other.value_or(r.m_finalRank), r.m_finalRank);
    }
    if (!preferred || !other || *preferred > *other)
      return;

    double constexpr kEps = 1.0E-6;
    double const delta = *other - *preferred + kEps;
    for (auto & r : m_tentativeResults)
    {
      if (isPreferred(r))
      {
        r.m_finalRank += delta;
        r.m_exactNameBonus += delta;
      }
    }
  };

  // "pizzeria napoli": the one next to the user is better than the same one in Napoli, if it's matched not worse.
  std::optional<size_t> farMismatch;
  RankerResult const * bestFar = nullptr;
  for (auto const & r : m_tentativeResults)
  {
    if (!r.m_farNameMismatch)
      continue;
    farMismatch = std::min(farMismatch.value_or(*r.m_farNameMismatch), *r.m_farNameMismatch);
    if (!bestFar || r.m_finalRank > bestFar->m_finalRank ||
        (r.m_finalRank == bestFar->m_finalRank && r.GetID() < bestFar->GetID()))
    {
      bestFar = &r;
    }
  }
  if (farMismatch)
  {
    // The bus stop "Puerto de Barcelona - Mar Mediterráneo" is not a port, unlike "Pizzeria Napoli Gràcia".
    auto const getKind = [](RankerResult const & r)
    { return Model::IsPoi(r.m_info.m_type) ? r.m_info.m_classifType.poi : PoiType::General; };
    auto const farKind = getKind(*bestFar);
    auto const isNear = [&](RankerResult const & r)
    {
      return r.m_nearNameMismatch && *r.m_nearNameMismatch <= *farMismatch &&
             (!r.m_isNearNameLonger || getKind(r) == farKind);
    };
    prefer(isNear, [](RankerResult const & r) { return r.m_farNameMismatch.has_value(); });
    // And "Pizzeria Napoli" is better than "Pizzeria Napoli Gràcia".
    prefer([&](RankerResult const & r) { return isNear(r) && !r.m_isNearNameLonger; }, isNear);
  }
}

Ranker::Place Ranker::MakePlace(RankerResult const & res) const
{
  return {res.GetCenter(), res.GetName(), res.GetBestType()};
}

void Ranker::DemoteStops()
{
  // Stops should not disappear in a big city.
  size_t constexpr kMaxPlacesAbove = 10;

  auto & results = m_tentativeResults;
  if (!base::AnyOf(results, [](RankerResult const & r) { return r.m_isStopByCategory; }))
    return;

  // All results that will be above, without duplicates, because they are not shown (see Result::IsEqualFeature).
  std::vector<Place> unique;
  for (auto const & r : m_emitter.GetResults())
    if (r.GetResultType() == Result::Type::Feature)
      unique.push_back({r.GetFeatureCenter(), r.GetString(), r.GetFeatureType()});

  // Already shown places, then the ones that will be shown.
  auto places = m_shownPlaces;
  std::vector<size_t> placeIndices(places.size(), 0);
  size_t const shownCount = m_emitter.GetResults().GetCount();
  size_t const limit = m_params.m_limit > shownCount ? m_params.m_limit - shownCount : 0;
  for (size_t i = 0, above = 0; i < results.size() && above < limit; ++i)
  {
    // Stops can be moved, so they don't hide the next places.
    if (results[i].m_isStopByCategory)
      continue;

    auto const type = results[i].GetResultType();
    if (type == RankerResult::Type::Feature || type == RankerResult::Type::Building)
    {
      auto const place = MakePlace(results[i]);
      auto const isDuplicate = [&place](Place const & p)
      {
        return p.m_type == place.m_type && p.m_name == place.m_name &&
               mercator::DistanceOnEarth(p.m_center, place.m_center) < 10.0;
      };
      if (base::AnyOf(unique, isDuplicate))
        continue;

      unique.push_back(place);
      if (results[i].m_isCategoryInCity)
      {
        places.push_back(place);
        placeIndices.push_back(i);
      }
    }
    ++above;
  }

  // Index of the last place that should be above -> indices of stops.
  std::map<size_t, std::vector<size_t>> stops;
  for (size_t i = 0; i < results.size(); ++i)
  {
    if (!results[i].m_isStopByCategory)
      continue;

    size_t count = 0;
    size_t last = i;
    for (size_t j = 0; j < places.size() && count < kMaxPlacesAbove; ++j)
    {
      if (IsSameCity(results[i].GetCenter(), places[j].m_center))
      {
        ++count;
        last = std::max(last, placeIndices[j]);
      }
    }
    if (last > i)
      stops[last].push_back(i);
  }
  if (stops.empty())
    return;

  std::vector<bool> isMoved(results.size(), false);
  for (auto const & [_, indices] : stops)
    for (size_t const i : indices)
      isMoved[i] = true;

  // Ranks and the order of all other results are the same.
  std::vector<RankerResult> ordered;
  ordered.reserve(results.size());
  for (size_t i = 0; i < results.size(); ++i)
  {
    if (!isMoved[i])
      ordered.push_back(std::move(results[i]));
    if (auto const it = stops.find(i); it != stops.end())
      for (size_t const j : it->second)
        ordered.push_back(std::move(results[j]));
  }
  results = std::move(ordered);
}

void Ranker::GetBestMatchName(FeatureType & f, std::string & name) const
{
  int8_t bestLang = StringUtf8Multilang::kUnsupportedLanguageCode;
  KeywordLangMatcher::Score bestScore;
  auto updateScore = [&](int8_t lang, std::string_view s, bool force)
  {
    // Ignore name for categorial requests.
    auto const score = m_keywordsScorer.CalcScore(lang, m_params.m_categorialRequest ? "" : s);
    if (force ? bestScore <= score : bestScore < score)
    {
      bestScore = score;
      name = s;
      bestLang = lang;
    }
  };

  auto bestNameFinder = [&](int8_t lang, std::string_view s)
  {
    if (StringUtf8Multilang::IsAltOrOldName(lang))
      strings::Tokenize(s, ";", [lang, &updateScore](std::string_view n) { updateScore(lang, n, true /* force */); });
    else
      updateScore(lang, s, true /* force */);

    // Default name should be written in the regional language.
    if (lang == StringUtf8Multilang::kDefaultCode)
    {
      auto const mwmInfo = f.GetID().m_mwmId.GetInfo();
      LangsBufferT mwmLangCodes;
      mwmInfo->GetRegionData().GetLanguages(mwmLangCodes);
      for (auto const l : mwmLangCodes)
        updateScore(l, s, false /* force */);
    }
  };
  UNUSED_VALUE(f.ForEachName(bestNameFinder));

  if (StringUtf8Multilang::IsAltOrOldName(bestLang))
  {
    std::string_view const readableName = f.GetReadableName();
    // Do nothing if alt/old name is the only name we have.
    if (readableName != name && !readableName.empty())
      name = std::string(readableName) + " (" + name + ")";
  }
}

void Ranker::MatchForSuggestions(strings::UniString const & token, int8_t locale, std::string const & prologue)
{
  for (auto const & suggest : m_suggests)
  {
    strings::UniString const & s = suggest.m_name;
    if (suggest.m_prefixLength <= token.size() && token != s  // do not push suggestion if it already equals to token
        && suggest.m_locale == locale                         // push suggestions only for needed language
        && strings::StartsWith(s, token))
    {
      std::string const utf8Str = strings::ToUtf8(s);
      Result r(utf8Str, prologue + utf8Str + " ");
      HighlightResult(m_params.m_query.m_tokens, m_params.m_query.m_prefix, r);
      m_emitter.AddResult(std::move(r));
    }
  }
}

void Ranker::ProcessSuggestions(std::vector<RankerResult> const & vec)
{
  if (m_noSuggests || m_params.m_query.m_prefix.empty() || !m_params.m_suggestsEnabled)
    return;

  if (!m_params.m_query.m_tokens.empty() && strings::IsASCIINumeric(m_params.m_query.m_prefix))
  {
    // Don't show numeric suggests when we have at least one result with HN prefix match.
    if (std::find_if(vec.begin(), vec.end(), [](RankerResult const & r) { return r.IsHNPrefixMatch(); }) != vec.end())
    {
      m_noSuggests = true;
      return;
    }
  }

  size_t added = 0;
  for (RankerResult const & r : vec)
  {
    if (added >= kMaxNumSuggests)
      break;

    /// @todo Add suburb to suggestions?
    auto const types = r.GetTypes();
    if (IsCountryOrCity(m_reverseGeocoder.m_isLocality.GetType(types)) || m_reverseGeocoder.m_isStreetOrSquare(types))
    {
      std::string suggestion = GetSuggestion(r.GetName(), m_params.m_query);
      if (!suggestion.empty())
      {
        // todo(@m) RankingInfo is lost here. Should it be?
        if (m_emitter.AddResult(
                Result(MakeResult(r, false /* needAddress */, true /* needHighlighting */), std::move(suggestion))))
        {
          ++added;
        }
      }
    }
  }
}

}  // namespace search

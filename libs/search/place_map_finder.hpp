#pragma once

#include "storage/storage_defines.hpp"

#include "base/string_utils.hpp"

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

class DataSource;

namespace storage
{
class CountryInfoGetter;
}

// Finds the map to download for a query like "puerto de Algeciras": the port is only in the regional map, but
// the city is in the World map. The words of the query that may name a place are looked up one group at a time
// with the usual downloader search.
//
// Many ordinary words are names of towns too ("best", "nice"), so the position in the query matters.
namespace search
{
class Results;

// Normalized words of a name without articles and stop words.
struct PlaceName
{
  bool operator==(PlaceName const &) const = default;

  // The article before the name. It should be the same, because "the center" and "el pueblo" are not the towns of
  // Center and Pueblo, but The Hague and El Puerto are towns.
  strings::UniString m_article;
  std::vector<strings::UniString> m_words;
};

struct PlaceCandidate
{
  bool IsSameLevel(PlaceCandidate const & rhs) const
  {
    return m_isGuess == rhs.m_isGuess && m_isAfterPreposition == rhs.m_isAfterPreposition &&
           m_name.m_words.size() == rhs.m_name.m_words.size();
  }

  PlaceName m_name;
  // "port of Algeciras ferry".
  bool m_isAfterPreposition = false;
  // The place is not after a preposition and is not the last one in the query: "Tanger Med port".
  bool m_isGuess = false;
};

// The map with a city or a town that has exactly the searched name.
struct PlaceMap
{
  storage::CountryId m_countryId;
  // Rank (population) of the place.
  uint8_t m_rank = 0;
  // A country or a state with the same name is a better match: "Peru" is hardly the town in Indiana, but "Granada" may
  // be the city and not Grenada.
  bool m_hasBiggerNamesake = false;
};

// Names to look up, the most probable first: the longest ones, then the guesses.
// Empty if |results| (of the usual search of the same query) already have what is searched. Guesses are made
// only if there are no results and no words of categories ("station", "pizza") in the query.
// The whole query is skipped: a place with this name is an ordinary search result.
std::vector<PlaceCandidate> GetPlaceCandidates(std::string_view query, std::string_view inputLocale,
                                               Results const & results);

// Query for the downloader search. It ends with a space, so the last word is not treated as an unfinished one.
std::string ToSearchQuery(PlaceName const & place);

// |name| may have several names separated by ';'.
bool IsSamePlaceName(std::string_view name, PlaceName const & place);

// An ordinary last word ("open today") is often a name of some town in a foreign language, so without a preposition
// only the local, international, English and |inputLang| names count.
bool IsSuitableLanguage(PlaceCandidate const & candidate, int8_t lang, int8_t inputLang);

// Small towns are not guessed and don't replace a country or a state with the same name.
bool IsGoodPlace(PlaceCandidate const & candidate, PlaceMap const & placeMap);

// Results callback of the downloader search for one name. Called on the search thread.
// Calls |onEnd| once, with the best ranked match, and doesn't call it for the cancelled search.
class PlaceMapCallback
{
public:
  using OnEnd = std::function<void(std::optional<PlaceMap>)>;

  PlaceMapCallback(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter,
                   PlaceCandidate candidate, std::string_view inputLocale, OnEnd onEnd);

  void operator()(Results const & results) const;

private:
  std::optional<PlaceMap> Find(Results const & results) const;

  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  PlaceCandidate m_candidate;
  int8_t m_inputLang;
  OnEnd m_onEnd;
};
}  // namespace search

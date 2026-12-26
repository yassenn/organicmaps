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

// Consecutive words of the query without stop words, normalized.
using PlaceName = std::vector<strings::UniString>;

struct PlaceCandidate
{
  // The place is the last one in the query or goes after a preposition: "hotel Tarifa", "port of Algeciras ferry".
  // Otherwise it is only a guess: "Tanger Med port".
  bool IsSameLevel(PlaceCandidate const & rhs) const
  {
    return m_isGuess == rhs.m_isGuess && m_name.size() == rhs.m_name.size();
  }

  PlaceName m_name;
  bool m_isGuess = false;
};

// The map with a city or a town that has exactly the searched name.
struct PlaceMap
{
  storage::CountryId m_countryId;
  // Rank (population) of the place.
  uint8_t m_rank = 0;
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

// Small towns are not guessed.
bool IsGoodPlace(PlaceCandidate const & candidate, PlaceMap const & placeMap);

// Results callback of the downloader search for one name. Called on the search thread.
// Calls |onEnd| once, with the best ranked match, and doesn't call it for the cancelled search.
class PlaceMapCallback
{
public:
  using OnEnd = std::function<void(std::optional<PlaceMap>)>;

  PlaceMapCallback(DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter, PlaceName place,
                   OnEnd onEnd);

  void operator()(Results const & results) const;

private:
  std::optional<PlaceMap> Find(Results const & results) const;

  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  PlaceName m_place;
  OnEnd m_onEnd;
};
}  // namespace search

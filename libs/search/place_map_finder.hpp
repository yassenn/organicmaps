#pragma once

#include "storage/storage_defines.hpp"

#include "base/string_utils.hpp"

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

class CategoriesHolder;
class DataSource;

namespace storage
{
class CountryInfoGetter;
}

// Finds the map to download for a query like "puerto de Algeciras": the port is only in the regional map, but
// the city is in the World map. The words of the query that may name a place are looked up one group at a time
// with the usual downloader search.
namespace search
{
class Results;

// Consecutive words of the query without stop words, normalized.
using PlaceName = std::vector<strings::UniString>;

// The map with a city or a town that has exactly the searched name.
struct PlaceMap
{
  storage::CountryId m_countryId;
  // Rank (population) of the place.
  uint8_t m_rank = 0;
};

// Names to look up, longest first. Words of categories ("station", "restaurant") are not places on their own.
// The whole query is skipped: a place with this name is an ordinary search result.
std::vector<PlaceName> GetPlaceNames(std::string_view query, std::string_view inputLocale,
                                     CategoriesHolder const & categories);

// Query for the downloader search. It ends with a space, so the last word is not treated as an unfinished one.
std::string ToSearchQuery(PlaceName const & place);

// |name| may have several names separated by ';'.
bool IsSamePlaceName(std::string_view name, PlaceName const & place);

// Returns true if some result has all words of |place| in its name or address.
bool HasResultWithPlace(Results const & results, PlaceName const & place);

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

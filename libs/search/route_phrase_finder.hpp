#pragma once

#include "search/engine.hpp"
#include "search/mode.hpp"
#include "search/search_params.hpp"

#include "storage/storage_defines.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/point2d.hpp"

#include "base/string_utils.hpp"

#include <cstdint>
#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

class DataSource;

namespace storage
{
class CountryInfoGetter;
}

// Finds both ends of the route in a query like "Terrassa to Algeciras" or "de Terrassa a Algeciras".
// Uses the usual search in the maps on the device: the World map and the downloaded ones.
namespace search
{
class Results;

struct RoutePhrase
{
  bool operator==(RoutePhrase const &) const = default;

  std::string m_from;
  // "de" may be a part of the name: "De Haan". Then this is the name with it, otherwise it is empty.
  std::string m_fromWithPreposition;
  std::string m_to;
  // The query ends with a space.
  bool m_isToFinished = false;
};

// All ways to split |query|: "A Coruña a Vigo" has a separator that may be a part of the name.
std::vector<RoutePhrase> SplitRoutePhrase(std::string_view query);

// The better match, the greater value.
enum class PlaceMatch : uint8_t
{
  None,
  // The name starts with the typed text.
  Prefix,
  // One of two names joined with a hyphen: "Vitoria" for "Vitoria-Gasteiz".
  Part,
  Full
};

bool IsArticle(strings::UniString const & word);

// |name| may have several names separated by ';' or '/'. Case, diacritics and the article of |name| don't matter.
PlaceMatch MatchPlaceName(std::string_view name, std::string_view typed, bool isFinished);

struct RoutePlace
{
  std::string m_name;
  m2::PointD m_center;
  storage::CountryId m_countryId;
  // Rank (population) of the place.
  uint8_t m_rank = 0;
  PlaceMatch m_match = PlaceMatch::None;
  FeatureID m_featureId;
};

// What is looked up for one end of the route.
struct PlaceQuery
{
  std::string m_name;
  std::string m_nameWithPreposition;
  bool m_isFinished = true;
};

// The parts of the lookup of one town, also used to find its port. Towns of the whole world are in the World map
// (Mode::Downloader), villages are only in the downloaded ones (Mode::Everywhere).
SearchParams MakePlaceSearchParams(SearchParams params, PlaceQuery const & query, Mode mode);
// Called on the search thread.
std::vector<RoutePlace> GetRoutePlaces(Results const & results, PlaceQuery const & query, DataSource const & dataSource,
                                       storage::CountryInfoGetter const & infoGetter);
std::vector<m2::PointD> GetUserPoints(SearchParams const & params);
// A known town with the name matched like |match|. If it is the full name, there is no need to look for villages.
bool HasKnownTownNearby(std::vector<RoutePlace> const & places, std::vector<m2::PointD> const & userPoints,
                        PlaceMatch match = PlaceMatch::Full);
// The biggest and nearest one, by the same rules as in ChooseRoute().
std::optional<RoutePlace> ChoosePlace(std::vector<RoutePlace> const & places,
                                      std::vector<m2::PointD> const & userPoints);

struct PhraseRoute
{
  RoutePlace m_from;
  RoutePlace m_to;
};

// Drops unfinished names if there are finished ones. If there are several places with the same name, then big ones that
// are close to each other and to the user are preferred: "Barcelona to Valencia" is not about the bigger Valencia in
// Venezuela. |userPoints| are the position of the user and the center of the shown map, if known.
// Returns nothing if both names mean the same place.
std::optional<PhraseRoute> ChooseRoute(std::vector<RoutePlace> const & from, std::vector<RoutePlace> const & to,
                                       std::vector<m2::PointD> const & userPoints);

// Must be used from the UI thread only. Searches on the threads of the engine.
class RoutePhraseFinder
{
public:
  using RunUITask = std::function<void(std::function<void()>)>;
  using OnEnd = std::function<void(std::optional<PhraseRoute> const &)>;

  RoutePhraseFinder(Engine & engine, DataSource const & dataSource, storage::CountryInfoGetter const & infoGetter,
                    RunUITask runUITask);
  ~RoutePhraseFinder();

  // Returns false and doesn't call |onEnd| if the query of |params| is not like a phrase about a route.
  // Otherwise calls |onEnd| once on the UI thread, if it was not cancelled. Cancels the previous request.
  // The locale, the viewport and the position are taken from |params| too.
  bool Find(SearchParams params, OnEnd onEnd);
  void Cancel();

private:
  struct Request;

  void SearchNext();
  void OnPlacesFound(std::vector<RoutePlace> && places);

  Engine & m_engine;
  DataSource const & m_dataSource;
  storage::CountryInfoGetter const & m_infoGetter;
  RunUITask m_runUITask;

  std::shared_ptr<Request> m_request;
};

std::string DebugPrint(RoutePhrase const & phrase);
std::string DebugPrint(PlaceMatch match);
}  // namespace search

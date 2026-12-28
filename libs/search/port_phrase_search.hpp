#pragma once

#include "search/engine.hpp"
#include "search/search_params.hpp"

#include <memory>
#include <string>
#include <string_view>

class DataSource;

namespace storage
{
class CountryInfoGetter;
}

// Puts the port of the town first for a query like "port of Algeciras", "port d'Algésiras" or "puerto de Barcelona".
// The port has only the local name on the map, so the usual search doesn't find it in other languages.
namespace search
{
// Returns the normalized name of the town or an empty string if |query| is not such a phrase.
std::string GetPortTown(std::string_view query);

// Looks for the port of |town| in the maps on the device, then runs the usual search with |params|. All of it is one
// request for the engine, so the port is known before the first results are shown.
std::weak_ptr<ProcessorHandle> SearchWithPort(Engine & engine, DataSource const & dataSource,
                                              storage::CountryInfoGetter const & infoGetter, std::string town,
                                              SearchParams params);
}  // namespace search

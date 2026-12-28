#include "search/port_phrase_search.hpp"

#include <utility>

namespace search
{
std::string GetPortTown(std::string_view)
{
  return {};
}

std::weak_ptr<ProcessorHandle> SearchWithPort(Engine & engine, DataSource const &, storage::CountryInfoGetter const &,
                                              std::string, SearchParams params)
{
  return engine.Search(std::move(params));
}
}  // namespace search

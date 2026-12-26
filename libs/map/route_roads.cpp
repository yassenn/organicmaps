#include "map/route_roads.hpp"

#include <algorithm>

namespace route_roads
{
std::string EncodeRefs(size_t count, std::function<std::string const &(size_t)> const & refOf)
{
  std::string out;
  for (size_t i = 0; i < count;)
  {
    std::string const & ref = refOf(i);
    size_t j = i + 1;
    while (j < count && refOf(j) == ref)
      ++j;
    out += std::to_string(j - i);
    out += '\t';
    size_t const start = out.size();
    out += ref;
    std::replace_if(out.begin() + start, out.end(), [](char c) { return c == '\t' || c == '\n'; }, ' ');
    out += '\n';
    i = j;
  }
  return out;
}
}  // namespace route_roads

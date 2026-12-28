#include "testing/testing.hpp"

#include "search/port_phrase_search.hpp"

namespace port_phrase_search_tests
{
using search::GetPortTown;

UNIT_TEST(PortPhrase_Forms)
{
  for (auto const query :
       {"port of Algeciras", "port of Algeciras ", "  PORT  of   algeciras", "port d'Algeciras", "port d’Algeciras",
        "port d algeciras", "port de Algeciras", "puerto de Algeciras", "Puerto de ALGECIRAS ", "harbour of Algeciras",
        "harbor of Algeciras", "port\u00A0of Algeciras"})
    TEST_EQUAL(GetPortTown(query), "algeciras", (query));

  TEST_EQUAL(GetPortTown("port d'Algésiras"), "algesiras", ());
  TEST_EQUAL(GetPortTown("puerto de cadiz"), GetPortTown("puerto de Cádiz"), ());
  TEST_EQUAL(GetPortTown("puerto de la Línea de la Concepción"), "la linea de la concepcion", ());
  // An unfinished name is not known to be unfinished here.
  TEST_EQUAL(GetPortTown("port of alge"), "alge", ());
}

UNIT_TEST(PortPhrase_NotPhrases)
{
  for (auto const query : {"",
                           " ",
                           "port",
                           "port ",
                           "puerto",
                           "port of",
                           "port of ",
                           "puerto de",
                           "puerto de la",
                           "puerto de la ",
                           "port d'",
                           "port d'A",
                           "calle port",
                           "bar port",
                           "port said",
                           "port vell",
                           "puerto real",
                           "el puerto",
                           "hospital algeciras",
                           "Algeciras port",
                           "port Algeciras",
                           "puerto Algeciras",
                           "the port of Algeciras",
                           "puerto del Rosario",
                           "puerto of Algeciras",
                           "calle puerto de Algeciras",
                           "airport of Barcelona",
                           "ports of Barcelona",
                           "porto de Vigo",
                           "bay of Algeciras",
                           "port of a b c d e f g h i j k l"})
    TEST_EQUAL(GetPortTown(query), "", (query));
}
}  // namespace port_phrase_search_tests

#include "testing/testing.hpp"

#include "map/transit/transit_display.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"

#include <set>
#include <string>

namespace transit_display_tests
{
UNIT_TEST(TransitDisplay_TypesOfLines)
{
  TEST_EQUAL(GetTransitType("subway"), TransitType::Subway, ());
  TEST_EQUAL(GetTransitType("light_rail"), TransitType::LightRail, ());
  TEST_EQUAL(GetTransitType("train"), TransitType::Train, ());
  TEST_EQUAL(GetTransitType("rail"), TransitType::Train, ());
  TEST_EQUAL(GetTransitType("tram"), TransitType::Tram, ());
  TEST_EQUAL(GetTransitType("bus"), TransitType::Bus, ());
  TEST_EQUAL(GetTransitType("trolleybus"), TransitType::Trolleybus, ());
  TEST_EQUAL(GetTransitType("ferry"), TransitType::Ferry, ());
}

UNIT_TEST(TransitDisplay_UnknownTypeIsNeutral)
{
  for (auto const * type : {"", "hyperloop", "Bus", "subway "})
    TEST_EQUAL(GetTransitType(type), TransitType::Unknown, (type));
  TEST_EQUAL(DebugPrint(TransitType::Unknown), "Unknown", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Unknown), "transit_other", ());
}

UNIT_TEST(TransitDisplay_SymbolsOfTypes)
{
  TEST_EQUAL(kTransitSymbols.at(TransitType::Bus), "transit_bus", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Trolleybus), "transit_bus", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Tram), "transit_tram", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::LightRail), "transit_light_rail", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Train), "transit_train", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Ferry), "transit_ferry", ());

  for (auto type = static_cast<uint32_t>(TransitType::Subway); type <= static_cast<uint32_t>(TransitType::Unknown);
       ++type)
    TEST_EQUAL(kTransitSymbols.count(static_cast<TransitType>(type)), 1, (type));
}

// CreateTransitMarks needs the size of every symbol, so all of them have to be in the skins of every density.
UNIT_TEST(TransitDisplay_SymbolsAreInSkins)
{
  std::set<std::string> symbols;
  for (auto const & [_, symbol] : kTransitSymbols)
    symbols.insert(symbol);

  for (std::string const density : {"mdpi", "hdpi", "xhdpi", "6plus", "xxhdpi", "xxxhdpi"})
  {
    for (std::string const theme : {"light", "dark"})
    {
      std::string skins;
      for (std::string const skin : {"symbols", "night3d-symbols"})
      {
        std::string xml;
        GetPlatform().GetReader("symbols/" + density + "/" + theme + "/" + skin + ".xml")->ReadAsString(xml);
        skins += xml;
      }
      for (auto const & symbol : symbols)
        for (std::string const suffix : {"-s", "-m"})
          TEST(skins.find("name=\"" + symbol + suffix + "\"") != std::string::npos, (density, theme, symbol + suffix));
    }
  }
}
}  // namespace transit_display_tests

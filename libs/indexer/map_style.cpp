#include "indexer/map_style.hpp"

#include "base/assert.hpp"

MapStyle const kDefaultMapStyle = MapStyleDefaultLight;

MapStyle MapStyleFromSettings(std::string const & str)
{
  // MapStyleMerged is service style. It's unavailable for users.
  if (str == "MapStyleDefaultLight")
    return MapStyleDefaultLight;
  else if (str == "MapStyleDefaultDark")
    return MapStyleDefaultDark;
  else if (str == "MapStyleVehicleLight")
    return MapStyleVehicleLight;
  else if (str == "MapStyleVehicleDark")
    return MapStyleVehicleDark;
  else if (str == "MapStyleOutdoorsLight")
    return MapStyleOutdoorsLight;
  else if (str == "MapStyleOutdoorsDark")
    return MapStyleOutdoorsDark;

  return kDefaultMapStyle;
}

std::string MapStyleToString(MapStyle mapStyle)
{
  switch (mapStyle)
  {
  case MapStyleDefaultDark: return "MapStyleDefaultDark";
  case MapStyleDefaultLight: return "MapStyleDefaultLight";
  case MapStyleMerged: return "MapStyleMerged";
  case MapStyleVehicleDark: return "MapStyleVehicleDark";
  case MapStyleVehicleLight: return "MapStyleVehicleLight";
  case MapStyleOutdoorsDark: return "MapStyleOutdoorsDark";
  case MapStyleOutdoorsLight: return "MapStyleOutdoorsLight";
  case MapStyleDefaultNight3d: return "MapStyleDefaultNight3d";
  case MapStyleVehicleNight3d: return "MapStyleVehicleNight3d";
  case MapStyleOutdoorsNight3d: return "MapStyleOutdoorsNight3d";
  case MapStyleDefaultDay3d: return "MapStyleDefaultDay3d";
  case MapStyleVehicleDay3d: return "MapStyleVehicleDay3d";
  case MapStyleOutdoorsDay3d: return "MapStyleOutdoorsDay3d";

  case MapStyleCount: break;
  }
  ASSERT(false, ());
  return std::string();
}

std::string DebugPrint(MapStyle mapStyle)
{
  return MapStyleToString(mapStyle);
}

bool MapStyleIsDark(MapStyle mapStyle)
{
  for (auto const darkStyle : {MapStyleDefaultDark, MapStyleVehicleDark, MapStyleOutdoorsDark})
    if (mapStyle == darkStyle)
      return true;
  return MapStyleIsNight3d(mapStyle);
}

MapStyle GetDarkMapStyleVariant(MapStyle mapStyle)
{
  if (MapStyleIsDark(mapStyle) || mapStyle == MapStyleMerged)
    return mapStyle;

  switch (GetBaseMapStyle(mapStyle))
  {
  case MapStyleDefaultLight: return MapStyleDefaultDark;
  case MapStyleVehicleLight: return MapStyleVehicleDark;
  case MapStyleOutdoorsLight: return MapStyleOutdoorsDark;
  default: CHECK(false, ()); return MapStyleDefaultDark;
  }
}

MapStyle GetLightMapStyleVariant(MapStyle mapStyle)
{
  if (!MapStyleIsDark(mapStyle))
    return mapStyle;

  switch (GetBaseMapStyle(mapStyle))
  {
  case MapStyleDefaultDark: return MapStyleDefaultLight;
  case MapStyleVehicleDark: return MapStyleVehicleLight;
  case MapStyleOutdoorsDark: return MapStyleOutdoorsLight;
  default: CHECK(false, ()); return MapStyleDefaultLight;
  }
}

bool MapStyleIsNight3d(MapStyle mapStyle)
{
  return mapStyle == MapStyleDefaultNight3d || mapStyle == MapStyleVehicleNight3d ||
         mapStyle == MapStyleOutdoorsNight3d;
}

bool MapStyleIsDay3d(MapStyle mapStyle)
{
  return mapStyle == MapStyleDefaultDay3d || mapStyle == MapStyleVehicleDay3d || mapStyle == MapStyleOutdoorsDay3d;
}

MapStyle Get3dLookMapStyleVariant(MapStyle mapStyle)
{
  switch (mapStyle)
  {
  case MapStyleDefaultDark: return MapStyleDefaultNight3d;
  case MapStyleVehicleDark: return MapStyleVehicleNight3d;
  case MapStyleOutdoorsDark: return MapStyleOutdoorsNight3d;
  case MapStyleDefaultLight: return MapStyleDefaultDay3d;
  case MapStyleVehicleLight: return MapStyleVehicleDay3d;
  case MapStyleOutdoorsLight: return MapStyleOutdoorsDay3d;
  default: return mapStyle;
  }
}

MapStyle GetBaseMapStyle(MapStyle mapStyle)
{
  switch (mapStyle)
  {
  case MapStyleDefaultNight3d: return MapStyleDefaultDark;
  case MapStyleVehicleNight3d: return MapStyleVehicleDark;
  case MapStyleOutdoorsNight3d: return MapStyleOutdoorsDark;
  case MapStyleDefaultDay3d: return MapStyleDefaultLight;
  case MapStyleVehicleDay3d: return MapStyleVehicleLight;
  case MapStyleOutdoorsDay3d: return MapStyleOutdoorsLight;
  default: return mapStyle;
  }
}

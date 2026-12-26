#pragma once

#include <string>

enum MapStyle
{
  MapStyleDefaultLight = 0,
  MapStyleDefaultDark = 1,
  MapStyleMerged = 2,
  MapStyleVehicleLight = 3,
  MapStyleVehicleDark = 4,
  MapStyleOutdoorsLight = 5,
  MapStyleOutdoorsDark = 6,
  // "3D driving look" variants: night3d of the dark styles, day3d of the light ones. Internal: picked by the engine
  // over the saved style, never saved to settings or passed to the UI (see map/night3d_look.hpp).
  MapStyleDefaultNight3d = 7,
  MapStyleVehicleNight3d = 8,
  MapStyleOutdoorsNight3d = 9,
  MapStyleDefaultDay3d = 10,
  MapStyleVehicleDay3d = 11,
  MapStyleOutdoorsDay3d = 12,
  // Add new map style here

  // Specifies number of MapStyle enum values, must be last
  MapStyleCount
};

extern MapStyle const kDefaultMapStyle;

extern MapStyle MapStyleFromSettings(std::string const & str);
extern std::string MapStyleToString(MapStyle mapStyle);
extern std::string DebugPrint(MapStyle mapStyle);
extern bool MapStyleIsDark(MapStyle mapStyle);
extern MapStyle GetDarkMapStyleVariant(MapStyle mapStyle);
extern MapStyle GetLightMapStyleVariant(MapStyle mapStyle);
extern bool MapStyleIsNight3d(MapStyle mapStyle);
extern bool MapStyleIsDay3d(MapStyle mapStyle);
/// Dark style -> its night3d variant, light style -> its day3d variant, any other style is returned as is.
extern MapStyle Get3dLookMapStyleVariant(MapStyle mapStyle);
/// Night3d or day3d variant -> the style it stands for, any other style is returned as is.
extern MapStyle GetBaseMapStyle(MapStyle mapStyle);

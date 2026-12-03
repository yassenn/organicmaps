package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the preference-key contract between the hazard settings store and
 * prefs_hazards.xml. SCA-26: the screen once looked up "fixed_camera" (the
 * bare wire name) while the XML defines "hazards_fixed_camera", crashing
 * Settings -> Hazards with "Can't get preference by key: fixed_camera".
 */
class HazardSettingsKeysTest {
  @Test
  fun prefKeysMatchXmlKeys() {
    // These strings must equal the android:key values in
    // app/src/main/res/xml/prefs_hazards.xml (PreferenceCategory "Show and
    // warn for this type").
    assertEquals("hazards_fixed_camera", prefKey(HazardType.FIXED_CAMERA))
    assertEquals("hazards_mobile_camera", prefKey(HazardType.MOBILE_CAMERA))
    assertEquals("hazards_police", prefKey(HazardType.POLICE))
    assertEquals("hazards_accident", prefKey(HazardType.ACCIDENT))
    assertEquals("hazards_hazard", prefKey(HazardType.HAZARD))
    assertEquals("hazards_traffic_jam", prefKey(HazardType.TRAFFIC_JAM))
  }

  @Test
  fun prefKeysNeverCollideWithUpstreamOmKeys() {
    // The bare wire name is an upstream Organic Maps settings key
    // (fixed_camera) and must never be used as a preference key here.
    for (type in HazardType.entries) {
      assertEquals("hazards_${type.wireName}", prefKey(type))
    }
  }

  @Test
  fun displayModeKeyMatchesXml() {
    // Must equal the android:key of the route-only display switch in
    // prefs_hazards.xml; a drift here would silently ignore the settings toggle.
    assertEquals("hazards_route_only_display", ROUTE_ONLY_DISPLAY_KEY)
  }
}

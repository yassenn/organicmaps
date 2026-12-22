package app.organicmaps.hazards

import app.organicmaps.R
import app.scarpirates.hazards.HazardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HazardIconsTest {
  @Test
  fun redLightCameraShowsACameraInTheReportSheet() {
    assertEquals(R.drawable.ic_scar_type_fixed_camera, HazardIcons.report(HazardType.RED_LIGHT_CAMERA))
    assertNotEquals(HazardIcons.report(HazardType.TRAFFIC_JAM), HazardIcons.report(HazardType.RED_LIGHT_CAMERA))
  }

  @Test
  fun redLightCameraShowsACameraInTheLegend() {
    assertEquals(R.drawable.scar_hazard_fixed_camera, HazardIcons.legend(HazardType.RED_LIGHT_CAMERA))
    assertNotEquals(HazardIcons.legend(HazardType.TRAFFIC_JAM), HazardIcons.legend(HazardType.RED_LIGHT_CAMERA))
  }

  @Test
  fun onlyTheJamUsesTheJamIcon() {
    for (type in HazardType.entries) {
      if (type == HazardType.TRAFFIC_JAM) continue
      assertNotEquals(type.name, R.drawable.ic_scar_type_traffic_jam, HazardIcons.report(type))
      assertNotEquals(type.name, R.drawable.scar_hazard_traffic_jam, HazardIcons.legend(type))
    }
  }
}

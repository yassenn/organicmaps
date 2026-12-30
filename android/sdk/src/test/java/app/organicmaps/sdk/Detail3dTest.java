package app.organicmaps.sdk;

import static org.junit.Assert.assertEquals;

import android.os.PowerManager;
import org.junit.Test;

public class Detail3dTest
{
  @Test
  public void heatOfThermalStatus()
  {
    assertEquals(Detail3d.HEAT_NORMAL, Detail3d.heatOf(PowerManager.THERMAL_STATUS_NONE));
    assertEquals(Detail3d.HEAT_NORMAL, Detail3d.heatOf(PowerManager.THERMAL_STATUS_LIGHT));
    assertEquals(Detail3d.HEAT_MODERATE, Detail3d.heatOf(PowerManager.THERMAL_STATUS_MODERATE));
    assertEquals(Detail3d.HEAT_SEVERE, Detail3d.heatOf(PowerManager.THERMAL_STATUS_SEVERE));
    assertEquals(Detail3d.HEAT_CRITICAL, Detail3d.heatOf(PowerManager.THERMAL_STATUS_CRITICAL));
    assertEquals(Detail3d.HEAT_CRITICAL, Detail3d.heatOf(PowerManager.THERMAL_STATUS_EMERGENCY));
    assertEquals(Detail3d.HEAT_CRITICAL, Detail3d.heatOf(PowerManager.THERMAL_STATUS_SHUTDOWN));
  }
}

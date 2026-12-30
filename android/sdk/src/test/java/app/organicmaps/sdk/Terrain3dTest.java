package app.organicmaps.sdk;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class Terrain3dTest
{
  @Test
  public void levelOfSavedHeights()
  {
    assertEquals(0, Terrain3d.levelOf(0.6));
    assertEquals(Terrain3d.DEFAULT_HEIGHT_LEVEL, Terrain3d.levelOf(1.0));
    assertEquals(2, Terrain3d.levelOf(1.6));
    assertEquals(3, Terrain3d.levelOf(2.5));
  }

  @Test
  public void levelOfOtherHeightsIsTheNearest()
  {
    // The engine keeps the height between 0.25 and 4.
    assertEquals(0, Terrain3d.levelOf(0.25));
    assertEquals(1, Terrain3d.levelOf(1.2));
    assertEquals(2, Terrain3d.levelOf(1.4));
    assertEquals(3, Terrain3d.levelOf(4.0));
  }

  @Test
  public void buildingsLevelIsTheNearestHeight()
  {
    assertEquals(Terrain3d.DEFAULT_BUILDINGS_HEIGHT_LEVEL, Terrain3d.buildingsLevelOf(1.0));
    assertEquals(1, Terrain3d.buildingsLevelOf(1.5));
    assertEquals(2, Terrain3d.buildingsLevelOf(2.1));
    assertEquals(3, Terrain3d.buildingsLevelOf(4.0));
    assertEquals(0, Terrain3d.buildingsLevelOf(0.2));
  }

  @Test
  public void thirdPersonDistanceLevelIsTheNearest()
  {
    assertEquals(0, Terrain3d.thirdPersonDistanceLevelOf(6.0));
    assertEquals(Terrain3d.DEFAULT_THIRD_PERSON_DISTANCE_LEVEL, Terrain3d.thirdPersonDistanceLevelOf(12.0));
    assertEquals(2, Terrain3d.thirdPersonDistanceLevelOf(20.0));
    assertEquals(3, Terrain3d.thirdPersonDistanceLevelOf(60.0));
  }
}

package app.organicmaps.car.screens.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.car.app.OnDoneCallback;
import androidx.car.app.model.Row;
import app.organicmaps.car.R;
import app.scarpirates.journey.JourneySettings;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ViewSettingsScreenTest
{
  private static final OnDoneCallback DONE = new OnDoneCallback() {};
  private final Context mContext = RuntimeEnvironment.getApplication();

  @Test
  public void aSwitchTurnsWhatIsSetNow()
  {
    final JourneySettings settings = new JourneySettings(mContext);
    final Row row = ViewSettingsScreen.createToggle(mContext, R.string.scar_pref_junction_view,
                                                    settings::getHasJunctionView, settings::setHasJunctionView);
    assertTrue(row.getToggle().isChecked());
    row.getToggle().getOnCheckedChangeDelegate().sendCheckedChange(false, DONE);
    assertFalse(new JourneySettings(mContext).getHasJunctionView());
    // The phone's settings page writes the same value.
    assertTrue(new JourneySettings(mContext).getHasCountryCard());
  }

  @Test
  public void eachTapGoesToTheNextChoiceAndAround()
  {
    final int[] index = {2};
    final String[] names = mContext.getResources().getStringArray(R.array.third_person_distances);
    for (final int next : new int[] {3, 0, 1, 2})
    {
      final Row row = ViewSettingsScreen.createChoice(mContext, R.string.pref_third_person_distance_title, names,
                                                      index[0], chosen -> index[0] = chosen);
      assertEquals(names[index[0]], row.getTexts().get(0).toString());
      row.getOnClickDelegate().sendClick(DONE);
      assertEquals(next, index[0]);
    }
  }

  @Test
  public void aFixedSwitchSaysWhy()
  {
    final Row row =
        ViewSettingsScreen.createFixedRow(mContext, R.string.pref_map_3d_title, true, R.string.pref_3d_by_look_summary);
    assertFalse(row.isEnabled());
    assertFalse(row.getToggle().isEnabled());
    assertTrue(row.getToggle().isChecked());
    assertEquals("Always on with the 3D driving look", row.getTexts().get(0).toString());
  }
}

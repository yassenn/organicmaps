package app.organicmaps.settings

import android.app.Application
import androidx.preference.PreferenceManager
import app.organicmaps.R
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TripLogRowsTest {
    @Test
    fun screenHasWhatTheFragmentFills() {
        val context = android.view.ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.MwmTheme)
        val screen = PreferenceManager(context).inflateFromResource(context, R.xml.prefs_trip_log, null)
        for (key in listOf("trip_log_on", "trip_log_erase", "trip_log_trips"))
            assertNotNull(key, screen.findPreference(key))
    }
}

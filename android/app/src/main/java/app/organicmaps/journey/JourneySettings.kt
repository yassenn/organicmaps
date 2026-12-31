package app.organicmaps.journey

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/** The switches of the drive tools, in the settings of the route. The keys are the ones in prefs_main.xml. */
class JourneySettings(context: Context) {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    val hasRouteBar: Boolean get() = prefs.getBoolean("scar_route_bar", true)
    val hasJunctionView: Boolean get() = prefs.getBoolean("scar_junction_view", true)
    val hasCountryCard: Boolean get() = prefs.getBoolean("scar_country_card", true)

    /** Where the car was last seen, as the map regions name the country. */
    var lastCountry: String?
        get() = prefs.getString("scar_last_country", null)
        set(value) = prefs.edit { putString("scar_last_country", value) }
}

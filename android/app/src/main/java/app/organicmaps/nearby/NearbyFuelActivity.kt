package app.organicmaps.nearby

import androidx.fragment.app.Fragment
import app.organicmaps.R
import app.organicmaps.base.BaseToolbarActivity

/**
 * Waze `NearbyGasStationsActivity` parity (SCA-149 wave 4 §5). Hosts
 * [NearbyFuelFragment]; launched from the map's fuel FAB.
 */
class NearbyFuelActivity : BaseToolbarActivity() {
    override fun getFragmentClass(): Class<out Fragment> = NearbyFuelFragment::class.java

    override fun getToolbarTitle(): Int = R.string.scar_nearby_fuel_title
}

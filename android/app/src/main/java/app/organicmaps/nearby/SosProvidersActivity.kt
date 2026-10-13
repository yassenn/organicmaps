package app.organicmaps.nearby

import androidx.fragment.app.Fragment
import app.organicmaps.R
import app.organicmaps.base.BaseToolbarActivity

/**
 * Waze `SosProvidersListActivity` parity (SCA-149 wave 4 §7). Hosts
 * [SosProvidersFragment]; launched from the map's SOS FAB.
 */
class SosProvidersActivity : BaseToolbarActivity() {
    override fun getFragmentClass(): Class<out Fragment> = SosProvidersFragment::class.java

    override fun getToolbarTitle(): Int = R.string.scar_nearby_sos_title
}

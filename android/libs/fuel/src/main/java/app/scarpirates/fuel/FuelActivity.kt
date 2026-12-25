package app.scarpirates.fuel

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.appbar.MaterialToolbar

/** Hosts the fuel pages on the phone. The page is picked by [EXTRA_PAGE]. */
class FuelActivity : AppCompatActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    if (!FuelCenter.isCoreReady()) {
      // Restored after the app was killed: the map engine is not up. Go through the normal start.
      super.onCreate(null)
      packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
      finish()
      return
    }
    super.onCreate(savedInstanceState)
    setContentView(R.layout.fuel_activity)
    val page = intent?.getIntExtra(EXTRA_PAGE, PAGE_CAR) ?: PAGE_CAR
    val toolbar = findViewById<MaterialToolbar>(R.id.fuel_toolbar)
    toolbar.setTitle(
      when (page) {
        PAGE_STATIONS -> R.string.fuel_title_stations
        PAGE_SOS -> R.string.fuel_title_sos
        PAGE_SETTINGS -> R.string.fuel_title_settings
        else -> R.string.fuel_title_car
      },
    )
    toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
    toolbar.setNavigationOnClickListener { finish() }
    if (savedInstanceState == null) {
      val fragment: Fragment = when (page) {
        PAGE_STATIONS -> FuelStationsFragment()
        PAGE_SOS -> FuelSosFragment()
        PAGE_SETTINGS -> FuelSettingsFragment()
        else -> CarDataFragment()
      }
      supportFragmentManager.beginTransaction().replace(R.id.fuel_container, fragment).commit()
    }
  }

  fun toolbar(): MaterialToolbar = findViewById(R.id.fuel_toolbar)

  companion object {
    const val EXTRA_PAGE = "fuel_page"
    const val PAGE_CAR = 0
    const val PAGE_STATIONS = 1
    const val PAGE_SOS = 2
    const val PAGE_SETTINGS = 3

    @JvmStatic
    fun open(context: Context, page: Int) {
      context.startActivity(Intent(context, FuelActivity::class.java).putExtra(EXTRA_PAGE, page))
    }
  }
}

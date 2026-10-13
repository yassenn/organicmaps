package app.organicmaps.nearby

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.scarpirates.nearby.FuelSort
import app.scarpirates.nearby.FuelStationWithDistance
import app.scarpirates.nearby.FuelType
import app.scarpirates.nearby.NearbyManager
import app.scarpirates.nearby.SqliteNearbyPlaceStore

/**
 * Waze `NearbyGasStationsActivity` parity (SCA-149 wave 4 §5): the nearby fuel
 * station list, read entirely from the on-device store (offline-first).
 *
 * Distance/price sort toggle mirrors Waze's list control. Prices are shown when
 * the open-data source carries them; a station with no price is still listed
 * (labelled "No price") rather than hidden.
 */
class NearbyFuelFragment : Fragment() {
    private lateinit var store: SqliteNearbyPlaceStore
    private lateinit var manager: NearbyManager
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var adapter: FuelAdapter
    private var sort = FuelSort.DISTANCE

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_nearby_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = SqliteNearbyPlaceStore(requireContext().applicationContext)
        manager = NearbyManager(store)

        list = view.findViewById(R.id.nearbyList)
        empty = view.findViewById(R.id.nearbyEmpty)
        list.layoutManager = LinearLayoutManager(requireContext())
        adapter = FuelAdapter()
        list.adapter = adapter

        val toggle = view.findViewById<LinearLayout>(R.id.nearbySortToggle)
        val byDistance = view.findViewById<TextView>(R.id.nearbySortDistance)
        val byPrice = view.findViewById<TextView>(R.id.nearbySortPrice)
        byDistance.setOnClickListener { setSort(FuelSort.DISTANCE) }
        byPrice.setOnClickListener { setSort(FuelSort.PRICE) }
        toggle.visibility = View.VISIBLE
        refreshSortTabs(byDistance, byPrice)

        reload()
    }

    private fun setSort(next: FuelSort) {
        if (sort == next) return
        sort = next
        val root = view ?: return
        refreshSortTabs(root.findViewById(R.id.nearbySortDistance), root.findViewById(R.id.nearbySortPrice))
        reload()
    }

    private fun refreshSortTabs(byDistance: TextView, byPrice: TextView) {
        byDistance.isSelected = sort == FuelSort.DISTANCE
        byPrice.isSelected = sort == FuelSort.PRICE
    }

    private fun reload() {
        val origin = MwmApplication.from(requireContext()).locationHelper.savedLocation
        val rows = if (origin == null) {
            emptyList()
        } else {
            manager.nearbyFuel(origin.latitude, origin.longitude, sort = sort, cheapestOf = FuelType.EURO95)
        }
        adapter.submit(rows)
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(
            if (origin == null) R.string.scar_nearby_waiting_location
            else R.string.scar_nearby_fuel_empty
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        store.close()
    }

    private class FuelAdapter : RecyclerView.Adapter<FuelAdapter.Holder>() {
        private val rows = ArrayList<FuelStationWithDistance>()

        fun submit(newRows: List<FuelStationWithDistance>) {
            rows.clear()
            rows.addAll(newRows)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.nearby_fuel_row, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])

        override fun getItemCount(): Int = rows.size

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val name: TextView = view.findViewById(R.id.nearbyRowName)
            private val secondary: TextView = view.findViewById(R.id.nearbyRowSecondary)
            private val distance: TextView = view.findViewById(R.id.nearbyRowDistance)
            private val price: TextView = view.findViewById(R.id.nearbyRowPrice)

            fun bind(row: FuelStationWithDistance) {
                val context = itemView.context
                name.text = row.station.name
                val brand = row.station.brand
                val address = row.station.address
                val extra = listOfNotNull(brand, address).firstOrNull { !it.isNullOrBlank() }
                secondary.text = extra.orEmpty()
                secondary.visibility = if (extra.isNullOrBlank()) View.GONE else View.VISIBLE
                distance.text = row.distanceLabel

                val cheapest = row.station.cheapest
                if (cheapest == null) {
                    price.text = context.getString(R.string.scar_nearby_no_price)
                    price.isSelected = false
                } else {
                    val currency = row.station.currency ?: "EUR"
                    price.text = String.format("%.3f %s", cheapest.value, currency)
                    price.isSelected = true
                }
            }
        }
    }
}

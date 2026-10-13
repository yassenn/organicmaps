package app.organicmaps.nearby

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.MwmApplication
import app.organicmaps.R
import app.scarpirates.nearby.NearbyManager
import app.scarpirates.nearby.SosProviderWithDistance
import app.scarpirates.nearby.SqliteNearbyPlaceStore

/**
 * Waze `SosProvidersListActivity` parity (SCA-149 wave 4 §7): the nearby
 * emergency/SOS provider list, read entirely from the on-device store
 * (offline-first). Rows show category, distance and the open-data phone number.
 */
class SosProvidersFragment : Fragment() {
    private lateinit var store: SqliteNearbyPlaceStore
    private lateinit var manager: NearbyManager
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var adapter: SosAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_nearby_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        store = SqliteNearbyPlaceStore(requireContext().applicationContext)
        manager = NearbyManager(store)

        list = view.findViewById(R.id.nearbyList)
        empty = view.findViewById(R.id.nearbyEmpty)
        list.layoutManager = LinearLayoutManager(requireContext())
        adapter = SosAdapter()
        list.adapter = adapter

        // The SOS list has no sort control; it is always nearest-first.
        view.findViewById<View>(R.id.nearbySortToggle).visibility = View.GONE

        reload()
    }

    private fun reload() {
        val origin = MwmApplication.from(requireContext()).locationHelper.savedLocation
        val rows = if (origin == null) {
            emptyList()
        } else {
            manager.nearbySos(origin.latitude, origin.longitude)
        }
        adapter.submit(rows)
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(
            if (origin == null) R.string.scar_nearby_waiting_location
            else R.string.scar_nearby_sos_empty
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        store.close()
    }

    private class SosAdapter : RecyclerView.Adapter<SosAdapter.Holder>() {
        private val rows = ArrayList<SosProviderWithDistance>()

        fun submit(newRows: List<SosProviderWithDistance>) {
            rows.clear()
            rows.addAll(newRows)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.nearby_sos_row, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])

        override fun getItemCount(): Int = rows.size

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val name: TextView = view.findViewById(R.id.nearbyRowName)
            private val category: TextView = view.findViewById(R.id.nearbyRowSecondary)
            private val distance: TextView = view.findViewById(R.id.nearbyRowDistance)
            private val phone: TextView = view.findViewById(R.id.nearbyRowPrice)

            fun bind(row: SosProviderWithDistance) {
                val context = itemView.context
                name.text = row.provider.name
                category.text = context.getString(categoryLabel(row))
                distance.text = row.distanceLabel
                val number = row.provider.phone
                phone.text = number.orEmpty()
                phone.visibility = if (number.isNullOrBlank()) View.GONE else View.VISIBLE
            }

            private fun categoryLabel(row: SosProviderWithDistance): Int = when (row.provider.category) {
                app.scarpirates.nearby.SosCategory.EMERGENCY_PHONE -> R.string.scar_nearby_sos_emergency_phone
                app.scarpirates.nearby.SosCategory.DEFIBRILLATOR -> R.string.scar_nearby_sos_defibrillator
                app.scarpirates.nearby.SosCategory.FIRE_STATION -> R.string.scar_nearby_sos_fire_station
                app.scarpirates.nearby.SosCategory.POLICE -> R.string.scar_nearby_sos_police
                app.scarpirates.nearby.SosCategory.HOSPITAL -> R.string.scar_nearby_sos_hospital
                app.scarpirates.nearby.SosCategory.DOCTOR -> R.string.scar_nearby_sos_doctor
                app.scarpirates.nearby.SosCategory.OTHER -> R.string.scar_nearby_sos_other
            }
        }
    }
}

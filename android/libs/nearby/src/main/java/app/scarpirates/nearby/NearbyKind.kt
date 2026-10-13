package app.scarpirates.nearby

/**
 * The two open-data layers this package owns (SCA-149 wave 4 §5/§7):
 * [FUEL] = Waze `NearbyGasStationsActivity`/`GasPriceReportActivity` parity,
 * [SOS] = Waze `SosProvidersListActivity` parity.
 *
 * [wireName] is the `kind` discriminator of the `*.places` snapshot and of the
 * `/places` HTTP rows (agreed with the backend in the SCA-149 wave-4 contract).
 */
enum class NearbyKind(val wireName: String) {
    FUEL("fuel"),
    SOS("sos");

    companion object {
        /** Unknown/absent wire names return `null` so a newer server can add kinds safely. */
        fun fromWireName(name: String?): NearbyKind? = values().firstOrNull { it.wireName == name }
    }
}
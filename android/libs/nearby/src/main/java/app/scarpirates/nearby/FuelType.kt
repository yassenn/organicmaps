package app.scarpirates.nearby

/**
 * Fuel grades a station can price, keyed by the `prices` object keys of a
 * `kind: "fuel"` snapshot row (contract: `diesel`, `euro95`, `euro98`, `lpg`,
 * `cng`, values in euros per litre).
 */
enum class FuelType(val wireName: String) {
    DIESEL("diesel"),
    EURO95("euro95"),
    EURO98("euro98"),
    LPG("lpg"),
    CNG("cng");

    companion object {
        fun fromWireName(name: String?): FuelType? = values().firstOrNull { it.wireName == name }
    }
}
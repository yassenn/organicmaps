package app.scarpirates.journey

/** General limits for a car in km/h where no sign says otherwise. Null: not known, or there is none. */
data class SpeedRules(val town: Int?, val country: Int, val motorway: Int?)

/** A country as the regions of the offline maps name it: "Spain_Andalusia_Cadiz" is in Spain. */
object CountryRules {
    // Checked on 2026-12-31 on Wikipedia's "Speed limits by country" and "Speed limits in Morocco". Only countries
    // with one general limit outside towns are here: a wrong number is worse than none.
    private val RULES = mapOf(
        // In towns 20, 30 or 50, by the lanes of the street, since May 2021.
        "Spain" to SpeedRules(null, 90, 120),
        "Morocco" to SpeedRules(60, 100, 120),
        "Portugal" to SpeedRules(50, 90, 120),
        "France" to SpeedRules(50, 80, 130),
        "Italy" to SpeedRules(50, 90, 130),
        "Switzerland" to SpeedRules(50, 80, 120),
        "Austria" to SpeedRules(50, 100, 130),
        "Luxembourg" to SpeedRules(50, 90, 130),
        "Germany" to SpeedRules(50, 100, null),
    )

    fun countryOf(region: String?): String? = region?.substringBefore('_')?.trim()?.takeIf { it.isNotEmpty() }

    fun of(country: String): SpeedRules? = RULES[country]
}

/**
 * Tells when the car has come into another country. A single position over the border, on a road that runs along it or
 * from a bad fix, is not enough.
 */
class BorderWatch(private var country: String?) {
    private var candidate: String? = null

    /** @return the country just entered, or null. The first country ever seen is no border. */
    fun onRegion(region: String?): String? {
        val now = CountryRules.countryOf(region) ?: return null
        if (now == country) {
            candidate = null
            return null
        }
        if (country == null) {
            country = now
            return null
        }
        if (now != candidate) {
            candidate = now
            return null
        }
        candidate = null
        country = now
        return now
    }

    val current: String? get() = country
}

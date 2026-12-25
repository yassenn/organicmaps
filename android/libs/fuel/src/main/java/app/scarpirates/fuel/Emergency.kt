package app.scarpirates.fuel

/** One number to dial and what answers it. */
data class EmergencyNumber(val number: String, val service: Service, val line: Line = Line.ANY) {
  enum class Service { ALL_EMERGENCIES, POLICE, AMBULANCE_AND_FIRE, GENDARMERIE }
  enum class Line { ANY, MOBILE, LANDLINE }
}

/** The numbers of one country, named so they can be shown under the country's heading. */
data class EmergencySet(val country: Country, val numbers: List<EmergencyNumber>) {
  enum class Country { SPAIN, MOROCCO, PORTUGAL, FRANCE }
}

/**
 * National emergency numbers, fixed in the app so they are there with no signal and no map.
 * Only numbers that could be confirmed are listed. Where the country is not known, or is one
 * without confirmed numbers here, both Spain's and Morocco's are returned, each under its name:
 * a wrong guess must not hide the right number.
 */
object EmergencyNumbers {
  private val SPAIN = EmergencySet(
    EmergencySet.Country.SPAIN,
    listOf(EmergencyNumber("112", EmergencyNumber.Service.ALL_EMERGENCIES)),
  )

  private val MOROCCO = EmergencySet(
    EmergencySet.Country.MOROCCO,
    listOf(
      EmergencyNumber("190", EmergencyNumber.Service.POLICE, EmergencyNumber.Line.MOBILE),
      EmergencyNumber("150", EmergencyNumber.Service.AMBULANCE_AND_FIRE, EmergencyNumber.Line.MOBILE),
      EmergencyNumber("177", EmergencyNumber.Service.GENDARMERIE, EmergencyNumber.Line.MOBILE),
      EmergencyNumber("19", EmergencyNumber.Service.POLICE, EmergencyNumber.Line.LANDLINE),
      EmergencyNumber("15", EmergencyNumber.Service.AMBULANCE_AND_FIRE, EmergencyNumber.Line.LANDLINE),
    ),
  )

  // 112 is the single emergency number of every EU member state.
  private val PORTUGAL = EmergencySet(
    EmergencySet.Country.PORTUGAL,
    listOf(EmergencyNumber("112", EmergencyNumber.Service.ALL_EMERGENCIES)),
  )
  private val FRANCE = EmergencySet(
    EmergencySet.Country.FRANCE,
    listOf(EmergencyNumber("112", EmergencyNumber.Service.ALL_EMERGENCIES)),
  )

  /**
   * [mapRegion] is the offline map's region name for the position, such as
   * "Spain_Andalusia_Cadiz" or "Morocco_Southern"; null or anything else gives both sets.
   */
  @JvmStatic
  fun forRegion(mapRegion: String?): List<EmergencySet> {
    val country = mapRegion?.trim().orEmpty().substringBefore('_').lowercase()
    return when (country) {
      "spain" -> listOf(SPAIN)
      "morocco" -> listOf(MOROCCO)
      "portugal" -> listOf(PORTUGAL)
      "france" -> listOf(FRANCE)
      else -> listOf(SPAIN, MOROCCO)
    }
  }

  /** True when [forRegion] recognised the country. */
  @JvmStatic
  fun isKnown(mapRegion: String?): Boolean = forRegion(mapRegion).size == 1

  /** Currency of typed-in prices by map region, or "" when not sure. */
  @JvmStatic
  fun currencyFor(mapRegion: String?): String = when (mapRegion?.trim().orEmpty().substringBefore('_').lowercase()) {
    "morocco" -> "MAD"
    "spain", "portugal", "france" -> "EUR"
    else -> ""
  }
}

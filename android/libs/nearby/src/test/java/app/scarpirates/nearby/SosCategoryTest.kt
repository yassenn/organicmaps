package app.scarpirates.nearby

import org.junit.Assert.assertEquals
import org.junit.Test

class SosCategoryTest {
    @Test
    fun unknownWireNameFallsBackToOther() {
        assertEquals(SosCategory.OTHER, SosCategory.fromWireName("flood_siren"))
        assertEquals(SosCategory.OTHER, SosCategory.fromWireName(null))
    }

    @Test
    fun knownWireNamesRoundTrip() {
        SosCategory.entries.forEach { category ->
            assertEquals(category, SosCategory.fromWireName(category.wireName))
        }
    }

    /**
     * The ordinals are handed across JNI to pick the map glyph and must stay in
     * sync with `NearbyMark::Kind` in libs/map/nearby_mark.hpp (Fuel = 0 there).
     */
    @Test
    fun ordinalsMatchNativeKind() {
        assertEquals(1, SosCategory.EMERGENCY_PHONE.kindOrdinal)
        assertEquals(2, SosCategory.DEFIBRILLATOR.kindOrdinal)
        assertEquals(3, SosCategory.FIRE_STATION.kindOrdinal)
        assertEquals(4, SosCategory.POLICE.kindOrdinal)
        assertEquals(5, SosCategory.HOSPITAL.kindOrdinal)
        assertEquals(6, SosCategory.DOCTOR.kindOrdinal)
        assertEquals(7, SosCategory.OTHER.kindOrdinal)
    }

    @Test
    fun ordinalsAreUnique() {
        val ordinals = SosCategory.entries.map { it.kindOrdinal }
        assertEquals(ordinals.size, ordinals.toSet().size)
    }
}

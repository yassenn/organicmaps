package app.organicmaps.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BuildVersionTest {
    @Test
    fun nameAloneWhenItCarriesTheBuildNumber() {
        assertEquals("2026.12.26-15", BuildVersion.format("2026.12.26-15", 26122615))
        assertEquals("2026.12.26-15-Google", BuildVersion.format("2026.12.26-15-Google", 26122615))
        assertEquals("2026.12.26-5-FDroid", BuildVersion.format("2026.12.26-5-FDroid", 26122605))
    }

    @Test
    fun codeIsAddedWhenTheNameDoesNotCarryIt() {
        assertEquals("2026.12.26-15-Web (26122616)", BuildVersion.format("2026.12.26-15-Web", 26122616))
        assertEquals("2026.12.26-15-Huawei (1026122615)", BuildVersion.format("2026.12.26-15-Huawei", 1026122615))
        assertEquals("1.0 (7)", BuildVersion.format("1.0", 7))
    }

    @Test
    fun twoBuildsNeverReadTheSame() {
        assertNotEquals(BuildVersion.format("1.0", 7), BuildVersion.format("1.0", 8))
        assertNotEquals(
            BuildVersion.format("2026.12.26-15", 26122615),
            BuildVersion.format("2026.12.26-15", 26122616),
        )
    }
}

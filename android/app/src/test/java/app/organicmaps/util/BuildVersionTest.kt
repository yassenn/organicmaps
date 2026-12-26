package app.organicmaps.util

import app.organicmaps.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildVersionTest {
    @Test
    fun labelHasTheNameAndTheCommit() {
        assertEquals("2026.12.26-16-FDroid · 8dfb2e5b", BuildVersion.format("2026.12.26-16-FDroid", "8dfb2e5b"))
    }

    @Test
    fun labelIsTakenFromThisBuild() {
        assertEquals(BuildVersion.format(BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH), BuildVersion.label())
        assertTrue(BuildConfig.GIT_HASH, Regex("[0-9a-f]{8,}(-dirty)?").matches(BuildConfig.GIT_HASH))
    }
}

package app.organicmaps.selfinstall

import app.organicmaps.selfinstall.AutoSelfInstallRules.PLAY_STORE
import app.organicmaps.selfinstall.AutoSelfInstallRules.SHELL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSelfInstallRulesTest {
    private val google = "com.google.android.packageinstaller"
    private val samsung = "com.samsung.android.packageinstaller"
    private val aosp = "com.android.packageinstaller"
    private val otherStore = "org.fdroid.fdroid"

    private fun candidate(packageName: String, isSystemApp: Boolean = true, canInstallPackages: Boolean = true) =
        InstallerCandidate(packageName, "$packageName.InstallStart", isSystemApp, canInstallPackages)

    private fun refusal(
        splitApkCount: Int = 0,
        isTestOnly: Boolean = false,
        hasSystemInstaller: Boolean = true,
        apkBytes: Long = 200 * MB,
        freeBytes: Long = 5_000 * MB,
    ) = AutoSelfInstallRules.refusalFor(splitApkCount, isTestOnly, hasSystemInstaller, apkBytes, freeBytes)

    private fun shouldRemind(
        state: AutoState = AutoState.NOT_READY,
        hasUsedReinstall: Boolean = true,
        remindedVersion: String? = "1",
        isRouteActive: Boolean = false,
    ) = AutoSelfInstallRules.shouldRemind(state, hasUsedReinstall, remindedVersion, "2", isRouteActive)

    @Test
    fun everyInstallerAndInitiatorCombination() {
        val packages = listOf(null, SHELL, PLAY_STORE, google, samsung, aosp, otherStore)
        val goodInitiators = setOf(PLAY_STORE, google, samsung, aosp)
        for (installer in packages) {
            for (initiator in packages) {
                val isReady = installer == PLAY_STORE && initiator in goodInitiators
                assertEquals(
                    "installer=$installer initiator=$initiator",
                    if (isReady) AutoState.READY else AutoState.NOT_READY,
                    AutoSelfInstallRules.stateOf(InstallRecord(installer, initiator)),
                )
            }
        }
    }

    @Test
    fun adbInstallThatNamesPlayAsInstallerIsNotReady() {
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(PLAY_STORE, SHELL)))
    }

    @Test
    fun installerFoundOnThePhoneIsTrustedAsInitiatorOnly() {
        val vendor = "com.vendor.packageinstaller"
        assertEquals(AutoState.READY, AutoSelfInstallRules.stateOf(InstallRecord(PLAY_STORE, vendor), vendor))
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(PLAY_STORE, vendor), google))
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(vendor, vendor), vendor))
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(PLAY_STORE, null), null))
    }

    @Test
    fun oldAndroidDecidesByTheInstallerAlone() {
        assertEquals(AutoState.READY, AutoSelfInstallRules.stateOf(InstallRecord(PLAY_STORE, null, false)))
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(SHELL, null, false)))
        assertEquals(AutoState.NOT_READY, AutoSelfInstallRules.stateOf(InstallRecord(null, null, false)))
    }

    @Test
    fun knownInstallerWinsOverAnUnknownOne() {
        val vendor = candidate("com.vendor.packageinstaller")
        assertEquals(candidate(google), AutoSelfInstallRules.chooseInstaller(listOf(vendor, candidate(google))))
        assertEquals(candidate(samsung), AutoSelfInstallRules.chooseInstaller(listOf(vendor, candidate(samsung))))
        assertEquals(vendor, AutoSelfInstallRules.chooseInstaller(listOf(vendor)))
    }

    @Test
    fun onlyARealSystemInstallerIsChosen() {
        assertNull(AutoSelfInstallRules.chooseInstaller(emptyList()))
        assertNull(AutoSelfInstallRules.chooseInstaller(listOf(candidate(google, isSystemApp = false))))
        assertNull(AutoSelfInstallRules.chooseInstaller(listOf(candidate(google, canInstallPackages = false))))
        assertNull(AutoSelfInstallRules.chooseInstaller(listOf(candidate(PLAY_STORE))))
    }

    @Test
    fun reinstallStartsWhenNothingIsInTheWay() {
        assertNull(refusal())
    }

    @Test
    fun refusals() {
        assertEquals(Refusal.SPLIT_APK, refusal(splitApkCount = 1))
        assertEquals(Refusal.TEST_ONLY_BUILD, refusal(isTestOnly = true))
        assertEquals(Refusal.NO_SYSTEM_INSTALLER, refusal(hasSystemInstaller = false))
        assertEquals(Refusal.COPY_FAILED, refusal(apkBytes = 0))
        assertEquals(Refusal.NOT_ENOUGH_SPACE, refusal(freeBytes = 0))
    }

    @Test
    fun spaceIsNeededForThreeCopiesAndAMargin() {
        assertNull(refusal(apkBytes = 200 * MB, freeBytes = 700 * MB))
        assertEquals(Refusal.NOT_ENOUGH_SPACE, refusal(apkBytes = 200 * MB, freeBytes = 700 * MB - 1))
    }

    @Test
    fun copyIsALeftoverOnceInstalledOrOld() {
        val copied = 1_000_000_000L
        val minute = 60_000L
        assertTrue("installed", AutoSelfInstallRules.isLeftover(copied, copied + minute, copied + 2 * minute))
        assertTrue("old", AutoSelfInstallRules.isLeftover(copied, copied - minute, copied + 31 * minute))
        assertTrue("clock set back", AutoSelfInstallRules.isLeftover(copied, copied - minute, copied - 1))
        assertFalse("in use", AutoSelfInstallRules.isLeftover(copied, copied - minute, copied + minute))
    }

    @Test
    fun remindsOncePerVersion() {
        assertTrue(shouldRemind())
        assertTrue(shouldRemind(remindedVersion = null))
        assertFalse(shouldRemind(remindedVersion = "2"))
    }

    @Test
    fun doesNotRemindWithoutNeedOrOnARoute() {
        assertFalse(shouldRemind(state = AutoState.READY))
        assertFalse(shouldRemind(hasUsedReinstall = false))
        assertFalse(shouldRemind(isRouteActive = true))
    }

    private companion object {
        const val MB = 1024L * 1024
    }
}

package app.organicmaps.selfinstall

/** What Android has on file about how this app was installed. */
data class InstallRecord(
    val installer: String?,
    val initiator: String?,
    // Android 10 and older only record the installer.
    val initiatorRecorded: Boolean = true,
)

enum class AutoState { READY, NOT_READY }

enum class Refusal { SPLIT_APK, TEST_ONLY_BUILD, NO_SYSTEM_INSTALLER, NOT_ENOUGH_SPACE, COPY_FAILED }

/** An activity that answers the "install this APK" request. */
data class InstallerCandidate(
    val packageName: String,
    val activityName: String,
    val isSystemApp: Boolean,
    val canInstallPackages: Boolean,
)

/** The decisions of the Android Auto self-reinstall, free of Android classes so that they can be unit tested. */
object AutoSelfInstallRules {
    const val PLAY_STORE = "com.android.vending"
    const val SHELL = "com.android.shell"

    // In order of preference.
    val KNOWN_SYSTEM_INSTALLERS = listOf(
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.packageinstaller",
    )

    private const val SPACE_MARGIN_BYTES = 100L * 1024 * 1024

    // Our copy, the system installer's own copy and the newly installed APK exist at the same time.
    private const val APK_COPIES = 3

    private const val MAX_COPY_AGE_MS = 30L * 60 * 1000

    /**
     * Android Auto lists the app when Google Play is recorded as the installing app, and the install was started either
     * by the phone's own installer or by Google Play itself.
     *
     * @param systemInstaller the installer found on this phone, in case it is not one of the well-known ones.
     */
    fun stateOf(record: InstallRecord, systemInstaller: String? = null): AutoState {
        if (record.installer != PLAY_STORE) return AutoState.NOT_READY
        if (!record.initiatorRecorded) return AutoState.READY
        val initiator = record.initiator ?: return AutoState.NOT_READY
        val isTrusted = initiator == PLAY_STORE || initiator == systemInstaller || initiator in KNOWN_SYSTEM_INSTALLERS
        return if (isTrusted) AutoState.READY else AutoState.NOT_READY
    }

    /** Only a preinstalled app that really holds the install permission may receive the APK. */
    fun chooseInstaller(candidates: List<InstallerCandidate>): InstallerCandidate? {
        val eligible = candidates.filter { it.isSystemApp && it.canInstallPackages && it.packageName != PLAY_STORE }
        return KNOWN_SYSTEM_INSTALLERS.firstNotNullOfOrNull { known -> eligible.find { it.packageName == known } }
            ?: eligible.firstOrNull()
    }

    /** Returns why the reinstall must not start, or null when it may. */
    fun refusalFor(
        splitApkCount: Int,
        isTestOnly: Boolean,
        hasSystemInstaller: Boolean,
        apkBytes: Long,
        freeBytes: Long,
    ): Refusal? = when {
        splitApkCount > 0 -> Refusal.SPLIT_APK
        isTestOnly -> Refusal.TEST_ONLY_BUILD
        !hasSystemInstaller -> Refusal.NO_SYSTEM_INSTALLER
        apkBytes <= 0 -> Refusal.COPY_FAILED
        freeBytes < apkBytes * APK_COPIES + SPACE_MARGIN_BYTES -> Refusal.NOT_ENOUGH_SPACE
        else -> null
    }

    /**
     * Whether a copy found at app start is a leftover. A fresh one may still be in use: the system can restart our
     * process only to let the installer read it.
     */
    fun isLeftover(copiedAtMs: Long, appUpdatedAtMs: Long, nowMs: Long): Boolean {
        val wasInstalled = copiedAtMs < appUpdatedAtMs
        val isFresh = nowMs - copiedAtMs in 0..MAX_COPY_AGE_MS
        return wasInstalled || !isFresh
    }

    fun shouldRemind(
        state: AutoState,
        hasUsedReinstall: Boolean,
        remindedVersion: String?,
        currentVersion: String,
        isRouteActive: Boolean,
    ): Boolean {
        val isWanted = state == AutoState.NOT_READY && hasUsedReinstall
        return isWanted && !isRouteActive && remindedVersion != currentVersion
    }
}

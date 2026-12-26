package app.organicmaps.selfinstall

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.core.content.FileProvider
import app.organicmaps.BuildConfig
import app.organicmaps.sdk.util.concurrency.ThreadPool
import app.organicmaps.sdk.util.concurrency.UiThread as MainThread
import app.organicmaps.sdk.util.log.Logger
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Reinstalls this very app through the phone's own installer with Google Play recorded as the installing app, which is
 * what Android Auto wants to see before it lists an app that does not come from Google Play.
 *
 * The APK is always the app's own installed one: nothing here accepts a file, a path or a link from outside.
 */
object AutoSelfInstaller {
    interface Listener {
        /** The copy is ready and [intent] opens the system's confirmation screen. */
        @UiThread
        fun onReadyToInstall(intent: Intent)

        @UiThread
        fun onRefused(refusal: Refusal)
    }

    private const val TAG = "AutoSelfInstaller"
    private const val PREFS_NAME = "auto_self_install"
    private const val KEY_USED = "used"
    private const val KEY_REMINDED_VERSION = "reminded_version"

    // Keep in sync with res/xml/self_install_paths.xml and the provider in the fdroid manifest.
    private const val COPY_DIR = "auto_self_install"
    private const val COPY_NAME = "app.apk"
    private const val AUTHORITY_SUFFIX = ".selfinstall"

    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    // Both are only touched on the main thread.
    private var activeListener: Listener? = null
    private var isPreparing = false

    /** The permission and the file provider exist in the fdroid flavor only; Android Auto needs Android 8. */
    @JvmStatic
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
    fun isAvailable(): Boolean = BuildConfig.FLAVOR == "fdroid" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    @JvmStatic
    fun onAppCreate(app: Application) {
        if (!isAvailable()) return
        ThreadPool.getStorage().execute { deleteLeftovers(app) }
        AutoSelfInstallReminder(app).register()
    }

    @JvmStatic
    fun getInstallRecord(context: Context): InstallRecord {
        val packageManager = context.packageManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            val installer = packageManager.getInstallerPackageName(context.packageName)
            return InstallRecord(installer, initiator = null, initiatorRecorded = false)
        }
        return try {
            val source = packageManager.getInstallSourceInfo(context.packageName)
            InstallRecord(source.installingPackageName, source.initiatingPackageName)
        } catch (e: PackageManager.NameNotFoundException) {
            Logger.e(TAG, "No install record for our own package", e)
            InstallRecord(installer = null, initiator = null)
        }
    }

    @JvmStatic
    fun getState(context: Context): AutoState =
        AutoSelfInstallRules.stateOf(getInstallRecord(context), findInstaller(context)?.packageName)

    @JvmStatic
    @RequiresApi(Build.VERSION_CODES.O)
    fun isInstallAllowed(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** The "install unknown apps" screen of this app. */
    @JvmStatic
    @RequiresApi(Build.VERSION_CODES.O)
    fun createAllowInstallIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    @JvmStatic
    @UiThread
    fun isBusy(): Boolean = isPreparing

    /** Set while the settings screen is in front. Without a listener a finished copy is thrown away. */
    @JvmStatic
    @UiThread
    fun setListener(listener: Listener?) {
        activeListener = listener
    }

    /** Copies our APK in the background and reports to the listener. */
    @JvmStatic
    @UiThread
    fun prepare(context: Context) {
        if (isPreparing) return
        isPreparing = true
        val appContext = context.applicationContext
        ThreadPool.getStorage().execute {
            var intent: Intent? = null
            val refusal = try {
                val installer = findInstaller(appContext)
                findRefusal(appContext, installer) ?: run {
                    intent = createInstallIntent(appContext, checkNotNull(installer), copyOwnApk(appContext))
                    null
                }
            } catch (e: IOException) {
                Logger.e(TAG, "Can't copy our own APK", e)
                Refusal.COPY_FAILED
            }
            if (refusal != null) deleteCopies(appContext)
            MainThread.run { finishPreparing(appContext, intent, refusal) }
        }
    }

    @UiThread
    private fun finishPreparing(context: Context, intent: Intent?, refusal: Refusal?) {
        isPreparing = false
        val listener = activeListener
        when {
            listener == null -> discardCopy(context)
            intent != null -> listener.onReadyToInstall(intent)
            else -> listener.onRefused(refusal ?: Refusal.COPY_FAILED)
        }
    }

    /** Call when the system installer has returned: cancelled, failed, or could not be opened. */
    @JvmStatic
    @UiThread
    fun discardCopy(context: Context) {
        if (isPreparing) return
        val appContext = context.applicationContext
        ThreadPool.getStorage().execute {
            val copy = copyFile(appContext)
            if (copy.exists()) {
                appContext.revokeUriPermission(uriOf(appContext, copy), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            deleteCopies(appContext)
        }
    }

    @JvmStatic
    fun markUsed(context: Context) = prefs(context).edit().putBoolean(KEY_USED, true).apply()

    internal fun hasBeenUsed(context: Context): Boolean = prefs(context).getBoolean(KEY_USED, false)

    internal fun remindedVersion(context: Context): String? = prefs(context).getString(KEY_REMINDED_VERSION, null)

    internal fun markReminded(context: Context, version: String) =
        prefs(context).edit().putString(KEY_REMINDED_VERSION, version).apply()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun findRefusal(context: Context, installer: InstallerCandidate?): Refusal? {
        val info = context.applicationInfo
        return AutoSelfInstallRules.refusalFor(
            splitApkCount = info.splitSourceDirs?.size ?: 0,
            isTestOnly = info.flags and ApplicationInfo.FLAG_TEST_ONLY != 0,
            hasSystemInstaller = installer != null,
            apkBytes = File(info.sourceDir).length(),
            freeBytes = context.cacheDir.usableSpace,
        )
    }

    private fun findInstaller(context: Context): InstallerCandidate? {
        val packageManager = context.packageManager
        val query = createInstallAction()
            .setDataAndType(Uri.parse("content://${context.packageName}$AUTHORITY_SUFFIX/"), APK_MIME_TYPE)
        val candidates = packageManager.queryIntentActivities(query, 0).map { it.activityInfo }
            .filter { it.exported }
            .map {
                InstallerCandidate(
                    packageName = it.packageName,
                    activityName = it.name,
                    isSystemApp = it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    canInstallPackages = packageManager.checkPermission(
                        Manifest.permission.INSTALL_PACKAGES,
                        it.packageName,
                    ) == PackageManager.PERMISSION_GRANTED,
                )
            }
        return AutoSelfInstallRules.chooseInstaller(candidates)
    }

    // PackageInstaller sessions can't replace this action: they would record us as the app that started the install.
    @Suppress("DEPRECATION")
    private fun createInstallAction() = Intent(Intent.ACTION_INSTALL_PACKAGE)

    // The explicit component makes the read grant reach the system installer and nobody else.
    private fun createInstallIntent(context: Context, installer: InstallerCandidate, copy: File): Intent =
        createInstallAction()
            .setDataAndType(uriOf(context, copy), APK_MIME_TYPE)
            .setComponent(ComponentName(installer.packageName, installer.activityName))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            .putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, AutoSelfInstallRules.PLAY_STORE)

    @WorkerThread
    @Throws(IOException::class)
    private fun copyOwnApk(context: Context): File {
        val source = File(context.applicationInfo.sourceDir)
        val copy = copyFile(context)
        deleteCopies(context)
        if (!copyDir(context).mkdirs()) throw IOException("Can't create the folder for the copy")
        source.inputStream().use { input ->
            FileOutputStream(copy).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        if (copy.length() != source.length()) throw IOException("The copy is incomplete")
        return copy
    }

    private fun uriOf(context: Context, copy: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, copy)

    private fun copyDir(context: Context) = File(context.cacheDir, COPY_DIR)

    private fun copyFile(context: Context) = File(copyDir(context), COPY_NAME)

    @WorkerThread
    private fun deleteCopies(context: Context) {
        val dir = copyDir(context)
        if (dir.exists() && !dir.deleteRecursively()) Logger.w(TAG, "Can't delete the copy of our APK")
    }

    @WorkerThread
    private fun deleteLeftovers(context: Context) {
        val copy = copyFile(context)
        if (!copy.exists()) return
        val updatedAt = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (AutoSelfInstallRules.isLeftover(copy.lastModified(), updatedAt, System.currentTimeMillis())) {
            deleteCopies(context)
        }
    }
}

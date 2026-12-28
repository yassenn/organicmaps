package app.organicmaps.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.text.format.DateFormat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.preference.Preference
import app.organicmaps.BuildConfig
import app.organicmaps.R
import app.organicmaps.datamove.DataMove
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.concurrency.ThreadPool
import app.organicmaps.sdk.util.concurrency.UiThread
import app.organicmaps.sdk.util.log.Logger
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves the driver's data to a file and brings it in from one, see [DataMove]. */
class DataMoveSettingsFragment : BaseXmlSettingsFragment() {
    private val saveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(MIME_TYPE)) { uri ->
        if (uri != null) save(uri)
    }

    // Any type: file managers don't agree on the one of a zip.
    private val loadLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load(uri)
    }

    private var isWorking = false

    override fun getXmlResources() = R.xml.prefs_data_move

    override fun onCreatePreferences(bundle: Bundle?, root: String?) {
        super.onCreatePreferences(bundle, root)
        onClick(R.string.pref_data_move_save) {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            saveLauncher.launch("map-data-$day.zip")
        }
        onClick(R.string.pref_data_move_load) {
            if (RoutingController.get().isNavigating) {
                showMessage(R.string.data_move_navigating)
            } else {
                loadLauncher.launch(arrayOf("*/*"))
            }
        }
    }

    private fun onClick(@StringRes key: Int, action: () -> Unit) {
        getPreference<Preference>(getString(key)).setOnPreferenceClickListener {
            try {
                action()
            } catch (e: ActivityNotFoundException) {
                Logger.e(TAG, "No file picker", e)
                showMessage(R.string.data_move_load_failed)
            }
            true
        }
    }

    override fun onStart() {
        super.onStart()
        requireActivity().setTitle(R.string.data_move_title)
        updateButtons()
    }

    private fun save(uri: Uri) = work { context ->
        val message = try {
            if (!DataMove.isAvailable()) throw IOException("Needs a newer Android")
            val resolver = context.contentResolver
            // Truncates a file that is being overwritten, so that nothing of it stays behind the new one.
            val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("No access to the chosen file")
            DataMove.export(
                context,
                BuildConfig.VERSION_CODE,
                BuildConfig.VERSION_NAME,
                System.currentTimeMillis(),
                output,
            )
            val input = resolver.openInputStream(uri) ?: throw IOException("No access to the saved file")
            DataMove.verify(context, BuildConfig.VERSION_CODE, input)
            R.string.data_move_saved
        } catch (e: IOException) {
            Logger.e(TAG, "Can't save the data", e)
            R.string.data_move_save_failed
        } catch (e: SecurityException) {
            Logger.e(TAG, "Can't save the data", e)
            R.string.data_move_save_failed
        }
        return@work { showMessage(message) }
    }

    private fun load(uri: Uri) = work { context ->
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No access to the file")
            val origin = DataMove.stage(context, BuildConfig.VERSION_CODE, input)
            return@work { askToReplace(origin) }
        } catch (e: DataMove.RefusedException) {
            Logger.w(TAG, "The file is refused", e)
            return@work { showMessage(messageFor(e.refusal)) }
        } catch (e: IOException) {
            Logger.e(TAG, "Can't read the file", e)
        } catch (e: SecurityException) {
            Logger.e(TAG, "Can't read the file", e)
        }
        return@work { showMessage(R.string.data_move_load_failed) }
    }

    /** Runs [job] in the background and then what it returns on the main thread, if this screen is still there. */
    private fun work(job: (Context) -> (() -> Unit)) {
        if (isWorking) return
        isWorking = true
        updateButtons()
        val context = requireContext().applicationContext
        ThreadPool.getStorage().execute {
            val finish = job(context)
            UiThread.run {
                isWorking = false
                if (!isAdded || isStateSaved) {
                    DataMove.discard(context)
                    return@run
                }
                updateButtons()
                finish()
            }
        }
    }

    private fun updateButtons() {
        for ((key, summary) in listOf(
            R.string.pref_data_move_save to R.string.data_move_save_summary,
            R.string.pref_data_move_load to R.string.data_move_load_summary,
        )) {
            getPreference<Preference>(getString(key)).apply {
                isEnabled = !isWorking
                setSummary(if (isWorking) R.string.data_move_working else summary)
            }
        }
    }

    private fun askToReplace(origin: DataMove.Origin) {
        val day = DateFormat.getMediumDateFormat(requireContext()).format(Date(origin.createdAtMs))
        val context = requireContext().applicationContext
        MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.data_move_load)
            .setMessage(getString(R.string.data_move_load_question, day, origin.versionName))
            .setNegativeButton(R.string.cancel) { _, _ -> DataMove.discard(context) }
            .setOnCancelListener { DataMove.discard(context) }
            .setPositiveButton(R.string.data_move_load_yes) { _, _ -> replaceAndRestart(context) }
            .show()
    }

    private fun replaceAndRestart(context: Context) {
        try {
            DataMove.confirm(context)
        } catch (e: IOException) {
            Logger.e(TAG, "Can't confirm the import", e)
            showMessage(R.string.data_move_load_failed)
            return
        }
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.component?.let {
            context.startActivity(Intent.makeRestartActivityTask(it))
        }
        // Not an orderly exit: that would let the running app write its old settings, and the new ones wait for the
        // next process anyway.
        Process.killProcess(Process.myPid())
    }

    @StringRes
    private fun messageFor(refusal: DataMove.Refusal) = when (refusal) {
        DataMove.Refusal.NOT_OUR_FILE -> R.string.data_move_not_our_file
        DataMove.Refusal.DAMAGED -> R.string.data_move_damaged
        DataMove.Refusal.FROM_NEWER_VERSION -> R.string.data_move_newer
    }

    private fun showMessage(@StringRes message: Int) {
        MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private companion object {
        const val TAG = "DataMoveSettings"
        const val MIME_TYPE = "application/zip"
    }
}

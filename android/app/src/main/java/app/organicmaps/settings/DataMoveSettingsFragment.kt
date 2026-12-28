package app.organicmaps.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.text.format.DateFormat
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.preference.Preference
import app.organicmaps.R
import app.organicmaps.datamove.DataMove
import app.organicmaps.sdk.location.TrackRecorder
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.util.log.Logger
import app.organicmaps.settings.DataMoveViewModel.State
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves the driver's data to a file and brings it in from one, see [DataMove]. */
class DataMoveSettingsFragment : BaseXmlSettingsFragment() {
    private val model by lazy { ViewModelProvider(this)[DataMoveViewModel::class.java] }

    private val saveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(MIME_TYPE)) { uri ->
        if (uri != null) model.save(uri)
    }

    // Any type: file managers don't agree on the one of a zip.
    private val loadLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.load(uri)
    }

    private var dialog: AlertDialog? = null

    override fun getXmlResources() = R.xml.prefs_data_move

    override fun onCreatePreferences(bundle: Bundle?, root: String?) {
        super.onCreatePreferences(bundle, root)
        onClick(R.string.pref_data_move_save) {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            saveLauncher.launch("map-data-$day.zip")
        }
        onClick(R.string.pref_data_move_load) {
            if (isBusy()) showMessage(R.string.data_move_busy) else loadLauncher.launch(arrayOf("*/*"))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        model.state.observe(viewLifecycleOwner, ::show)
    }

    override fun onDestroyView() {
        // Drawn again from the state if the screen comes back.
        dialog?.dismiss()
        dialog = null
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        requireActivity().setTitle(R.string.data_move_title)
    }

    private fun onClick(@StringRes key: Int, action: () -> Unit) {
        getPreference<Preference>(getString(key)).setOnPreferenceClickListener {
            try {
                action()
            } catch (e: ActivityNotFoundException) {
                Logger.e(TAG, "No file picker", e)
                showMessage(R.string.data_move_no_picker)
            }
            true
        }
    }

    /** The restart would cut these off, and the recorded track would be lost. */
    private fun isBusy() = RoutingController.get().isNavigating || TrackRecorder.nativeIsTrackRecordingEnabled()

    private fun show(state: State) {
        for ((key, summary) in listOf(
            R.string.pref_data_move_save to R.string.data_move_save_summary,
            R.string.pref_data_move_load to R.string.data_move_load_summary,
        )) {
            getPreference<Preference>(getString(key)).apply {
                isEnabled = state !== State.Working
                setSummary(if (isEnabled) summary else R.string.data_move_working)
            }
        }
        when (state) {
            is State.Message -> showMessage(state.text)
            is State.Question -> askToReplace(state.origin)
            else -> Unit
        }
    }

    private fun askToReplace(origin: DataMove.Origin) {
        val day = DateFormat.getMediumDateFormat(requireContext()).format(Date(origin.createdAtMs))
        dialog = MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.data_move_load)
            .setMessage(getString(R.string.data_move_load_question, day, origin.versionName))
            .setNegativeButton(R.string.cancel) { _, _ -> model.dismiss() }
            .setOnCancelListener { model.dismiss() }
            .setPositiveButton(R.string.data_move_load_yes) { _, _ -> replaceAndRestart() }
            .show()
    }

    private fun replaceAndRestart() {
        // Android Auto can have started either since the file was chosen.
        if (isBusy()) {
            model.dismiss()
            showMessage(R.string.data_move_busy)
            return
        }
        val context = requireContext().applicationContext
        try {
            DataMove.confirm(context)
        } catch (e: IOException) {
            Logger.e(TAG, "Can't confirm the import", e)
            model.dismiss()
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

    private fun showMessage(@StringRes message: Int) {
        dialog = MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .setOnDismissListener { if (isResumed && model.state.value is State.Message) model.dismiss() }
            .show()
    }

    private companion object {
        const val TAG = "DataMoveSettings"
        const val MIME_TYPE = "application/zip"
    }
}

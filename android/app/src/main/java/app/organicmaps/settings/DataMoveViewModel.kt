package app.organicmaps.settings

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import app.organicmaps.BuildConfig
import app.organicmaps.R
import app.organicmaps.datamove.DataMove
import app.organicmaps.sdk.util.concurrency.ThreadPool
import app.organicmaps.sdk.util.concurrency.UiThread
import app.organicmaps.sdk.util.log.Logger
import java.io.IOException

/** The work behind [DataMoveSettingsFragment], which goes on while the screen is off or drawn anew. */
class DataMoveViewModel(private val app: Application) : AndroidViewModel(app) {
    sealed interface State {
        object Idle : State

        object Working : State

        class Message(@param:StringRes val text: Int) : State

        /** The file is checked and waits for the driver's yes. */
        class Question(val origin: DataMove.Origin) : State
    }

    private val mutableState = MutableLiveData<State>(State.Idle)
    val state: LiveData<State> = mutableState

    private var isCleared = false

    fun save(uri: Uri) = work(R.string.data_move_save_failed) {
        if (!DataMove.isAvailable()) throw IOException("Needs a newer Android")
        val resolver = app.contentResolver
        DataMove.export(app, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, System.currentTimeMillis()) {
            // Truncates a file that is being overwritten, so that nothing of it stays behind the new one.
            resolver.openOutputStream(uri, "wt") ?: throw IOException("No access to the chosen file")
        }
        val input = resolver.openInputStream(uri) ?: throw IOException("No access to the saved file")
        DataMove.verify(app, BuildConfig.VERSION_CODE, input)
        State.Message(R.string.data_move_saved)
    }

    fun load(uri: Uri) = work(R.string.data_move_load_failed) {
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException("No access to the file")
        try {
            State.Question(DataMove.stage(app, BuildConfig.VERSION_CODE, input))
        } catch (e: DataMove.RefusedException) {
            Logger.w(TAG, "The file is refused", e)
            State.Message(messageFor(e.refusal))
        }
    }

    /** The message was read, or the question answered with no. */
    fun dismiss() {
        if (state.value is State.Question) discard()
        mutableState.value = State.Idle
    }

    private fun work(@StringRes failure: Int, job: () -> State) {
        if (state.value === State.Working) return
        mutableState.value = State.Working
        ThreadPool.getStorage().execute {
            val result = try {
                job()
            } catch (e: IOException) {
                Logger.e(TAG, "Can't read or write the file", e)
                State.Message(failure)
            } catch (e: RuntimeException) { // file providers of other apps throw all kinds
                Logger.e(TAG, "Can't read or write the file", e)
                State.Message(failure)
            }
            UiThread.run {
                mutableState.value = result
                if (isCleared) { // the screen was left meanwhile
                    if (result is State.Question) discard()
                    if (result is State.Message) Toast.makeText(app, result.text, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    @StringRes
    private fun messageFor(refusal: DataMove.Refusal) = when (refusal) {
        DataMove.Refusal.NOT_OUR_FILE -> R.string.data_move_not_our_file
        DataMove.Refusal.DAMAGED -> R.string.data_move_damaged
        DataMove.Refusal.FROM_NEWER_VERSION -> R.string.data_move_newer
    }

    // On the thread that stages, so that it never meets a later import halfway.
    private fun discard() = ThreadPool.getStorage().execute { DataMove.discard(app) }

    override fun onCleared() {
        isCleared = true
        if (state.value is State.Question) discard()
    }

    private companion object {
        const val TAG = "DataMoveViewModel"
    }
}

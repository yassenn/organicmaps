package app.organicmaps.timetables

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.WorkerThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.organicmaps.R
import app.organicmaps.routing.R as RoutingR
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.util.log.Logger
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The updates of the timetables: by itself about once a month, or when the user asks for one in the settings. */
object TimetableUpdates {
  enum class Step {
    IDLE,
    CHECKING,
    DOWNLOADING,
    /** Newer files are there, but the connection costs money. */
    ASK,
    UP_TO_DATE,
    UPDATED,
    NEEDS_NEWER_APP,
    NO_CONNECTION,
    NO_SPACE,
    FAILED,
  }

  /**
   * [bytes] is the size of the whole download, [madeDays] are the days of the timetables in use since 1970, null while
   * they are not known.
   */
  data class State(val step: Step, val percent: Int = 0, val bytes: Long = 0, val madeDays: List<Long>? = null)

  private const val TAG = "TimetableUpdates"
  private const val WORK = "UpdateTimetables"
  private const val PREFS = "timetables"
  private const val KEY_ENABLED = "update_by_itself"
  private const val KEY_BAD = "bad_files"
  private const val MAX_TRIES = 4

  private val mutableState = MutableLiveData<State>()
  private val isRunning = AtomicBoolean()

  @JvmStatic val state: LiveData<State> = mutableState

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  @JvmStatic fun isEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, true)

  @JvmStatic
  fun setEnabled(context: Context, isEnabled: Boolean) {
    prefs(context).edit().putBoolean(KEY_ENABLED, isEnabled).apply()
    schedule(context, isEnabled)
  }

  @WorkerThread
  internal fun onAppStart(context: Context) {
    TimetableUpdater.removeLeftovers(TimetableFiles.of(context))
    schedule(context, isEnabled(context))
  }

  /** Looks once a week whether it is time to ask the server, which is mostly not so: see [TimetableUpdater.isDue]. */
  private fun schedule(context: Context, isEnabled: Boolean) {
    val manager = WorkManager.getInstance(context)
    if (!isEnabled) {
      manager.cancelUniqueWork(WORK)
      return
    }
    val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true)
        .build()
    val request = PeriodicWorkRequestBuilder<TimetableUpdateWorker>(7, TimeUnit.DAYS).setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS).build()
    manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
  }

  private fun updater(context: Context) =
      TimetableUpdater(TimetableFiles.of(context), HttpTimetableServer(), ::validUntil,
          PackagedTimetables(context).list().keys.map { it.removeSuffix(TimetableFiles.EXTENSION) }.toSet())

  private fun validUntil(file: File): Long? = Framework.nativeGetTimetableEnd(file.path).takeIf { it >= 0 }

  /** Returns whether to try again soon. */
  @WorkerThread
  internal fun updateByItself(context: Context, updater: TimetableUpdater, today: Long, isFree: () -> Boolean,
                              isStopped: () -> Boolean): Boolean {
    if (!updater.isDue(today)) return false
    var known = prefs(context).getStringSet(KEY_BAD, null).orEmpty()
    try {
      for (file in updater.check().newer) {
        // The same bad file is not downloaded every week.
        if (file.packedSha256 in known) continue
        try {
          updater.download(file, isStopped, isFree)
        } catch (e: TimetableUpdater.BadFileException) {
          Logger.w(TAG, "A timetable is not used", e)
          known = known + file.packedSha256
          prefs(context).edit().putStringSet(KEY_BAD, known).apply()
        }
      }
    } catch (e: TimetableUpdater.BadFileException) {
      Logger.w(TAG, "The list of timetables is not used", e)
    } catch (e: TimetableUpdater.NoSpaceException) {
      Logger.w(TAG, "The timetables are not updated", e)
    } catch (e: IOException) {
      Logger.i(TAG, "The timetables are not updated: ${e.message}")
      return true
    }
    return false
  }

  @WorkerThread
  internal fun runWork(context: Context, tries: Int, isStopped: () -> Boolean): Boolean {
    // A stopped work is started again without asking its result, so the tries are also counted here.
    if (!isEnabled(context) || tries > MAX_TRIES) return false
    // After an update of the app its own files may not be unpacked yet.
    TimetableFiles.of(context).update(PackagedTimetables(context))
    return updateByItself(context, updater(context), today(), { !isMetered(context) }, isStopped) && tries < MAX_TRIES
  }

  private fun today() = System.currentTimeMillis() / 86_400_000

  /** Shows the date of the timetables in use, unless an update is running. */
  @JvmStatic
  fun refresh(context: Context) {
    if (isRunning.get()) return
    val app = context.applicationContext
    thread(name = "timetable dates") {
      val days = getDays(app)
      onMainThread { if (!isRunning.get()) mutableState.value = State(Step.IDLE, madeDays = days) }
    }
  }

  /** What the row in the settings says: the date of the timetables in use, below what is going on. */
  @JvmStatic
  fun getText(context: Context, state: State): String {
    val step = when (state.step) {
      Step.IDLE, Step.ASK -> null
      Step.CHECKING -> context.getString(RoutingR.string.timetable_update_checking)
      Step.DOWNLOADING -> context.getString(R.string.downloading) + " ${state.percent}%"
      Step.UP_TO_DATE -> context.getString(RoutingR.string.timetable_update_no_newer)
      Step.UPDATED -> context.getString(RoutingR.string.timetable_update_done)
      Step.NEEDS_NEWER_APP -> context.getString(RoutingR.string.timetable_update_app)
      Step.NO_CONNECTION -> context.getString(R.string.connection_failure)
      Step.NO_SPACE -> context.getString(R.string.routing_not_enough_space)
      Step.FAILED -> context.getString(RoutingR.string.timetable_update_failed)
    }
    val format = DateFormat.getDateInstance(DateFormat.MEDIUM).apply { timeZone = TimeZone.getTimeZone("UTC") }
    // Two dates when the regions differ.
    val dates = listOfNotNull(state.madeDays?.firstOrNull(), state.madeDays?.lastOrNull()).distinct()
        .joinToString(" – ") { format.format(Date(it * 86_400_000)) }
    val inUse = if (state.madeDays == null) null
        else if (dates.isEmpty()) context.getString(RoutingR.string.timetable_update_none)
        else context.getString(RoutingR.string.timetable_update_date, dates)
    return listOfNotNull(step, inUse).joinToString("\n")
  }

  private fun onMainThread(work: () -> Unit) {
    Handler(Looper.getMainLooper()).post(work)
  }

  private fun getDays(context: Context) = TimetableFiles.of(context).getMadeDays().values.distinct().sorted()

  /** With [isMeteredAllowed] the user has agreed to pay for the download. */
  @JvmStatic
  fun updateNow(context: Context, isMeteredAllowed: Boolean) {
    val app = context.applicationContext
    if (!isRunning.compareAndSet(false, true)) return
    val days = mutableState.value?.madeDays
    mutableState.value = State(Step.CHECKING, madeDays = days)  // At once, so that a tap is answered.
    thread(name = "timetable update") {
      val last = try {
        update(updater(app), { isMeteredAllowed || !isMetered(app) }) {
          mutableState.postValue(it.copy(madeDays = days))
        }
      } catch (e: Throwable) {  // Also a missing native library. Nothing here is worth a crash.
        Logger.e(TAG, "The timetables are not updated", e)
        State(Step.FAILED)
      }
      val newDays = getDays(app)
      onMainThread {
        isRunning.set(false)
        mutableState.value = last.copy(madeDays = newDays)
      }
    }
  }

  @WorkerThread
  internal fun update(updater: TimetableUpdater, isFree: () -> Boolean, show: (State) -> Unit): State {
    var updated = 0
    var last = Step.UP_TO_DATE
    var total = 0L
    var before = 0L
    var left = 0L  // What a new try would download, a file that was not right included.
    try {
      val found = updater.check()
      if (found.needsNewerApp) return State(Step.NEEDS_NEWER_APP)
      total = found.newer.sumOf { it.packedSize }
      if (total == 0L) return State(Step.UP_TO_DATE)
      if (!isFree()) return State(Step.ASK, bytes = total)
      left = total
      var percent = -1
      for (file in found.newer) {
        try {
          updater.download(file, { false }, isFree) { bytes ->
            val now = ((before + bytes) * 100 / total).toInt()
            if (now != percent) {
              percent = now
              show(State(Step.DOWNLOADING, now, total))
            }
          }
          ++updated
          left -= file.packedSize
        } catch (e: TimetableUpdater.BadFileException) {
          Logger.w(TAG, "A timetable is not used", e)
          last = Step.FAILED
        }
        before += file.packedSize
      }
    } catch (e: TimetableUpdater.BadFileException) {
      Logger.w(TAG, "The list of timetables is not used", e)
      last = Step.FAILED
    } catch (_: TimetableUpdater.NotFreeException) {
      return State(Step.ASK, bytes = left)
    } catch (_: TimetableUpdater.NoSpaceException) {
      last = Step.NO_SPACE
    } catch (e: IOException) {
      Logger.i(TAG, "The timetables are not updated: ${e.message}")
      last = Step.NO_CONNECTION
    }
    return State(if (last == Step.UP_TO_DATE && updated > 0) Step.UPDATED else last)
  }

  private fun isMetered(context: Context): Boolean =
      (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered != false
}

/** Must keep its name: the system remembers it between updates of the app. */
class TimetableUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  override fun doWork(): Result = try {
    val isAgain = TimetableUpdates.runWork(applicationContext, runAttemptCount) { isStopped }
    if (isAgain) Result.retry() else Result.success()
  } catch (e: Throwable) {  // Also a missing native library. The timetables on the phone stay as they are.
    Logger.e("TimetableUpdateWorker", "The timetables are not updated", e)
    Result.success()
  }
}

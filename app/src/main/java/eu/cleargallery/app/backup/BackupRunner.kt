package eu.cleargallery.app.backup

import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import eu.cleargallery.app.ClearGalleryApp
import java.io.FileNotFoundException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a backup or a restore did not come to its end. */
enum class Problem { STOPPED, OFFLINE, DISCONNECTED, CLOUD_FULL, REFUSED, PHONE_FULL, NOT_A_BACKUP, NEWER, FILE }

sealed interface BackupState {
    data object Idle : BackupState
    data class Running(val task: Task, val progress: Progress?) : BackupState
    data class Done(val success: Success) : BackupState
    data class Failed(val task: Task, val problem: Problem) : BackupState
}

internal fun problemOf(e: Throwable): Problem = when (e) {
    is CloudFailure -> when (e.trouble) {
        Trouble.OFFLINE -> Problem.OFFLINE
        Trouble.DISCONNECTED -> Problem.DISCONNECTED
        Trouble.FULL -> Problem.CLOUD_FULL
        Trouble.REFUSED -> Problem.REFUSED
    }
    is NewerBackup -> Problem.NEWER
    is NotABackup -> Problem.NOT_A_BACKUP
    is PhoneFull -> Problem.PHONE_FULL
    is FileNotFoundException -> Problem.FILE
    else -> if (isNoSpace(e)) Problem.PHONE_FULL else Problem.FILE
}

/** Runs one [Task] at a time, as long as the process lives. [BackupService] keeps it alive meanwhile. */
class BackupRunner(private val app: ClearGalleryApp) {
    val services by lazy { Services(app) }
    private val work by lazy { BackupWork(app, services) }

    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()
    private var job: Job? = null

    /** Whether the user has the state in sight. Otherwise a notification tells how it ended. */
    @Volatile var watched = false

    /** For the main thread, while the app is in front. Does nothing while another task runs. */
    @OptIn(DelicateCoroutinesApi::class) // Atomic, so that a stop right at the start still leads to a state.
    fun start(task: Task) {
        if (_state.value is BackupState.Running) return
        _state.value = BackupState.Running(task, null)
        ContextCompat.startForegroundService(app, Intent(app, BackupService::class.java))
        job = app.scope.launch(start = CoroutineStart.ATOMIC) { _state.value = run(task) }
    }

    private suspend fun run(task: Task): BackupState = try {
        val service = when (task) {
            is Task.ToCloud -> task.service
            is Task.FromCloud -> task.service
            else -> null
        }
        val cloud = service?.let(services::open)
        coroutineScope {
            // The work blocks, so the line is cut under it when it is to stop.
            val cutter = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    cloud?.abort()
                }
            }
            try {
                val success = withContext(Dispatchers.IO) {
                    work.run(task, cloud) { _state.value = BackupState.Running(task, it) }
                }
                BackupState.Done(success)
            } finally {
                cutter.cancel()
            }
        }
    } catch (_: CancellationException) {
        BackupState.Failed(task, Problem.STOPPED)
    } catch (e: Exception) {
        // The line is cut to stop the work, which looks like a failure to it.
        val stopped = !currentCoroutineContext().isActive
        // Never the message, which could tell the name of a file.
        Log.w("Backup", "Failed: ${e.javaClass.simpleName}")
        BackupState.Failed(task, if (stopped) Problem.STOPPED else problemOf(e))
    }

    fun stop() {
        job?.cancel()
    }

    /** The user has read the result. */
    fun dismiss() {
        if (_state.value !is BackupState.Running) _state.value = BackupState.Idle
    }
}

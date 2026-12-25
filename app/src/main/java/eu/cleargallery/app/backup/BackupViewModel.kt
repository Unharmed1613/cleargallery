package eu.cleargallery.app.backup

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.cleargallery.app.ClearGalleryApp
import eu.cleargallery.app.R
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ServiceState(val service: Service, val account: String?, val lastBackup: Long)

/** The backups at a service to choose from, null while they are read. */
data class Choice(val service: Service, val backups: List<Pair<RemoteFile, LocalDateTime>>?)

/** Something to tell the user once. */
data class Notice(val text: Int, val name: String?)

class BackupViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearGalleryApp
    private val runner = app.backups
    private val google = GoogleBackup(application)
    val state = runner.state

    private val _services = MutableStateFlow<List<ServiceState>>(emptyList())
    val services: StateFlow<List<ServiceState>> = _services.asStateFlow()

    /** The service that is being connected or disconnected. */
    private val _busy = MutableStateFlow<Service?>(null)
    val busy: StateFlow<Service?> = _busy.asStateFlow()

    private val _choice = MutableStateFlow<Choice?>(null)
    val choice: StateFlow<Choice?> = _choice.asStateFlow()

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    private val _googleBackup = MutableStateFlow(google.on)
    val googleBackup: StateFlow<Boolean> = _googleBackup.asStateFlow()

    /** The photos and videos the app sees: how many, how large, and whether these are all. Null until they are read. */
    val library = app.media.items

    init {
        viewModelScope.launch {
            // Also after each backup, which has a new date then.
            state.collect { if (it !is BackupState.Running) refresh() }
        }
    }

    private suspend fun refresh() {
        _services.value = withContext(Dispatchers.IO) {
            val services = runner.services
            services.offered.map { ServiceState(it, services.account(it), services.lastBackup(it)) }
        }
    }

    fun readLibrary() = app.media.refresh()

    fun start(task: Task) = runner.start(task)
    fun stop() = runner.stop()
    fun dismiss() = runner.dismiss()
    fun noticed() {
        _notice.value = null
    }

    fun watch(on: Boolean) {
        runner.watched = on
    }

    fun setGoogleBackup(on: Boolean) {
        google.on = on
        _googleBackup.value = on
    }

    fun isMetered(): Boolean = app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Opens the page of the service with [browse], or Google's window with [ask]. */
    fun connect(service: Service, browse: (Uri) -> Unit, ask: (PendingIntent) -> Unit) = connecting(service, viewModelScope) {
        if (service == Service.GOOGLE_DRIVE) {
            val window = withContext(Dispatchers.IO) { runner.services.google.begin() }
            if (window != null) ask(window)
        } else {
            val page = withContext(Dispatchers.IO) { runner.services.oauth(service).begin() }
            browse(page.toUri())
        }
    }

    fun googleAnswered(data: Intent?) = connecting(Service.GOOGLE_DRIVE, app.scope) {
        withContext(Dispatchers.IO) { runner.services.google.finish(data) }
    }

    /** The browser is back. An address nobody has asked for is ignored. */
    fun browserAnswered(address: Uri) {
        val service = runner.services.serviceOf(address) ?: return
        // Not bound to this screen: the code of the service is good for only one try.
        connecting(service, app.scope) {
            withContext(Dispatchers.IO) {
                val services = runner.services
                val oauth = services.oauth(service)
                if (!oauth.finish(address.getQueryParameter("state"), address.getQueryParameter("code"))) return@withContext
                try {
                    services.setAccount(service, services.open(service).account())
                } catch (e: IOException) {
                    oauth.forget()
                    throw e
                }
            }
        }
    }

    private fun connecting(service: Service, scope: CoroutineScope, block: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = service
        scope.launch(Dispatchers.Main) {
            try {
                block()
            } catch (e: IOException) {
                Log.w("Backup", "Connecting failed: ${(e as? CloudFailure)?.trouble ?: e.javaClass.simpleName}")
                _notice.value = Notice(R.string.cloud_connect_failed, service.title)
            } finally {
                _busy.value = null
            }
            refresh()
        }
    }

    fun connectFailed(service: Service) {
        _notice.value = Notice(R.string.cloud_connect_failed, service.title)
    }

    fun disconnect(service: Service) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runner.services.disconnect(service) }
            _notice.value = Notice(R.string.cloud_disconnected, service.title)
            refresh()
        }
    }

    fun chooseFrom(service: Service) {
        _choice.value = Choice(service, null)
        viewModelScope.launch {
            try {
                val backups = withContext(Dispatchers.IO) {
                    runner.services.open(service).list(all = false)
                        .mapNotNull { file -> backupTime(file.path)?.let { file to it } }
                        .sortedByDescending { it.second }
                }
                // Closed meanwhile?
                if (_choice.value?.service == service) _choice.value = Choice(service, backups)
            } catch (e: IOException) {
                _choice.value = null
                _notice.value = Notice(textOf(problemOf(e)), null)
            }
        }
    }

    fun closeChoice() {
        _choice.value = null
    }
}

internal fun textOf(problem: Problem): Int = when (problem) {
    Problem.STOPPED -> R.string.problem_stopped
    Problem.OFFLINE -> R.string.problem_offline
    Problem.DISCONNECTED -> R.string.problem_disconnected
    Problem.CLOUD_FULL -> R.string.problem_cloud_full
    Problem.REFUSED -> R.string.problem_refused
    Problem.PHONE_FULL -> R.string.problem_phone_full
    Problem.NOT_A_BACKUP -> R.string.problem_not_a_backup
    Problem.NEWER -> R.string.problem_newer
    Problem.FILE -> R.string.problem_file
}

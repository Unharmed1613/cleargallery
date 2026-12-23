package eu.cleargallery.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.ui.kindOf
import eu.cleargallery.app.ui.leavable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val FILE = "file"
private const val TYPE = "type"

/** How long the other app may take to tell the type. After that, what the sender calls it counts. */
private const val TYPE_MS = 10_000L

/** How far a file of another app is, and what came of it. */
internal sealed interface Opened<out T> {
    data object Loading : Opened<Nothing>
    data object Failed : Opened<Nothing>
    class Shown<T>(val file: T) : Opened<T>
}

/**
 * The one file on screen. Held by the ViewModel, so that turning the phone neither reads it again nor
 * stops a [read] that is under way. [A] is what its address is kept as in [saved].
 */
internal class OpenHolder<A : Any, T : Any>(
    private val saved: SavedStateHandle,
    private val scope: CoroutineScope,
    private val read: suspend (address: A, sentType: String?) -> T?,
) {
    var opened by mutableStateOf<Opened<T>>(Opened.Loading)
        private set

    /** Whether a file was handed over, also one that must not be shown. */
    val isSet: Boolean get() = FILE in saved

    private var reading: Job? = null

    init {
        // The process was ended meanwhile.
        if (isSet) load()
    }

    /** Shows the file at [address] in place of the one before. Null stands for one that must not be shown. */
    fun open(address: A?, sentType: String?) {
        saved[TYPE] = sentType
        saved[FILE] = address
        load()
    }

    private fun load() {
        close()
        val address: A? = saved[FILE]
        val sentType: String? = saved[TYPE]
        if (address == null) {
            opened = Opened.Failed
            return
        }
        reading = scope.launch { opened = read(address, sentType)?.let { Opened.Shown(it) } ?: Opened.Failed }
    }

    /** Lets go of the file and of a read that is under way. */
    fun close() {
        reading?.cancel()
        opened = Opened.Loading
    }
}

/**
 * What [open] makes of a file of another app, null if it is neither photo nor video or does not open.
 * [sentType] is what the sender calls it, for a provider that does not know or does not answer.
 * Opening takes as long as it takes: the file may have to come from a server first.
 */
internal suspend fun <T : Any> openedFile(
    sentType: String?,
    getType: suspend () -> String?,
    open: suspend (Kind) -> T,
    reads: CoroutineDispatcher,
    onFailure: (Exception) -> Unit,
): T? = try {
    val type = withTimeoutOrNull(TYPE_MS) {
        try {
            reads.leavable(getType)
        } catch (e: Exception) {
            // Out of time, or nobody waits any more.
            currentCoroutineContext().ensureActive()
            onFailure(e)
            null
        }
    }
    (kindOf(type) ?: kindOf(sentType))?.let { open(it) }
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    onFailure(e)
    null
}

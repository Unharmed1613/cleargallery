package eu.cleargallery.app

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.ui.TrashAccess
import eu.cleargallery.app.ui.TrashResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What to say after a move: how much was moved, was not, or could not be looked up, and with
 * [stale] that the library has changed and nothing more was asked for.
 */
data class TrashMessage(
    val restoring: Boolean,
    val done: Int,
    val failed: Int,
    val unchecked: Int,
    val undo: Boolean,
    val stale: Boolean = false,
)

private val STALE = TrashResult(emptyList(), declined = false, stale = true)

/**
 * Moving to the trash and back as the user sees it: the one-time offer of the media management
 * access, the message and its undo. All of it runs on the thread of [scope], the main thread.
 *
 * [canOffer] is false where Android has no such access, [say] shows a message and returns whether
 * the user asked to undo, [changed] is called when the library is to be read again.
 */
class TrashHolder(
    private val scope: CoroutineScope,
    private val canOffer: Boolean,
    private val offered: suspend () -> Boolean,
    private val setOffered: suspend () -> Unit,
    private val say: suspend (TrashMessage) -> Boolean,
    private val deselect: suspend (List<MediaItem>) -> Unit,
    private val clearSelection: () -> Unit,
    private val changed: () -> Unit,
) {
    private val _offer = MutableStateFlow<CompletableDeferred<Boolean?>?>(null)

    /**
     * The open offer: true to open Android's page, false to delete right away, null to leave
     * everything as it is.
     */
    val offer: StateFlow<CompletableDeferred<Boolean?>?> = _offer

    /** MediaStore's version as last read. With another one, a number can stand for another file. */
    private var version: String? = null

    private var message: Job? = null
    private var deleting: Job? = null

    fun onLibrary(now: String?) {
        if (now == null) return
        val before = version
        version = now
        if (before == null || before == now) return
        clearSelection()
        // Takes the undo with it.
        message?.cancel()
        _offer.value?.complete(null)
    }

    /**
     * Whether the library still has the version [then], under which the items were read. Asks
     * MediaStore itself: the list on screen can be behind.
     */
    private suspend fun holds(then: String?, access: TrashAccess) =
        then != null && access.libraryVersion() == then

    /**
     * Moves to the trash what [pick] returns for the moment of the tap, items read under the library
     * version [version].
     */
    fun delete(pick: suspend () -> List<MediaItem>, version: String?, access: TrashAccess) {
        if (deleting?.isActive == true) return
        deleting = scope.launch {
            val items = pick()
            val current = holds(version, access)
            // All gone meanwhile: the grid only has to catch up.
            if (current && items.isEmpty()) return@launch changed()
            if (current && !offerAccess(access)) {
                // A new version closes the offer too, and that is not the user's choice.
                if (!holds(version, access)) after(STALE, false, items.size, version, access)
                return@launch
            }
            val result =
                if (current) access.setTrashed(items, true) { holds(version, access) } else STALE
            after(result, restoring = false, items.size, version, access)
        }
    }

    /**
     * Brings back from the trash what [pick] returns for the moment of the tap. [count] is how many
     * the user asked for.
     */
    fun restore(pick: suspend () -> List<MediaItem>, count: Int, version: String?, access: TrashAccess) {
        scope.launch {
            val items = pick()
            val result = access.setTrashed(items, false) { holds(version, access) }
            after(result, restoring = true, count, version, access)
        }
    }

    /** False if the user turned away, which leaves everything where it is. */
    private suspend fun offerAccess(access: TrashAccess): Boolean {
        if (!canOffer || access.managesMedia() || offered()) return true
        setOffered()
        val answer = CompletableDeferred<Boolean?>()
        _offer.value = answer
        val allow = try {
            answer.await()
        } finally {
            _offer.value = null
        }
        if (allow == true) access.openMediaAccessSettings()
        return allow != null
    }

    /** Says what has happened, as far as Android has confirmed it. */
    private suspend fun after(
        result: TrashResult,
        restoring: Boolean,
        count: Int,
        version: String?,
        access: TrashAccess,
    ) {
        val done = result.done
        if (done.isNotEmpty()) deselect(done)
        if (done.isNotEmpty() || !result.declined) changed()
        // Whatever was asked for and did not come back is to be said, also if it has vanished.
        val failed = if (restoring && !result.declined) count - done.size - result.unchecked else result.failed
        // A restore that worked shows itself.
        val told = if (restoring) 0 else done.size
        if (told == 0 && failed == 0 && result.unchecked == 0 && !result.stale) return
        val undo = !restoring && done.isNotEmpty() && holds(version, access)
        val next = TrashMessage(restoring, done.size, failed, result.unchecked, undo, result.stale)
        // A newer message takes the place of the one before.
        message?.cancel()
        message = scope.launch {
            if (say(next) && undo) restore({ done }, done.size, version, access)
        }
    }
}

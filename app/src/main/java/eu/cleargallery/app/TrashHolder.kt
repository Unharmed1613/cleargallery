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

/** What to say after a move: how much was moved, was not, or could not be looked up. */
data class TrashMessage(val restoring: Boolean, val done: Int, val failed: Int, val unchecked: Int, val undo: Boolean)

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
    @Volatile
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

    private fun holds(then: String?) = then == null || then == version

    /** Moves to the trash what [pick] returns for the moment of the tap. */
    fun delete(pick: suspend () -> List<MediaItem>, access: TrashAccess) {
        if (deleting?.isActive == true) return
        val then = version
        deleting = scope.launch {
            val items = pick()
            if (items.isEmpty() || !offerAccess(access) || !holds(then)) return@launch
            val result = access.setTrashed(items, true) { holds(then) }
            after(result, restoring = false, then, access)
        }
    }

    /** Brings back from the trash what [pick] returns for the moment of the tap. */
    fun restore(pick: suspend () -> List<MediaItem>, access: TrashAccess) {
        val then = version
        scope.launch {
            val items = pick()
            if (items.isEmpty()) return@launch
            val result = access.setTrashed(items, false) { holds(then) }
            after(result, restoring = true, then, access)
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
    private suspend fun after(result: TrashResult, restoring: Boolean, then: String?, access: TrashAccess) {
        val done = result.done
        if (done.isNotEmpty() || result.unchecked > 0) {
            deselect(done)
            changed()
        }
        // A restore that worked shows itself.
        val told = if (restoring) 0 else done.size
        if (told == 0 && result.failed == 0 && result.unchecked == 0) return
        val undo = !restoring && done.isNotEmpty() && holds(then)
        val next = TrashMessage(restoring, done.size, result.failed, result.unchecked, undo)
        // A newer message takes the place of the one before.
        message?.cancel()
        message = scope.launch {
            if (say(next) && undo && holds(then)) restore({ done }, access)
        }
    }
}

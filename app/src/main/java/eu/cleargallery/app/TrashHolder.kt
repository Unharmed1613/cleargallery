package eu.cleargallery.app

import eu.cleargallery.app.core.ItemKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.key
import eu.cleargallery.app.ui.TrashAccess
import eu.cleargallery.app.ui.TrashResult
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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

/** Closer together than this, two taps are one double tap: nobody reacts to a new picture that fast. */
private const val DOUBLE_TAP_MS = 500L

/**
 * Tells the further taps of a double tap from the first one. The picture can have changed in between,
 * so that they would hit the next one.
 */
class DoubleTap {
    private var last: Long? = null

    /** Whether a tap at [nowMs] belongs to the one before. */
    fun isRepeated(nowMs: Long): Boolean {
        val before = last
        last = nowMs
        return before != null && nowMs - before < DOUBLE_TAP_MS
    }
}

private val STALE = TrashResult(emptyList(), declined = false, stale = true)

/**
 * Moving to the trash and back as the user sees it: the one-time offer of the media management
 * access, the message and its undo. All of it runs on the thread of [scope], the main thread.
 *
 * [canOffer] is false where Android has no such access, [say] shows a message and returns whether
 * the user asked to undo, [removed] is told at once what has been moved to the trash and the library
 * version it was read under, [changed] is called when the library is to be read again. [worker] is
 * for what takes too long for the main thread.
 */
class TrashHolder(
    private val scope: CoroutineScope,
    private val canOffer: Boolean,
    private val offered: suspend () -> Boolean,
    private val setOffered: suspend () -> Unit,
    private val say: suspend (TrashMessage) -> Boolean,
    private val deselect: suspend (List<MediaItem>) -> Unit,
    private val clearSelection: () -> Unit,
    private val removed: suspend (List<MediaItem>, String?) -> Unit,
    private val changed: () -> Unit,
    private val worker: CoroutineContext = Dispatchers.Default,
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
    private var messageUndoes = false

    /** A tap on Delete that is not done with yet. [items] is what it asks for, once its turn has come. */
    private class Deletion(val version: String?) {
        var items: List<MediaItem> = emptyList()
    }

    private val deletions = ArrayList<Deletion>()

    // One deletion after the other, in the order of the taps.
    private val deleting = Mutex()
    private var restoring: Job? = null

    fun onLibrary(now: String?) {
        if (now == null) return
        val before = version
        version = now
        if (before == null || before == now) return
        clearSelection()
        // Takes the undo with it. Other messages stay, also the one about this change.
        if (messageUndoes) message?.cancel()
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
     * version [version]. A tap while another deletion is running waits for it. What that one asks for
     * already is left out, so that a second tap on the same picture does not ask twice.
     */
    fun delete(pick: suspend () -> List<MediaItem>, version: String?, access: TrashAccess) {
        val before = deletions.filter { it.version == version }
        val own = Deletion(version)
        deletions += own
        scope.launch {
            try {
                deleting.withLock {
                    val picked = pick()
                    own.items = notIn(before, picked)
                    if (picked.isEmpty() || own.items.isNotEmpty()) moveToTrash(own.items, version, access)
                }
            } finally {
                deletions -= own
            }
        }
    }

    /** What none of the deletions [before] has asked for. */
    private suspend fun notIn(before: List<Deletion>, picked: List<MediaItem>): List<MediaItem> {
        if (before.all { it.items.isEmpty() }) return picked
        return withContext(worker) {
            val asked = before.flatMapTo(HashSet<ItemKey>()) { deletion -> deletion.items.map { it.key } }
            picked.filter { it.key !in asked }
        }
    }

    private suspend fun moveToTrash(items: List<MediaItem>, version: String?, access: TrashAccess) {
        val current = holds(version, access)
        // All gone meanwhile: the grid only has to catch up.
        if (current && items.isEmpty()) return changed()
        if (current && !offerAccess(access)) {
            // A new version closes the offer too, and that is not the user's choice.
            if (!holds(version, access)) after(STALE, false, items.size, version, access)
            return
        }
        val result =
            if (current) access.setTrashed(items, true) { holds(version, access) } else STALE
        after(result, restoring = false, items.size, version, access)
    }

    /**
     * The Restore button: brings back from the trash what [pick] returns for the moment of the tap.
     * [count] is how many the user asked for. A second tap while the first is running is ignored.
     */
    fun restore(pick: suspend () -> List<MediaItem>, count: Int, version: String?, access: TrashAccess) {
        if (restoring?.isActive == true) return
        restoring = scope.launch { bringBack(pick(), count, version, access) }
    }

    /** Also what Undo does, which is never dropped: [access] takes one request after the other. */
    private suspend fun bringBack(items: List<MediaItem>, count: Int, version: String?, access: TrashAccess) {
        val result =
            if (holds(version, access)) access.setTrashed(items, false) { holds(version, access) } else STALE
        after(result, restoring = true, count, version, access)
    }

    /**
     * Runs [use] if the library still has [version], under which its numbers were picked, and says so
     * if not. [live] reads MediaStore's version at this moment.
     */
    fun withCurrent(version: String?, live: suspend () -> String?, use: suspend () -> Unit) {
        scope.launch {
            if (version != null && live() == version) use() else libraryChanged()
        }
    }

    /** Says that the library has changed, for a tap that could not be followed because of it. */
    fun libraryChanged() {
        changed()
        tell(TrashMessage(restoring = false, done = 0, failed = 0, unchecked = 0, undo = false, stale = true))
    }

    /** Shows [next] in place of the message before and runs [onUndo] if the user asks for it. */
    private fun tell(next: TrashMessage, onUndo: () -> Unit = {}) {
        message?.cancel()
        messageUndoes = next.undo
        message = scope.launch {
            if (say(next) && next.undo) onUndo()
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
        if (!restoring && done.isNotEmpty()) removed(done, version)
        if (done.isNotEmpty()) deselect(done)
        if (done.isNotEmpty() || !result.declined) changed()
        // Whatever was asked for and did not come back is to be said, also if it has vanished.
        val failed = if (restoring && !result.declined) {
            (count - done.size - result.unchecked - result.already).coerceAtLeast(0)
        } else {
            result.failed
        }
        // A restore that worked shows itself.
        val told = if (restoring) 0 else done.size
        if (told == 0 && failed == 0 && result.unchecked == 0 && !result.stale) return
        val undo = !restoring && done.isNotEmpty() && holds(version, access)
        val next = TrashMessage(restoring, done.size, failed, result.unchecked, undo, result.stale)
        tell(next) { scope.launch { bringBack(done, done.size, version, access) } }
    }
}

package eu.cleargallery.app

import eu.cleargallery.app.core.Change
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.canBeUndone
import eu.cleargallery.app.core.folder
import eu.cleargallery.app.core.folderName
import eu.cleargallery.app.core.isSameAs
import eu.cleargallery.app.core.undone
import eu.cleargallery.app.ui.ChangeAccess
import eu.cleargallery.app.ui.ChangeResult
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ChangeKind { MOVED, COPIED, RENAMED, MOVED_BACK }

/** What else there is to say about a copy. */
enum class ChangeNote { NO_SPACE, WITHOUT_PLACE }

/**
 * What to say after a change: how many items it reached and how many not, the [album] they went to,
 * and with [stale] that the library has changed and nothing more was touched.
 */
data class ChangeMessage(
    val kind: ChangeKind,
    val done: Int,
    val failed: Int,
    val album: String?,
    override val undo: Boolean,
    val stale: Boolean = false,
    val note: ChangeNote? = null,
) : Message

/** How far a running change is. */
data class Progress(val kind: ChangeKind, val done: Int, val total: Int)

/**
 * Changing where items are, as the user sees it: past [gate], with [progress], a message of
 * [messenger] and its undo. All of it runs on the thread of [scope], the main thread.
 *
 * [changed] is called when the library is to be read again. [worker] is for what takes too long for
 * the main thread. A new library version is followed by [TrashHolder.onLibrary], for the message and
 * the offer both share.
 */
class ChangeHolder(
    private val scope: CoroutineScope,
    private val messenger: Messenger,
    private val gate: MediaAccessGate,
    private val deselect: suspend (List<MediaItem>) -> Unit,
    private val changed: () -> Unit,
    private val worker: CoroutineContext = Dispatchers.Default,
) {
    private val _progress = MutableStateFlow<Progress?>(null)

    /** Null while nothing is being changed, and until Android has agreed to it. */
    val progress: StateFlow<Progress?> = _progress

    // One change after the other: an undo waits for a running move.
    private val changing = Mutex()
    private var moving: Job? = null
    private var request: Job? = null

    /** Whether the library still has the version [then], under which the items were read. */
    private suspend fun holds(then: String?, access: ChangeAccess) =
        then != null && access.libraryVersion() == then

    /**
     * Moves to the folder [to] what [pick] returns, items read under the library version [version].
     * What is there already is left alone. Ignored while another move is running.
     */
    fun move(pick: suspend () -> List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) {
        if (moving?.isActive == true) return
        moving = scope.launch {
            changing.withLock { moveNow(pick(), to, version, access) }
        }
    }

    private suspend fun moveNow(items: List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) {
        val album = folderName(to.relativePath)
        val stale = ChangeResult(emptyList(), declined = false, stale = true)
        if (!holds(version, access)) return after(ChangeKind.MOVED, stale, items.size, album, version, access)
        // All gone meanwhile: the grid only has to catch up.
        if (items.isEmpty()) return changed()
        val changes = withContext(worker) {
            items.filterNot { it.folder isSameAs to }.map { Change(it, to, it.name) }
        }
        if (changes.isEmpty()) return
        if (!gate.pass(access)) {
            // A new version closes the offer too, and that is not the user's choice.
            if (!holds(version, access)) after(ChangeKind.MOVED, stale, items.size, album, version, access)
            return
        }
        val result = change(ChangeKind.MOVED, changes, version, access)
        after(ChangeKind.MOVED, result, changes.size, album, version, access)
    }

    /** What Undo does. It asks for nothing: Android still lets the app write to what it agreed to. */
    private suspend fun moveBack(done: List<Change>, version: String?, access: ChangeAccess) {
        val changes = withContext(worker) { done.map { it.undone() } }
        val result = change(ChangeKind.MOVED_BACK, changes, version, access)
        after(ChangeKind.MOVED_BACK, result, changes.size, album = null, version, access)
    }

    /** Stops the running change. What is done by then stays and is said. */
    fun cancel() {
        request?.cancel()
    }

    /** Makes [changes] in a job of their own, so that [cancel] leaves the rest here running. */
    private suspend fun change(
        kind: ChangeKind,
        changes: List<Change>,
        version: String?,
        access: ChangeAccess,
    ): ChangeResult {
        var result: ChangeResult? = null
        try {
            coroutineScope {
                request = launch {
                    result = access.change(changes, { holds(version, access) }) {
                        _progress.value = Progress(kind, it, changes.size)
                    }
                }
            }
        } finally {
            _progress.value = null
        }
        // Cancelled before anything began.
        return result ?: ChangeResult(emptyList(), declined = true)
    }

    /** Says what has happened to the [count] items that were asked for. */
    private suspend fun after(
        kind: ChangeKind,
        result: ChangeResult,
        count: Int,
        album: String?,
        version: String?,
        access: ChangeAccess,
    ) {
        val done = result.done
        val back = kind == ChangeKind.MOVED_BACK
        if (!back && done.isNotEmpty()) deselect(withContext(worker) { done.map { it.item } })
        if (done.isNotEmpty() || !result.declined) changed()
        // An undo is not offered again, so all that stayed is to be said, whatever stopped it.
        val failed = if (back) count - done.size else result.failed
        // An undo that worked shows itself.
        val told = if (back) 0 else done.size
        if (told == 0 && failed == 0 && !result.stale) return
        // All or nothing: an undo that must fail for some is not promised.
        val undo = !back && done.isNotEmpty() && withContext(worker) { done.all { it.canBeUndone } } &&
            holds(version, access)
        messenger.tell(ChangeMessage(kind, done.size, failed, album, undo, result.stale)) {
            scope.launch { changing.withLock { moveBack(done, version, access) } }
        }
    }
}

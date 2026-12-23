package eu.cleargallery.app

import android.os.SystemClock
import eu.cleargallery.app.core.Change
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.canBeUndone
import eu.cleargallery.app.core.folder
import eu.cleargallery.app.core.folderName
import eu.cleargallery.app.core.isSameAs
import eu.cleargallery.app.core.newName
import eu.cleargallery.app.core.undone
import eu.cleargallery.app.data.CopyResult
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

/**
 * How far a running change is. [startedAt] is when Android had agreed to it, on the clock of
 * [ChangeHolder]. It tells one change from the next.
 */
data class Progress(val kind: ChangeKind, val done: Int, val total: Int, val startedAt: Long)

/**
 * Changing where items are and what they are called, and copying them, as the user sees it: with
 * [progress], a message of [messenger] and its undo. Only changes pass [gate], a copy needs no leave
 * from Android. All of it runs on the thread of [scope], the main thread.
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
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    private val _progress = MutableStateFlow<Progress?>(null)

    /** Null while nothing is being changed, and until Android has agreed to it. */
    val progress: StateFlow<Progress?> = _progress

    // One after the other: an undo waits for a running move, copy or rename.
    private val changing = Mutex()
    private var placing: Job? = null
    private var request: Job? = null

    /** Whether the library still has the version [then], under which the items were read. */
    private suspend fun holds(then: String?, access: ChangeAccess) =
        then != null && access.libraryVersion() == then

    /**
     * Moves to the folder [to] what [pick] returns, items read under the library version [version].
     * What is there already is left alone. Ignored while another move, copy or rename is running.
     */
    fun move(pick: suspend () -> List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) =
        place { moveNow(pick(), to, version, access) }

    /**
     * Copies to the folder [to] what [pick] returns, items read under the library version [version].
     * It changes no existing file, so Android asks nothing and there is nothing to undo. Ignored while
     * another move, copy or rename is running.
     */
    fun copy(pick: suspend () -> List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) =
        place { copyNow(pick(), to, version, access) }

    /**
     * Renames to [base] the item [pick] returns, one read under the library version [version]. It keeps
     * its folder and extension. Only a failure is said, and there is no undo; the one of an earlier move
     * is taken away. Ignored while another move, copy or rename is running.
     */
    fun rename(pick: suspend () -> List<MediaItem>, base: String, version: String?, access: ChangeAccess) =
        place { renameNow(pick().firstOrNull(), base, version, access) }

    private fun place(run: suspend () -> Unit) {
        if (placing?.isActive == true) return
        placing = scope.launch { changing.withLock { run() } }
    }

    private suspend fun moveNow(items: List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) {
        val album = folderName(to.relativePath)
        val stale = ChangeResult(emptyList(), declined = false, stale = true)
        if (!holds(version, access)) return after(ChangeKind.MOVED, stale, items.size, album, version, access)
        // All gone meanwhile: the grid only has to catch up.
        if (items.isEmpty()) return changed()
        val changes = withContext(worker) {
            items.filterNot { it.folder isSameAs to }.map { Change(it, to = to) }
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

    private suspend fun renameNow(item: MediaItem?, base: String, version: String?, access: ChangeAccess) {
        val stale = ChangeResult(emptyList(), declined = false, stale = true)
        if (item == null || !holds(version, access)) {
            return after(ChangeKind.RENAMED, stale, count = 1, album = null, version, access)
        }
        val name = newName(item, base)
        if (name == item.name) return
        if (!gate.pass(access)) {
            // As for a move.
            if (!holds(version, access)) after(ChangeKind.RENAMED, stale, count = 1, album = null, version, access)
            return
        }
        val result = change(ChangeKind.RENAMED, listOf(Change(item, name = name)), version, access)
        // It would bring the old name back as well.
        if (result.done.isNotEmpty()) messenger.dropUndo { it is ChangeMessage }
        after(ChangeKind.RENAMED, result, count = 1, album = null, version, access)
    }

    private suspend fun copyNow(items: List<MediaItem>, to: FolderKey, version: String?, access: ChangeAccess) {
        val held = holds(version, access)
        // All gone meanwhile: the grid only has to catch up.
        if (held && items.isEmpty()) return changed()
        val result = if (!held) {
            CopyResult(emptyList(), failed = 0, stale = true)
        } else {
            // Null if it was cancelled before anything began.
            stoppable { access.copy(items, to, { holds(version, access) }, progressOf(ChangeKind.COPIED, items.size)) }
                ?: return
        }
        val done = result.done
        if (done.isNotEmpty()) deselect(done)
        if (done.isNotEmpty() || result.failed > 0 || result.stale) changed()
        val note = when {
            result.noSpace -> ChangeNote.NO_SPACE
            result.withoutPlace && done.isNotEmpty() -> ChangeNote.WITHOUT_PLACE
            else -> null
        }
        // Cancelled before the first copy was finished.
        if (done.isEmpty() && result.failed == 0 && !result.stale && note == null) return
        val album = folderName(to.relativePath)
        messenger.tell(
            ChangeMessage(ChangeKind.COPIED, done.size, result.failed, album, undo = false, result.stale, note),
        )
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

    /** What passes the progress of one change on. It begins with the first report. */
    private fun progressOf(kind: ChangeKind, total: Int): (Int) -> Unit {
        var startedAt: Long? = null
        return { done ->
            val start = startedAt ?: clock().also { startedAt = it }
            _progress.value = Progress(kind, done, total, start)
        }
    }

    /**
     * Runs [work], which reports to [progress], in a job of its own, so that [cancel] leaves the rest
     * here running. Null if it was cancelled before it began.
     */
    private suspend fun <T : Any> stoppable(work: suspend () -> T): T? {
        var result: T? = null
        try {
            coroutineScope { request = launch { result = work() } }
        } finally {
            _progress.value = null
        }
        return result
    }

    private suspend fun change(
        kind: ChangeKind,
        changes: List<Change>,
        version: String?,
        access: ChangeAccess,
    ): ChangeResult =
        stoppable { access.change(changes, { holds(version, access) }, progressOf(kind, changes.size)) }
            ?: ChangeResult(emptyList(), declined = true)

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
        // An undo or a new name that worked shows itself.
        val told = if (kind == ChangeKind.MOVED) done.size else 0
        if (told == 0 && failed == 0 && !result.stale) return
        // All or nothing: an undo that must fail for some is not promised.
        val undo = kind == ChangeKind.MOVED && done.isNotEmpty() &&
            withContext(worker) { done.all { it.canBeUndone } } && holds(version, access)
        messenger.tell(ChangeMessage(kind, done.size, failed, album, undo, result.stale)) {
            scope.launch { changing.withLock { moveBack(done, version, access) } }
        }
    }
}

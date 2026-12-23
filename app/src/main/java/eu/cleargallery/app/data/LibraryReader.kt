package eu.cleargallery.app.data

import eu.cleargallery.app.core.ItemKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.key
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long the library has to be quiet before it is read again. */
private const val QUIET_MS = 500L

/** How long a library that is never quiet can put that off. */
private const val LONGEST_WAIT_MS = 2_000L

/** What [LibraryReader] needs from Android. */
internal interface Library {
    /** Whether the app may read any photo or video. */
    fun mayRead(): Boolean

    /** What the app may read, see [MediaRepository]. */
    fun grant(): Any?

    /** Null if it cannot be told. */
    fun stamp(grant: Any?): LibraryStamp?

    fun state(): ReadState

    /** All items, or only the [limit] newest. */
    suspend fun query(limit: Int?): List<MediaItem>
}

/**
 * Decides when the library is read. A running read finishes, and one more follows if something has
 * changed meanwhile: during steady changes a list would otherwise never be complete. Only another
 * access or library version stops a read, since its result would be worth nothing.
 *
 * Everything here runs on [confined], which must do one thing at a time.
 */
internal class LibraryReader(
    private val library: Library,
    private val scope: CoroutineScope,
    private val confined: CoroutineDispatcher,
    private val onFailure: (Exception) -> Unit,
) {
    private val _items = MutableStateFlow<MediaList?>(null)

    /** Null while nothing has been loaded yet. */
    val items: StateFlow<MediaList?> = _items.asStateFlow()

    private val _failed = MutableStateFlow(false)

    /** Whether the last read failed. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private var run: Job? = null
    private var again = false

    /** What the running or last successful read covers. */
    private var covered: LibraryStamp? = null
    private var lastGrant: Any? = null

    /** What has gone since the running read began, by library version. The read may still find it. */
    private val gone = HashSet<Pair<String, ItemKey>>()

    private var quiet: Job? = null
    private var longest: Job? = null

    /** The library has changed, possibly not for the last time. */
    fun onChange() {
        scope.launch(confined) {
            quiet?.cancel()
            quiet = scope.launch(confined) { settle(QUIET_MS) }
            if (longest == null) longest = scope.launch(confined) { settle(LONGEST_WAIT_MS) }
        }
    }

    private suspend fun settle(waitMs: Long) {
        delay(waitMs)
        // One of the two is this one, which has nothing left to wait for.
        quiet?.cancel()
        longest?.cancel()
        longest = null
        readIfChanged()
    }

    /** Reads the library again unless nothing has changed. */
    fun refresh() {
        scope.launch(confined) { readIfChanged() }
    }

    /**
     * Takes [items] off the list at once, before the next read shows them gone. Does nothing to a list
     * of another library version than theirs, where their numbers can stand for other files.
     */
    suspend fun remove(items: List<MediaItem>, version: String?) {
        if (version == null) return
        withContext(confined) {
            if (run != null) items.mapTo(gone) { version to it.key }
            val keys = items.mapTo(HashSet()) { it.key }
            _items.update { list ->
                if (list?.version == version) list.copy(items = list.items.filter { it.key !in keys }) else list
            }
        }
    }

    private fun readIfChanged() {
        if (!library.mayRead()) {
            stop()
            covered = null
            _failed.value = false
            // The next access begins with the newest items, as the first one did.
            _items.value = null
            return
        }
        val granted = library.grant()
        val stamp = library.stamp(granted)
        if (stamp != null && isCurrent(stamp, covered)) return
        if (run != null) {
            if (granted == lastGrant && !hasNewVersion(stamp, covered)) {
                again = true
                return
            }
            stop()
        }
        covered = stamp
        // What was read with other rights is not the whole library under the new ones.
        if (granted != lastGrant) _items.update { it?.copy(complete = false) }
        lastGrant = granted
        gone.clear()
        _failed.value = false
        run = scope.launch(confined) {
            read()
            // A read that was stopped does not get here.
            run = null
            if (again) {
                again = false
                readIfChanged()
            }
        }
    }

    private fun stop() {
        run?.cancel()
        run = null
        again = false
    }

    private suspend fun read() {
        try {
            val versioned = publishLibrary(_items, library::state, ::withoutGone, library::query)
            // Without a version nothing can be deleted, so such a list is read again next time.
            if (!versioned) covered = null
        } catch (e: Exception) {
            // A stopped read ends here too: it must neither report nor touch what the newer one covers.
            currentCoroutineContext().ensureActive()
            onFailure(e)
            covered = null
            _failed.value = true
        }
    }

    private fun withoutGone(list: MediaList): MediaList {
        if (gone.isEmpty() || list.version == null) return list
        return list.copy(items = list.items.filter { list.version to it.key !in gone })
    }
}

/** Whether a volume has another version [now] than the read that covers [covered] began with. */
internal fun hasNewVersion(now: LibraryStamp?, covered: LibraryStamp?): Boolean {
    val before = covered?.volumes ?: return false
    return now?.volumes.orEmpty().any { (volume, stamp) -> before[volume]?.let { it.version != stamp.version } ?: false }
}

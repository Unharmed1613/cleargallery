package eu.cleargallery.app

import android.os.SystemClock
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.key
import eu.cleargallery.app.core.staysAsIs
import eu.cleargallery.app.data.Prepared
import eu.cleargallery.app.data.Shared
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What to say after preparing: how many items [failed], that it does not all fit ([noSpace]), or with
 * [stale] that the library has changed and nothing goes out.
 */
data class ShareMessage(val failed: Int, val noSpace: Boolean = false, val stale: Boolean = false) : Message {
    override val undo get() = false
}

/** What the open sheet is about: [items] read under the library version [version]. */
data class ShareChoice(val items: List<MediaItem>, val version: String?) {
    val hasPhotos: Boolean get() = items.any { it.kind == Kind.PHOTO }
}

/**
 * [count] items cannot be cleaned, and the user has to say what happens to them. [othersReady] tells
 * whether there is anything to send without them.
 */
data class NotCleanQuestion(val count: Int, val othersReady: Boolean)

/** How far preparing is. [startedAt] is when it began, on the clock of [ShareHolder]. */
data class ShareProgress(val done: Int, val total: Int, val startedAt: Long)

/**
 * Sharing as the user sees it: the sheet ([choice]), preparing with [progress], the [question] about
 * what cannot be cleaned, and what is [ready] to be handed to another app. All of it runs on the thread
 * of [scope], the main thread.
 *
 * With cleaning switched on, an item gets into [ready] as it is only through [answer] with `withThem`:
 * everything else there is a cleaned copy. [version] is MediaStore's version at this moment, [prepare]
 * makes the copies, see [eu.cleargallery.app.data.ShareWriter.prepare], and [asIs] gives what goes out
 * for an item that is not copied.
 */
class ShareHolder(
    private val scope: CoroutineScope,
    private val messenger: Messenger,
    private val version: suspend () -> String?,
    private val prepare: suspend (List<MediaItem>, ShareOptions, suspend () -> Boolean, (Int) -> Unit) -> Prepared,
    private val asIs: (MediaItem) -> Shared,
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    private val _choice = MutableStateFlow<ShareChoice?>(null)

    /** Null while the sheet is closed. */
    val choice: StateFlow<ShareChoice?> = _choice

    private val _progress = MutableStateFlow<ShareProgress?>(null)

    /** Null while nothing is being prepared, also if nothing has to be. */
    val progress: StateFlow<ShareProgress?> = _progress

    private val _question = MutableStateFlow<NotCleanQuestion?>(null)
    val question: StateFlow<NotCleanQuestion?> = _question

    private val _ready = MutableStateFlow<List<Shared>?>(null)

    /** What is ready to go out, until [handedOver]. */
    val ready: StateFlow<List<Shared>?> = _ready

    /** What waits for the answer to the [question]. */
    private class Held(val choice: ShareChoice, val prepared: Prepared)

    private var held: Held? = null
    private var running: Job? = null

    /** Opens the sheet for [items], read under the library version [version]. Ignored while preparing. */
    fun open(items: List<MediaItem>, version: String?) {
        if (items.isEmpty() || running?.isActive == true) return
        _choice.value = ShareChoice(items, version)
    }

    /** Closes the sheet. */
    fun close() {
        _choice.value = null
    }

    /** Prepares what the sheet is about as [options] ask and closes it. Ignored while preparing. */
    fun start(options: ShareOptions) {
        val chosen = _choice.value ?: return
        if (running?.isActive == true) return
        close()
        dismissQuestion()
        _ready.value = null
        val before = running
        running = scope.launch {
            // What was cancelled may still be at work, and only one is at a time.
            before?.join()
            prepareNow(chosen, options)
        }
    }

    /**
     * Sends what is ready, [withThem] also the items that cannot be cleaned, as they are. Those are
     * read by their numbers, so nothing goes out if the library has another version by now.
     */
    fun answer(withThem: Boolean) {
        val open = held ?: return
        dismissQuestion()
        // The copies are files of the app, whatever has become of the library.
        if (!withThem) return handOver(open.prepared.ready)
        running = scope.launch {
            if (!holds(open.choice.version)) return@launch messenger.tell(ShareMessage(failed = 0, stale = true))
            handOver(withUnchanged(open))
        }
    }

    /** Sends nothing. The copies are removed with the old runs. */
    fun dismissQuestion() {
        held = null
        _question.value = null
    }

    /** Stops preparing. Nothing goes out. */
    fun cancel() {
        running?.cancel()
        _progress.value = null
    }

    /** What was [ready] has been given to another app. */
    fun handedOver() {
        _ready.value = null
    }

    private suspend fun holds(then: String?) = then != null && version() == then

    private suspend fun prepareNow(chosen: ShareChoice, options: ShareOptions) {
        val stillHolds: suspend () -> Boolean = { holds(chosen.version) }
        if (!stillHolds()) return messenger.tell(ShareMessage(failed = 0, stale = true))
        if (staysAsIs(chosen.items, options)) return handOver(chosen.items.map(asIs))
        _progress.value = ShareProgress(0, chosen.items.size, clock())
        val prepared = try {
            // Reports come from another thread, also after a cancel: they find nothing to change then.
            prepare(chosen.items, options, stillHolds) { done -> _progress.update { it?.copy(done = done) } }
        } finally {
            _progress.value = null
        }
        if (prepared.noSpace || prepared.stale) {
            return messenger.tell(ShareMessage(failed = 0, prepared.noSpace, prepared.stale))
        }
        if (prepared.failed > 0) messenger.tell(ShareMessage(prepared.failed))
        if (prepared.notClean.isEmpty()) return handOver(prepared.ready)
        held = Held(chosen, prepared)
        _question.value = NotCleanQuestion(prepared.notClean.size, othersReady = prepared.ready.isNotEmpty())
    }

    /** The copies and the items that could not be cleaned, in the order of the items. */
    private fun withUnchanged(open: Held): List<Shared> {
        val copies = open.prepared.ready.associateBy { it.item.key }
        val notClean = open.prepared.notClean.mapTo(HashSet()) { it.key }
        return open.choice.items.mapNotNull { item ->
            copies[item.key] ?: if (item.key in notClean) asIs(item) else null
        }
    }

    private fun handOver(out: List<Shared>) {
        if (out.isNotEmpty()) _ready.value = out
    }
}

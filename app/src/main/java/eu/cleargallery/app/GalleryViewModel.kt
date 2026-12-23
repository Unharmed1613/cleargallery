package eu.cleargallery.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.storage.StorageManager
import android.util.Log
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.cleargallery.app.core.Folder
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.buildTimeline
import eu.cleargallery.app.core.daysLeft
import eu.cleargallery.app.core.deselectMoved
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.key
import eu.cleargallery.app.core.itemsWith
import eu.cleargallery.app.core.namesByVolume
import eu.cleargallery.app.core.timelineOrder
import eu.cleargallery.app.data.Hints
import eu.cleargallery.app.data.MediaList
import eu.cleargallery.app.data.Thumbnails
import eu.cleargallery.app.data.TrashedItem
import eu.cleargallery.app.ui.GridPosition
import eu.cleargallery.app.ui.TrashAccess
import eu.cleargallery.app.ui.VideoPlayback
import eu.cleargallery.app.ui.ViewerPosition
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which items a grid shows. */
sealed interface Source {
    data object All : Source
    data class InFolder(val volume: String, val relativePath: String) : Source
    data object Favorites : Source
    data object Trashed : Source
}

/** The areas of the bottom bar. */
enum class Tab { TIMELINE, FOLDERS, FAVORITES }

/** A timeline and what it was made of. [complete] is false while the library is still being read. */
data class GridModel(
    val source: Source,
    val timeline: Timeline,
    val columns: Int,
    val zone: ZoneId,
    val complete: Boolean,
)

/**
 * The folders with the card names of their volumes, see [namesByVolume]. Not a data class: the flow
 * compares on the main thread.
 */
class FolderList(val folders: List<Folder>, val cardNames: Map<String, String?>, val complete: Boolean)

/** The trash as read, and MediaStore's version it was read under, null if unknown. */
private class TrashRead(val items: Result<List<TrashedItem>>, val version: String?)

/** The trash as it was read. [grid] is null if it could not be read. */
class TrashState(val grid: GridModel?, val daysLeft: Map<Long, Int>, val version: String? = null)

/** What decides which day a date belongs to and what that day is called. */
data class Calendar(val today: LocalDate, val zone: ZoneId)

private const val TAB = "tab"
private const val VOLUME = "folderVolume"
private const val PATH = "folderPath"
private const val VIEWED = "viewed"
private const val VIEWED_FILE = "viewedFile"
private const val TRASH = "trash"

private fun now(): Calendar = ZoneId.systemDefault().let { Calendar(LocalDate.now(it), it) }

class GalleryViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ClearGalleryApp
    private val media = app.media
    private val favorites = app.favorites

    val thumbnails = Thumbnails(application.contentResolver, (Runtime.getRuntime().maxMemory() / 8).toInt())

    private val columns = MutableStateFlow(0)

    private val _calendar = MutableStateFlow(now())
    val calendar: StateFlow<Calendar> = _calendar

    val tab: StateFlow<Tab> = saved.getStateFlow(TAB, Tab.TIMELINE.name)
        .map(Tab::valueOf)
        .stateIn(viewModelScope, SharingStarted.Eagerly, Tab.valueOf(saved[TAB] ?: Tab.TIMELINE.name))

    private fun savedFolder(): Source.InFolder? {
        val volume: String = saved[VOLUME] ?: return null
        val path: String = saved[PATH] ?: return null
        return Source.InFolder(volume, path)
    }

    private val _folder = MutableStateFlow(savedFolder())

    /** The folder that is open in the folders area. */
    val folder: StateFlow<Source.InFolder?> = _folder

    // The scroll positions live here, so that each area keeps its place, also when the phone is turned.
    val timelinePosition = GridPosition()
    var folderPosition = GridPosition()
        private set
    val foldersState = LazyGridState()
    val favoritesPosition = GridPosition()

    /** The item the single view shows, null while it is closed. It shows the current area. */
    val viewedId: StateFlow<Long?> = saved.getStateFlow(VIEWED, null)

    /** The pages of the single view. Null while it is closed, and until it is found again after a restart. */
    var viewer by mutableStateOf<ViewerPosition?>(null)
        private set

    val video = VideoPlayback(application)

    /** The picture whose tile the grid shall bring into view. */
    var reveal by mutableStateOf<MediaItem?>(null)
        private set

    val timeline: StateFlow<GridModel?> = models(media.items.map { list ->
        list?.let { Triple(Source.All, it.items, it.complete) }
    })

    val folders: StateFlow<FolderList?> = media.items
        .map { list ->
            list?.let {
                val folders = foldersOf(it.items)
                FolderList(folders, namesByVolume(folders, ::cardName), it.complete)
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    val folderTimeline: StateFlow<GridModel?> = models(combine(folders, _folder) { list, open ->
        if (list == null || open == null) return@combine null
        val items = list.folders.find { it.volume == open.volume && it.relativePath == open.relativePath }?.items
        Triple(open, items.orEmpty(), list.complete)
    })

    // The marks and the list they belong to, so that the area never mixes two reads.
    private val marked = favorites.marked.shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    /** The numbers of the marked items, for the hearts on the tiles. */
    val favoriteIds: StateFlow<Set<Long>> = marked
        .map { it.ids }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    val favoriteTimeline: StateFlow<GridModel?> = models(
        marked
            .map { Triple(Source.Favorites, it.list.items.filter { item -> item.id in it.ids }, it.list.complete) }
            .flowOn(Dispatchers.Default),
    )

    private fun models(
        input: Flow<Triple<Source, List<MediaItem>, Boolean>?>,
    ): StateFlow<GridModel?> = combine(input, columns, _calendar.map { it.zone }.distinctUntilChanged()) { source, columns, zone ->
        if (source == null || columns == 0) return@combine null
        val (of, items, complete) = source
        GridModel(of, buildTimeline(items, columns, zone), columns, zone, complete)
    }
        .filterNotNull()
        // Sorting many items takes too long for the main thread.
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val dayChange = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshCalendar()
    }

    init {
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        ContextCompat.registerReceiver(application, dayChange, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onCleared() {
        video.release()
        getApplication<Application>().unregisterReceiver(dayChange)
    }

    fun refreshCalendar() {
        _calendar.value = now()
    }

    fun setColumns(count: Int) {
        columns.value = count
    }

    fun selectTab(tab: Tab) {
        clearSelection()
        reveal = null
        saved[TAB] = tab.name
    }

    /** Sets the columns if no grid has done so, so that there are timelines to view. */
    fun ensureColumns(count: Int) {
        columns.compareAndSet(0, count)
    }

    fun openViewer(grid: GridModel, item: MediaItem) {
        val page = grid.timeline.items.binarySearch(item, timelineOrder)
        if (page < 0) return
        viewer = ViewerPosition(grid.timeline.items, page)
        viewing(item)
    }

    fun restoreViewer(items: List<MediaItem>, page: Int) {
        viewer = ViewerPosition(items, page)
    }

    /** The single view shows [item] now. */
    fun viewing(item: MediaItem) {
        saved[VIEWED_FILE] = file(item)
        saved[VIEWED] = item.id
        video.keepOnly(item.id)
    }

    /**
     * Tells what was viewed before the process ended, also off the main thread. The number alone could
     * by now be another file's.
     */
    fun viewedBefore(): (MediaItem) -> Boolean {
        val id = viewedId.value
        val viewed: String? = saved[VIEWED_FILE]
        return { it.id == id && file(it) == viewed }
    }

    private fun file(item: MediaItem) = "${item.size}/${item.name}"

    fun closeViewer() {
        viewer?.current?.let { reveal = it }
        video.release()
        viewer = null
        saved[VIEWED_FILE] = null
        saved[VIEWED] = null
    }

    fun revealed() {
        reveal = null
    }

    /** The numbers of the selected items. Empty while nothing is being selected. */
    var selection by mutableStateOf(emptySet<Long>(), referentialEqualityPolicy())
        private set

    fun select(ids: Set<Long>) {
        selection = ids
    }

    fun clearSelection() = select(emptySet())

    /** The timeline of the area on screen, null if there is none. */
    fun shownGrid(): GridModel? = when (tab.value) {
        Tab.TIMELINE -> timeline.value
        Tab.FOLDERS -> folderTimeline.value?.takeIf { it.source == _folder.value }
        Tab.FAVORITES -> favoriteTimeline.value
    }

    fun selectAll(grid: GridModel?) {
        if (grid == null) return
        val before = selection
        viewModelScope.launch {
            val all = withContext(Dispatchers.Default) {
                grid.timeline.items.mapTo(HashSet(grid.timeline.items.size * 2)) { it.id }
            }
            // Not if the user has gone on meanwhile.
            if (selection === before) select(all)
        }
    }

    /**
     * What returns the items with these numbers as they are at this moment, newest first. For each
     * action anew: an item held from before a rename no longer finds its mark.
     */
    private fun picker(ids: Set<Long>, list: MediaList? = media.items.value): suspend () -> List<MediaItem> =
        { withContext(Dispatchers.Default) { itemsWith(list?.items.orEmpty(), ids) } }

    /** The selection, unless the numbers have changed their meaning since it was made. */
    private fun selectionNow(): Set<Long> {
        trasher.onLibrary(media.items.value?.version)
        return selection
    }

    /** What returns [shown] as it is now. */
    private fun picker(shown: MediaItem, list: MediaList? = media.items.value): suspend () -> List<MediaItem> {
        trasher.onLibrary(list?.version)
        val pick = picker(setOf(shown.id), list)
        return { pick().filter { it.key == shown.key } }
    }

    fun withSelection(use: (List<MediaItem>) -> Unit) {
        val pick = picker(selectionNow())
        viewModelScope.launch { use(pick()) }
    }

    fun withItem(shown: MediaItem, use: (MediaItem) -> Unit) {
        val pick = picker(shown)
        viewModelScope.launch { pick().firstOrNull()?.let(use) }
    }

    /** Marks the selected items, or unmarks them if all of them are marked. */
    fun toggleFavorite() {
        val ids = selectionNow()
        val pick = picker(ids)
        val marked = favoriteIds.value
        viewModelScope.launch {
            val items = pick()
            val on = withContext(Dispatchers.Default) { !items.all { it.id in marked } }
            setFavorite(items, on)
            if (selection === ids) clearSelection()
        }
    }

    /** The message about what has been moved, shown by whichever screen is in front. */
    val snackbar = SnackbarHostState()

    private val hints = Hints(application)

    private val trasher = TrashHolder(
        scope = viewModelScope,
        // Android 11 has no media management access.
        canOffer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        offered = hints::mediaAccessOffered,
        setOffered = hints::setMediaAccessOffered,
        say = ::say,
        deselect = ::deselect,
        clearSelection = ::clearSelection,
        changed = {
            media.refresh()
            if (trashOpen.value) loadTrash()
        },
    )

    // Here, not at the top: the holder has to exist first.
    init {
        viewModelScope.launch { media.items.collect { trasher.onLibrary(it?.version) } }
    }

    /** The open offer of the media management access, see [TrashHolder.offer]. */
    val mediaOffer get() = trasher.offer

    fun deleteSelection(access: TrashAccess) {
        val list = media.items.value
        val had = selection
        val ids = selectionNow()
        // A selection that a new version has just taken away counts as read under no version.
        trasher.delete(picker(ids, list), list?.version.takeIf { ids === had }, access)
    }

    fun delete(shown: MediaItem, access: TrashAccess) {
        val list = media.items.value
        trasher.delete(picker(shown, list), list?.version, access)
    }

    /** Brings the selected items of the trash back. */
    fun restoreSelection(access: TrashAccess) {
        val read = trash.value
        val items = read?.grid?.timeline?.items.orEmpty()
        val had = selection
        val ids = selectionNow()
        val pick = suspend { withContext(Dispatchers.Default) { itemsWith(items, ids) } }
        // Counted before a new version can take the selection away, so that the tap gets an answer.
        trasher.restore(pick, had.size, read?.version, access)
    }

    /** Takes what has been moved out of the selection. The rest stays selected, also after an undo. */
    private suspend fun deselect(items: List<MediaItem>) = deselectMoved(items, { selection }, ::select)

    /** Shows [message] and returns whether the user asked to undo. */
    private suspend fun say(message: TrashMessage): Boolean {
        val resources = getApplication<Application>().resources
        fun text(plural: Int, count: Int) =
            if (count > 0) resources.getQuantityString(plural, count, count) else null
        val parts = listOfNotNull(
            text(R.plurals.trashed, if (message.restoring) 0 else message.done),
            text(if (message.restoring) R.plurals.not_restored else R.plurals.not_trashed, message.failed),
            text(R.plurals.unchecked, message.unchecked),
            if (message.stale) resources.getString(R.string.library_changed) else null,
        )
        val answer = snackbar.showSnackbar(
            parts.joinToString("\n"),
            actionLabel = if (message.undo) resources.getString(R.string.undo) else null,
            duration = SnackbarDuration.Long,
        )
        return answer == SnackbarResult.ActionPerformed
    }

    val trashOpen: StateFlow<Boolean> = saved.getStateFlow(TRASH, false)

    var trashPosition = GridPosition()
        private set

    // Null while it is being read.
    private val trashed = MutableStateFlow<TrashRead?>(null)
    private var reading: Job? = null

    val trash: StateFlow<TrashState?> =
        combine(trashed, columns, _calendar.map { it.zone }.distinctUntilChanged()) { read, columns, zone ->
            if (read == null || columns == 0) return@combine null
            val list = read.items.getOrNull() ?: return@combine TrashState(null, emptyMap())
            val now = System.currentTimeMillis() / 1000
            val timeline = buildTimeline(list.map { it.item }, columns, zone)
            TrashState(
                GridModel(Source.Trashed, timeline, columns, zone, complete = true),
                list.associate { it.item.id to daysLeft(it.expiresAtS, now) },
                read.version,
            )
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /** Called whenever the library changes while the trash is on screen. */
    val libraryChanges: Flow<Any?> = media.items

    fun openTrash() {
        clearSelection()
        reveal = null
        trashPosition = GridPosition()
        trashed.value = null
        saved[TRASH] = true
    }

    fun closeTrash() {
        clearSelection()
        reading?.cancel()
        saved[TRASH] = false
    }

    fun loadTrash() {
        reading?.cancel()
        reading = viewModelScope.launch {
            val before = media.version()
            val items = try {
                Result.success(media.loadTrash())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("GalleryViewModel", "Reading the trash failed", e)
                Result.failure(e)
            }
            // Only what held for the whole read counts for the list.
            trashed.value = TrashRead(items, before.takeIf { it == media.version() })
        }
    }

    // In the scope of the process: leaving right after the tap must not cancel the write.
    fun setFavorite(items: List<MediaItem>, on: Boolean) {
        favorites.launchSet(app.scope, items, on)
    }

    fun openFolder(folder: Source.InFolder) {
        if (folder != _folder.value) folderPosition = GridPosition()
        setFolder(folder)
    }

    fun closeFolder() {
        folderPosition = GridPosition()
        setFolder(null)
    }

    private fun setFolder(folder: Source.InFolder?) {
        clearSelection()
        reveal = null
        saved[VOLUME] = folder?.volume
        saved[PATH] = folder?.relativePath
        _folder.value = folder
    }

    /**
     * The name Android gives the card or drive with this volume, null for the internal storage.
     * Asks the system, so not for the main thread.
     */
    private fun cardName(volume: String): String? {
        val context = getApplication<Application>()
        val storage = context.getSystemService(StorageManager::class.java)
        val card = storage.storageVolumes.find { !it.isPrimary && it.mediaStoreVolumeName == volume }
        return card?.getDescription(context)
    }
}

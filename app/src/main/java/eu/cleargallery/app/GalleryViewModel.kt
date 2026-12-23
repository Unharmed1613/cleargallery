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
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.namesByVolume
import eu.cleargallery.app.core.timelineOrder
import eu.cleargallery.app.data.Hints
import eu.cleargallery.app.data.Thumbnails
import eu.cleargallery.app.data.TrashedItem
import eu.cleargallery.app.ui.GridPosition
import eu.cleargallery.app.ui.TrashRequests
import eu.cleargallery.app.ui.TrashResult
import eu.cleargallery.app.ui.VideoPlayback
import eu.cleargallery.app.ui.ViewerPosition
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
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

/** The trash as it was read. [grid] is null if it could not be read. */
class TrashState(val grid: GridModel?, val daysLeft: Map<Long, Int>)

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

    /** Takes what has been moved out of the selection. The rest stays selected, also after an undo. */
    private fun deselect(items: List<MediaItem>) {
        if (selection.isNotEmpty()) select(selection - items.mapTo(HashSet()) { it.id })
    }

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
     * The items with these numbers as they are now, newest first. For each action anew: an item held
     * from before a rename no longer finds its mark.
     */
    fun itemsNow(ids: Set<Long>): List<MediaItem> =
        media.items.value?.items.orEmpty().filter { it.id in ids }.sortedWith(timelineOrder)

    /** Marks the selected items, or unmarks them if all of them are marked. */
    fun toggleFavorite() {
        val items = itemsNow(selection)
        val marked = favoriteIds.value
        setFavorite(items, !items.all { it.id in marked })
        clearSelection()
    }

    private val hints = Hints(application)

    /** The message about what has been moved, shown by whichever screen is in front. */
    val snackbar = SnackbarHostState()
    private var message: Job? = null
    private var deleting: Job? = null

    /**
     * The open offer of the media management access: true to open Android's page, false to delete
     * right away, null to leave everything as it is.
     */
    var mediaOffer by mutableStateOf<CompletableDeferred<Boolean?>?>(null)
        private set

    /** Moves the items with these numbers to the trash. */
    fun delete(ids: Set<Long>, requests: TrashRequests) {
        if (deleting?.isActive == true) return
        val items = itemsNow(ids)
        if (items.isEmpty()) return
        deleting = viewModelScope.launch {
            if (!offerMediaAccess(requests)) return@launch
            val result = requests.setTrashed(items, true)
            if (result.done.isNotEmpty()) {
                deselect(result.done)
                media.refresh()
            }
            report(result, R.plurals.trashed, R.plurals.not_trashed) { restore(result.done, requests) }
        }
    }

    /** Brings [items] back from the trash. */
    fun restore(items: List<MediaItem>, requests: TrashRequests) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            val result = requests.setTrashed(items, false)
            if (result.done.isNotEmpty()) {
                deselect(result.done)
                media.refresh()
                if (trashOpen.value) loadTrash()
            }
            report(result, null, R.plurals.not_restored, undo = null)
        }
    }

    fun openMediaAccessSettings(requests: TrashRequests) {
        viewModelScope.launch { requests.openMediaAccessSettings() }
    }

    /** False if the user turned away, which leaves everything where it is. */
    private suspend fun offerMediaAccess(requests: TrashRequests): Boolean {
        val offered = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || requests.managesMedia()
        if (offered || hints.mediaAccessOffered()) return true
        hints.setMediaAccessOffered()
        val answer = CompletableDeferred<Boolean?>()
        mediaOffer = answer
        val allow = try {
            answer.await()
        } finally {
            mediaOffer = null
        }
        if (allow == true) requests.openMediaAccessSettings()
        return allow != null
    }

    /** Says what has happened, as far as Android has confirmed it. */
    private fun report(result: TrashResult, done: Int?, failed: Int, undo: (() -> Unit)?) {
        val resources = getApplication<Application>().resources
        fun text(plural: Int, count: Int) = resources.getQuantityString(plural, count, count)
        val moved = result.done.size
        val parts = listOfNotNull(
            done?.takeIf { moved > 0 }?.let { text(it, moved) },
            result.failed.takeIf { it > 0 }?.let { text(failed, it) },
        )
        if (parts.isEmpty()) return
        val action = undo?.takeIf { moved > 0 }
        // A newer message takes the place of the one before.
        message?.cancel()
        message = viewModelScope.launch {
            val answer = snackbar.showSnackbar(
                parts.joinToString("\n"),
                actionLabel = action?.let { resources.getString(R.string.undo) },
                duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) action?.invoke()
        }
    }

    val trashOpen: StateFlow<Boolean> = saved.getStateFlow(TRASH, false)

    var trashPosition = GridPosition()
        private set

    // Null while it is being read.
    private val trashed = MutableStateFlow<Result<List<TrashedItem>>?>(null)
    private var reading: Job? = null

    val trash: StateFlow<TrashState?> =
        combine(trashed, columns, _calendar.map { it.zone }.distinctUntilChanged()) { read, columns, zone ->
            if (read == null || columns == 0) return@combine null
            val list = read.getOrNull() ?: return@combine TrashState(null, emptyMap())
            val now = System.currentTimeMillis() / 1000
            val timeline = buildTimeline(list.map { it.item }, columns, zone)
            TrashState(
                GridModel(Source.Trashed, timeline, columns, zone, complete = true),
                list.associate { it.item.id to daysLeft(it.expiresAtS, now) },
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
            trashed.value = try {
                Result.success(media.loadTrash())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("GalleryViewModel", "Reading the trash failed", e)
                Result.failure(e)
            }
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

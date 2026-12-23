package eu.cleargallery.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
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
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.MoveLimit
import eu.cleargallery.app.core.Picked
import eu.cleargallery.app.core.Placement
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.buildTimeline
import eu.cleargallery.app.core.daysLeft
import eu.cleargallery.app.core.deselectMoved
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.itemsWith
import eu.cleargallery.app.core.key
import eu.cleargallery.app.core.moveLimit
import eu.cleargallery.app.core.namesByVolume
import eu.cleargallery.app.core.newAlbum
import eu.cleargallery.app.core.targets
import eu.cleargallery.app.core.timelineOrder
import eu.cleargallery.app.data.Hints
import eu.cleargallery.app.data.MediaList
import eu.cleargallery.app.data.Thumbnails
import eu.cleargallery.app.data.TrashedItem
import eu.cleargallery.app.ui.ChangeAccess
import eu.cleargallery.app.ui.GridPosition
import eu.cleargallery.app.ui.TrashAccess
import eu.cleargallery.app.ui.VideoPlayback
import eu.cleargallery.app.ui.ViewerPosition
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
    /** MediaStore's version the items were read under. Their numbers mean nothing under another one. */
    val version: String?,
)

/** What a timeline is built from. */
private class Shown(val source: Source, val items: List<MediaItem>, val complete: Boolean, val version: String?)

/**
 * The folders with the card names of their volumes, see [namesByVolume]. Not a data class: the flow
 * compares on the main thread.
 */
class FolderList(
    val folders: List<Folder>,
    val cardNames: Map<String, String?>,
    val complete: Boolean,
    val version: String?,
)

/**
 * What the album sheet offers for [items]: the [targets] they can go to, or the [limit] that keeps
 * them from being moved. Not a data class, as [FolderList].
 */
class AlbumChoice(val items: List<MediaItem>, private val list: FolderList) {
    val limit: MoveLimit? = moveLimit(items)
    val targets: List<Folder> = targets(list.folders, items, Placement.MOVE)
    val cardNames: Map<String, String?> get() = list.cardNames

    /** The folder for the album [name], see [newAlbum]. */
    fun folderFor(name: String): FolderKey = newAlbum(name, items, list.folders)
}

/** The trash as read, and MediaStore's version it was read under, null if unknown. */
private class TrashRead(val items: Result<List<TrashedItem>>, val version: String?)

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

    /** What has been read, for a view that does not follow a grid. Compared off the main thread. */
    val library: Flow<MediaList> = media.items.filterNotNull().flowOn(Dispatchers.Default)

    /** Whether the last read of the library failed. */
    val failed: StateFlow<Boolean> = media.failed

    fun readAgain() = media.refresh()

    /** The picture whose tile the grid shall bring into view. */
    var reveal by mutableStateOf<MediaItem?>(null)
        private set

    val timeline: StateFlow<GridModel?> = models(media.items.map { list ->
        list?.let { Shown(Source.All, it.items, it.complete, it.version) }
    })

    val folders: StateFlow<FolderList?> = media.items
        .map { list ->
            list?.let {
                val folders = foldersOf(it.items)
                FolderList(folders, namesByVolume(folders, ::cardName), it.complete, it.version)
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    val folderTimeline: StateFlow<GridModel?> = models(combine(folders, _folder) { list, open ->
        if (list == null || open == null) return@combine null
        val items = list.folders.find { it.volume == open.volume && it.relativePath == open.relativePath }?.items
        Shown(open, items.orEmpty(), list.complete, list.version)
    })

    // The marks and the list they belong to, so that the area never mixes two reads.
    private val marked = favorites.marked.shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    /** The numbers of the marked items, for the hearts on the tiles. */
    val favoriteIds: StateFlow<Set<Long>> = marked
        .map { it.ids }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    val favoriteTimeline: StateFlow<GridModel?> = models(
        marked
            .map {
                val items = it.list.items.filter { item -> item.id in it.ids }
                Shown(Source.Favorites, items, it.list.complete, it.list.version)
            }
            .flowOn(Dispatchers.Default),
    )

    private fun models(input: Flow<Shown?>): StateFlow<GridModel?> =
        combine(input, columns, _calendar.map { it.zone }.distinctUntilChanged()) { shown, columns, zone ->
            if (shown == null || columns == 0) return@combine null
            val timeline = buildTimeline(shown.items, columns, zone)
            GridModel(shown.source, timeline, columns, zone, shown.complete, shown.version)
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
        restoreViewer(grid, page)
        viewing(item)
    }

    fun restoreViewer(grid: GridModel, page: Int) {
        viewer = ViewerPosition(grid.timeline.items, page, grid.version, grid.complete)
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

    private var picked by mutableStateOf(Picked.NONE, referentialEqualityPolicy())

    /** The numbers of the selected items. Empty while nothing is being selected. */
    val selection: Set<Long> get() = picked.ids

    /** The selection as a grid of this library version may show and change it. */
    fun selectionFor(version: String?): Set<Long> = picked.idsFor(version)

    /** [ids] were picked in a grid of the library version [version]. */
    fun select(ids: Set<Long>, version: String?) {
        picked = Picked(ids, version)
    }

    fun clearSelection() {
        picked = Picked.NONE
    }

    /** Drops a selection that was made under another version than the grid now on screen. */
    fun keepSelection(version: String?) {
        if (selection.isNotEmpty() && picked.version != version) clearSelection()
    }

    /** The timeline of the area on screen, null if there is none. */
    fun shownGrid(): GridModel? = when (tab.value) {
        Tab.TIMELINE -> timeline.value
        Tab.FOLDERS -> folderTimeline.value?.takeIf { it.source == _folder.value }
        Tab.FAVORITES -> favoriteTimeline.value
    }

    fun selectAll(grid: GridModel?) {
        if (grid == null) return
        val before = picked
        viewModelScope.launch {
            val all = withContext(Dispatchers.Default) {
                grid.timeline.items.mapTo(HashSet(grid.timeline.items.size * 2)) { it.id }
            }
            // Not if the user has gone on meanwhile.
            if (picked === before) select(all, grid.version)
        }
    }

    /**
     * What returns the items with these numbers as they are at this moment, newest first, and nothing
     * if the list has another version than the numbers. For each action anew: an item held from before
     * a rename no longer finds its mark.
     */
    private fun picker(ids: Set<Long>, version: String?): suspend () -> List<MediaItem> {
        val list = media.items.value?.takeIf { it.version == version }
        return { withContext(Dispatchers.Default) { itemsWith(list?.items.orEmpty(), ids) } }
    }

    /** What returns [shown], read under [version], as it is now. */
    private fun picker(shown: MediaItem, version: String?): suspend () -> List<MediaItem> {
        val pick = picker(setOf(shown.id), version)
        return { pick().filter { it.key == shown.key } }
    }

    private suspend fun liveVersion(): String? = withContext(Dispatchers.IO) { media.version() }

    fun withSelection(use: (List<MediaItem>) -> Unit) {
        val picked = picked
        val pick = picker(picked.ids, picked.version)
        trasher.withCurrent(picked.version, ::liveVersion) { use(pick()) }
    }

    fun withItem(shown: MediaItem, version: String?, use: (MediaItem) -> Unit) {
        val pick = picker(shown, version)
        trasher.withCurrent(version, ::liveVersion) {
            pick().firstOrNull()?.let(use) ?: trasher.libraryChanged()
        }
    }

    /** Marks or unmarks the item the single view shows. */
    fun setFavorite(shown: MediaItem, version: String?, on: Boolean) {
        if (media.items.value?.version != version) return trasher.libraryChanged()
        setFavorite(listOf(shown), on)
    }

    /** Marks the selected items, or unmarks them if all of them are marked. */
    fun toggleFavorite() {
        val picked = picked
        if (media.items.value?.version != picked.version) return trasher.libraryChanged()
        val pick = picker(picked.ids, picked.version)
        val marked = favoriteIds.value
        viewModelScope.launch {
            val items = pick()
            val on = withContext(Dispatchers.Default) { !items.all { it.id in marked } }
            setFavorite(items, on)
            if (this@GalleryViewModel.picked === picked) clearSelection()
        }
    }

    /** The message about what has been moved, shown by whichever screen is in front. */
    val snackbar = SnackbarHostState()

    private val hints = Hints(application)

    private val messenger = Messenger(viewModelScope, ::say)

    private val gate = MediaAccessGate(
        // Android 11 has no media management access.
        canOffer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        offered = hints::mediaAccessOffered,
        setOffered = hints::setMediaAccessOffered,
    )

    private val trasher = TrashHolder(
        scope = viewModelScope,
        messenger = messenger,
        gate = gate,
        deselect = ::deselect,
        clearSelection = {
            clearSelection()
            closeAlbums()
        },
        removed = { items, version ->
            viewer?.onDeleted(items)
            media.remove(items, version)
        },
        changed = {
            media.refresh()
            if (trashOpen.value) loadTrash()
        },
    )

    private val changer = ChangeHolder(
        scope = viewModelScope,
        messenger = messenger,
        gate = gate,
        deselect = ::deselect,
        changed = media::refresh,
    )

    /** How far a running change is, see [ChangeHolder.progress]. */
    val progress: StateFlow<Progress?> get() = changer.progress

    fun cancelChange() = changer.cancel()

    /** The items the open album sheet is about. Here, so that the sheet outlives turning the phone. */
    private val choosing = MutableStateFlow<Picked?>(null)

    /** What the album sheet shows, null while it is closed. The folders are only looked at while it is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val albumChoice: StateFlow<AlbumChoice?> = choosing
        .flatMapLatest { chosen ->
            if (chosen == null) return@flatMapLatest flowOf(null)
            folders.map { list ->
                val ids = chosen.idsFor(list?.version)
                val items = list?.folders.orEmpty().flatMap { folder -> folder.items.filter { it.id in ids } }
                if (list == null || items.isEmpty()) null else AlbumChoice(items, list)
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /** Opens the album sheet for the selected items. */
    fun chooseAlbum() = chooseAlbum(picked)

    /** Opens the album sheet for the item the single view shows. */
    fun chooseAlbum(shown: MediaItem, version: String?) {
        if (viewer?.isTooSoonToDelete() == true) return
        chooseAlbum(Picked(setOf(shown.id), version))
    }

    private fun chooseAlbum(chosen: Picked) {
        if (media.items.value?.version != chosen.version) return trasher.libraryChanged()
        choosing.value = chosen
    }

    fun closeAlbums() {
        choosing.value = null
    }

    /** Moves the items of the album sheet to the folder [to] and closes the sheet. */
    fun moveTo(to: FolderKey, access: ChangeAccess) {
        val chosen = choosing.value ?: return
        closeAlbums()
        move(chosen, to, access)
    }

    /** Moves the items of the album sheet to the album [name], which need not exist yet. */
    fun moveToNewAlbum(name: String, access: ChangeAccess) {
        val chosen = choosing.value ?: return
        val choice = albumChoice.value ?: return
        closeAlbums()
        viewModelScope.launch {
            move(chosen, withContext(Dispatchers.Default) { choice.folderFor(name) }, access)
        }
    }

    private fun move(chosen: Picked, to: FolderKey, access: ChangeAccess) =
        changer.move(picker(chosen.ids, chosen.version), to, chosen.version, access)

    // Here, not at the top: the holder has to exist first.
    init {
        viewModelScope.launch { media.items.collect { trasher.onLibrary(it?.version) } }
    }

    /** The open offer of the media management access, see [MediaAccessGate.offer]. */
    val mediaOffer get() = gate.offer

    fun deleteSelection(access: TrashAccess) {
        val picked = picked
        trasher.delete(picker(picked.ids, picked.version), picked.version, access)
    }

    /** Moves the item the single view shows to the trash. */
    fun delete(shown: MediaItem, version: String?, access: TrashAccess) {
        if (viewer?.isTooSoonToDelete() == true) return
        trasher.delete(picker(shown, version), version, access)
    }

    /** Brings the selected items of the trash back. */
    fun restoreSelection(access: TrashAccess) {
        val picked = picked
        val items = trash.value?.grid?.takeIf { it.version == picked.version }?.timeline?.items.orEmpty()
        val pick = suspend { withContext(Dispatchers.Default) { itemsWith(items, picked.ids) } }
        trasher.restore(pick, picked.ids.size, picked.version, access)
    }

    /** Takes what has been moved out of the selection. The rest stays selected, also after an undo. */
    private suspend fun deselect(items: List<MediaItem>) =
        deselectMoved(items, { selection }, { select(it, picked.version) })

    /** Shows [message] and returns whether the user asked to undo. */
    private suspend fun say(message: Message): Boolean {
        val resources = getApplication<Application>().resources
        val answer = snackbar.showSnackbar(
            when (message) {
                is TrashMessage -> textOf(message, resources)
                is ChangeMessage -> textOf(message, resources)
            },
            actionLabel = if (message.undo) resources.getString(R.string.undo) else null,
            duration = SnackbarDuration.Long,
        )
        return answer == SnackbarResult.ActionPerformed
    }

    private fun textOf(message: TrashMessage, resources: Resources): String {
        fun text(plural: Int, count: Int) =
            if (count > 0) resources.getQuantityString(plural, count, count) else null
        val parts = listOfNotNull(
            text(R.plurals.trashed, if (message.restoring) 0 else message.done),
            text(if (message.restoring) R.plurals.not_restored else R.plurals.not_trashed, message.failed),
            text(R.plurals.unchecked, message.unchecked),
            if (message.stale) resources.getString(R.string.library_changed) else null,
        )
        return parts.joinToString("\n")
    }

    private fun textOf(message: ChangeMessage, resources: Resources): String {
        fun text(plural: Int, count: Int) =
            if (count > 0) resources.getQuantityString(plural, count, count, message.album) else null
        val changed = when (message.kind) {
            ChangeKind.MOVED -> listOf(text(R.plurals.moved, message.done), text(R.plurals.not_moved, message.failed))
            ChangeKind.MOVED_BACK -> listOf(text(R.plurals.not_moved_back, message.failed))
            // Nothing copies or renames yet.
            ChangeKind.COPIED, ChangeKind.RENAMED -> emptyList()
        }
        val stale = if (message.stale) resources.getString(R.string.library_changed) else null
        return (changed + stale).filterNotNull().joinToString("\n")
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
                GridModel(Source.Trashed, timeline, columns, zone, complete = true, read.version),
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
            val before = liveVersion()
            val items = try {
                Result.success(media.loadTrash())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("GalleryViewModel", "Reading the trash failed", e)
                Result.failure(e)
            }
            // Only what held for the whole read counts for the list.
            trashed.value = TrashRead(items, before.takeIf { it == liveVersion() })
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

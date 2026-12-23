package eu.cleargallery.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.storage.StorageManager
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.cleargallery.app.core.Folder
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Timeline
import eu.cleargallery.app.core.buildTimeline
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.namesByVolume
import eu.cleargallery.app.data.Thumbnails
import eu.cleargallery.app.ui.GridPosition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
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

/** Which items a grid shows. */
sealed interface Source {
    data object All : Source
    data class InFolder(val volume: String, val relativePath: String) : Source
    data object Favorites : Source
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

/** What decides which day a date belongs to and what that day is called. */
data class Calendar(val today: LocalDate, val zone: ZoneId)

private const val TAB = "tab"
private const val VOLUME = "folderVolume"
private const val PATH = "folderPath"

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
        getApplication<Application>().unregisterReceiver(dayChange)
    }

    fun refreshCalendar() {
        _calendar.value = now()
    }

    fun setColumns(count: Int) {
        columns.value = count
    }

    fun selectTab(tab: Tab) {
        saved[TAB] = tab.name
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

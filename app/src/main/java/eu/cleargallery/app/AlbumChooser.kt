package eu.cleargallery.app

import eu.cleargallery.app.core.Folder
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.MoveLimit
import eu.cleargallery.app.core.Picked
import eu.cleargallery.app.core.Placement
import eu.cleargallery.app.core.moveLimit
import eu.cleargallery.app.core.newAlbum
import eu.cleargallery.app.core.targets
import eu.cleargallery.app.ui.ChangeAccess
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/**
 * The album sheet: which items it is about and where they can go. All of it runs on the thread of
 * [scope], the main thread. Held by the ViewModel, so that the sheet outlives turning the phone.
 *
 * [version] is the library version on screen, [libraryChanged] says that a tap could not be followed
 * because of another one, and [move] moves the chosen items. [worker] is for what takes too long for
 * the main thread.
 */
class AlbumChooser(
    private val scope: CoroutineScope,
    folders: Flow<FolderList?>,
    private val version: () -> String?,
    private val libraryChanged: () -> Unit,
    private val move: (Picked, FolderKey, ChangeAccess) -> Unit,
    private val worker: CoroutineContext = Dispatchers.Default,
) {
    /** The items the open sheet is about. */
    private val choosing = MutableStateFlow<Picked?>(null)

    /** What the sheet shows, null while it is closed. The folders are only looked at while it is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val choice: StateFlow<AlbumChoice?> = choosing
        .flatMapLatest { chosen ->
            if (chosen == null) return@flatMapLatest flowOf(null)
            folders.map { list ->
                val ids = chosen.idsFor(list?.version)
                val items = list?.folders.orEmpty().flatMap { folder -> folder.items.filter { it.id in ids } }
                if (list == null || items.isEmpty()) null else AlbumChoice(items, list)
            }
        }
        .flowOn(worker)
        .stateIn(scope, SharingStarted.Lazily, null)

    /** Opens the sheet for [chosen]. */
    fun choose(chosen: Picked) {
        if (version() != chosen.version) return libraryChanged()
        choosing.value = chosen
    }

    fun close() {
        choosing.value = null
    }

    /** Moves the chosen items to the folder [to] and closes the sheet. */
    fun moveTo(to: FolderKey, access: ChangeAccess) {
        val chosen = choosing.value ?: return
        close()
        move(chosen, to, access)
    }

    /** Moves the chosen items to the album [name], which need not exist yet, and closes the sheet. */
    fun moveToNewAlbum(name: String, access: ChangeAccess) {
        val chosen = choosing.value ?: return
        val choice = choice.value ?: return
        close()
        scope.launch { move(chosen, withContext(worker) { choice.folderFor(name) }, access) }
    }
}

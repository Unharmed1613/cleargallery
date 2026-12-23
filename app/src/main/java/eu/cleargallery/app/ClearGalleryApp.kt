package eu.cleargallery.app

import android.app.Application
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.data.Favorites
import eu.cleargallery.app.data.FavoritesDb
import eu.cleargallery.app.data.MediaRepository
import eu.cleargallery.app.data.Settings
import eu.cleargallery.app.data.settingsStore
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.mediaAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Holds the objects that live as long as the process. */
class ClearGalleryApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings by lazy { Settings(settingsStore) }

    /** The folders left out of the timeline, null until they have been read. */
    val hidden: StateFlow<Set<FolderKey>?> by lazy {
        settings.hidden.stateIn(scope, SharingStarted.Eagerly, null)
    }

    override fun onCreate() {
        super.onCreate()
        // Read from the start, beside the library: the timeline waits for it.
        hidden
    }

    val media by lazy {
        // With partial access the user can change the selection while the access stays partial.
        MediaRepository(
            this,
            scope,
            mayRead = { mediaAccess(this) != Access.NONE },
            fullAccess = { mediaAccess(this) == Access.FULL },
            grant = { mediaAccess(this).takeUnless { it == Access.PARTIAL } },
        )
    }

    val favorites by lazy {
        Favorites(FavoritesDb.get(this), media.items).also { scope.launch { it.keepMatched() } }
    }
}

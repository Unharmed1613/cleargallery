package eu.cleargallery.app

import android.app.Application
import androidx.media3.common.util.UnstableApi
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.data.ChosenPerRow
import eu.cleargallery.app.data.Favorites
import eu.cleargallery.app.data.FavoritesDb
import eu.cleargallery.app.data.MediaRepository
import eu.cleargallery.app.data.Settings
import eu.cleargallery.app.data.ShareWriter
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
import androidx.media3.common.util.Log as PlayerLog

/** Holds the objects that live as long as the process. */
class ClearGalleryApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings by lazy { Settings(settingsStore, scope) }

    /** The folders left out of the timeline, null until they have been read. */
    val hidden: StateFlow<Set<FolderKey>?> by lazy {
        settings.hidden.stateIn(scope, SharingStarted.Eagerly, null)
    }

    /** The size of the tiles, the same in every area. */
    val perRow by lazy { ChosenPerRow(settings, scope) }

    // media3 still calls the switch for its log unstable.
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // The player would log errors with the address of the file, which can be one of another app.
        // VideoPlayback logs the kind of error itself.
        PlayerLog.setLogLevel(PlayerLog.LOG_LEVEL_OFF)
        // Read from the start, beside the library: the timeline waits for both.
        hidden
        perRow
        // Copies made for sharing go after a day.
        scope.launch(Dispatchers.IO) { shareWriter.tidy() }
    }

    val shareWriter by lazy { ShareWriter(this) }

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

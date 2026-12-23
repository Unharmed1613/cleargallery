package eu.cleargallery.app

import android.app.Application
import eu.cleargallery.app.data.Favorites
import eu.cleargallery.app.data.FavoritesDb
import eu.cleargallery.app.data.MediaRepository
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.mediaAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Holds the objects that live as long as the process. */
class ClearGalleryApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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

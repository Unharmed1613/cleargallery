package eu.cleargallery.app

import android.app.Application
import eu.cleargallery.app.data.MediaRepository
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.mediaAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds the objects that live as long as the process. */
class ClearGalleryApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val media by lazy {
        // With partial access the user can change the selection while the access stays partial.
        MediaRepository(this, scope) { mediaAccess(this).takeUnless { it == Access.PARTIAL } }
    }
}

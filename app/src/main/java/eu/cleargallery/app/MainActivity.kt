package eu.cleargallery.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.AccessScreen
import eu.cleargallery.app.ui.AlbumSheet
import eu.cleargallery.app.ui.ChangeRequests
import eu.cleargallery.app.ui.HomeScreen
import eu.cleargallery.app.ui.MediaAccessOffer
import eu.cleargallery.app.ui.ProgressDialog
import eu.cleargallery.app.ui.ShareHandover
import eu.cleargallery.app.ui.ShareQuestion
import eu.cleargallery.app.ui.ShareSheet
import eu.cleargallery.app.ui.TrashRequests
import eu.cleargallery.app.ui.ViewerScreen
import eu.cleargallery.app.ui.mediaAccess
import eu.cleargallery.app.ui.theme.ClearGalleryTheme

class MainActivity : ComponentActivity() {
    private var access by mutableStateOf(Access.NONE)
    private val gallery: GalleryViewModel by viewModels()
    private lateinit var trash: TrashRequests
    private lateinit var changes: ChangeRequests

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        access = mediaAccess(this)
        trash = TrashRequests(this)
        changes = ChangeRequests(this, trash)
        setContent {
            ClearGalleryTheme {
                if (access == Access.NONE) {
                    AccessScreen()
                } else {
                    val viewed by gallery.viewedId.collectAsStateWithLifecycle()
                    if (viewed == null) HomeScreen(gallery, access, trash) else ViewerScreen(gallery, trash, changes)
                    AlbumSheet(gallery, changes)
                    ShareSheet(gallery)
                    RunningWork(gallery)
                    ShareQuestion(gallery)
                    ShareHandover(gallery)
                    MediaAccessOffer(gallery)
                }
            }
        }
    }

    // The permission can change in the settings or in Android's dialog while the app is in the background.
    override fun onResume() {
        super.onResume()
        access = mediaAccess(this)
        // The day or the time zone can have changed while the app was away.
        gallery.refreshCalendar()
        if (access != Access.NONE) (application as ClearGalleryApp).media.refresh()
    }
}

/** How far a change of the library and the preparing of a share are. */
@Composable
private fun RunningWork(gallery: GalleryViewModel) {
    val change by gallery.progress.collectAsStateWithLifecycle()
    change?.let { ProgressDialog(it.done, it.total, it.startedAt, title = null, onCancel = gallery::cancelChange) }
    val share by gallery.shares.progress.collectAsStateWithLifecycle()
    share?.let {
        ProgressDialog(it.done, it.total, it.startedAt, R.string.share_preparing, onCancel = gallery.shares::cancel)
    }
}

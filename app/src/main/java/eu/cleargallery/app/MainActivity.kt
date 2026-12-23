package eu.cleargallery.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.AccessScreen
import eu.cleargallery.app.ui.HomeScreen
import eu.cleargallery.app.ui.mediaAccess
import eu.cleargallery.app.ui.theme.ClearGalleryTheme

class MainActivity : ComponentActivity() {
    private var access by mutableStateOf(Access.NONE)
    private val gallery: GalleryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        access = mediaAccess(this)
        setContent {
            ClearGalleryTheme {
                if (access == Access.NONE) {
                    AccessScreen()
                } else {
                    // The single view that a tile opens follows with its own task.
                    HomeScreen(gallery, access, onOpen = {})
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

package eu.cleargallery.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.AccessScreen
import eu.cleargallery.app.ui.mediaAccess
import eu.cleargallery.app.ui.theme.ClearGalleryTheme
import eu.cleargallery.app.ui.theme.LocalClearColors

class MainActivity : ComponentActivity() {
    private var access by mutableStateOf(Access.NONE)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        access = mediaAccess(this)
        setContent {
            ClearGalleryTheme {
                if (access == Access.NONE) {
                    AccessScreen()
                } else {
                    Box(Modifier.fillMaxSize().background(LocalClearColors.current.page))
                }
            }
        }
    }

    // The permission can change in the settings or in Android's dialog while the app is in the background.
    override fun onResume() {
        super.onResume()
        access = mediaAccess(this)
        if (access != Access.NONE) (application as ClearGalleryApp).media.refresh()
    }
}

package eu.cleargallery.app

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Picked

/** Opens the share sheet or the album sheet, never both: the one that opens closes the other. */
class Sheets(private val shares: ShareHolder, private val albums: AlbumChooser) {
    /** See [ShareHolder.open]. */
    fun share(items: List<MediaItem>, version: String?) {
        shares.open(items, version)
        // Not while another share is being prepared, when none opens.
        if (shares.choice.value != null) albums.close()
    }

    /** See [AlbumChooser.choose]. */
    fun album(chosen: Picked) {
        shares.close()
        albums.choose(chosen)
    }
}

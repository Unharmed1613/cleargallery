package eu.cleargallery.app.ui

import android.net.Uri
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.uri
import java.nio.ByteBuffer

/** What a page of the single view shows: an item of the library, or a file another app hands over. */
class PageMedia(
    val id: Long,
    val uri: Uri,
    val modifiedAt: Long,
    val item: MediaItem?,
    /** A photo of another app is read once, before it is shown. Null for its videos and in the library. */
    val bytes: ByteBuffer? = null,
)

fun MediaItem.page(): PageMedia = PageMedia(id, uri(), modifiedAt, this)

/** Whether [mimeType] stands for a photo or a video, null if for neither. Other apps write it in any case. */
fun kindOf(mimeType: String?): Kind? {
    val type = mimeType?.trim() ?: return null
    return when {
        type.startsWith("image/", ignoreCase = true) -> Kind.PHOTO
        type.startsWith("video/", ignoreCase = true) -> Kind.VIDEO
        else -> null
    }
}

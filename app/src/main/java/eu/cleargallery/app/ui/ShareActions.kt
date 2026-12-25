package eu.cleargallery.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.Shared
import eu.cleargallery.app.data.uri

private const val TAG = "ShareActions"

/** More cannot be handed over to another app reliably. */
private const val SHARE_LIMIT = 500

internal fun shareType(kinds: List<Kind>): String = when {
    kinds.all { it == Kind.PHOTO } -> "image/*"
    kinds.all { it == Kind.VIDEO } -> "video/*"
    else -> "*/*"
}

/**
 * The type of a copy of this app, by the extension [sharedName] has given it, null if it is none of
 * those. Asking the FileProvider would reach the file system, on the main thread.
 */
internal fun typeOfName(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "avif" -> "image/avif"
    "mp4", "m4v" -> "video/mp4"
    "mov" -> "video/quicktime"
    "3gp" -> "video/3gpp"
    "3g2" -> "video/3gpp2"
    else -> null
}

/** The type of the intent: the one all files have, else one that covers the [kinds]. */
internal fun commonType(kinds: List<Kind>, types: List<String?>): String =
    types.distinct().singleOrNull() ?: shareType(kinds)

/** Hands [items], at most 500, to the app the user picks, which may read them and nothing else. */
fun shareIntent(items: List<Shared>): Intent {
    require(items.size in 1..SHARE_LIMIT) { "Cannot share ${items.size} items" }
    val uris = ArrayList<Uri>(items.map { it.uri.toUri() })
    val types = items.zip(uris) { shared, uri ->
        // An item of the library goes out as it is, a copy can be of another type than its item.
        if (uri.authority == MediaStore.AUTHORITY) {
            shared.item.mimeType.ifEmpty { null }
        } else {
            typeOfName(uri.lastPathSegment.orEmpty())
        }
    }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    intent.type = commonType(items.map { it.item.kind }, types)
    // The right to read is granted for what the clip data names, copies and items of the library alike.
    intent.clipData = ClipData.newRawUri(null, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/** Offers a photo to the apps that can use it as wallpaper, contact picture and the like. */
fun useAsIntent(item: MediaItem): Intent {
    require(item.kind == Kind.PHOTO)
    return Intent(Intent.ACTION_ATTACH_DATA)
        .addCategory(Intent.CATEGORY_DEFAULT)
        .setDataAndType(item.uri(), item.mimeType)
        .putExtra("mimeType", item.mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/** Says so if [count] items are too many to share, before they are even collected. */
internal fun Context.tooManyToShare(count: Int): Boolean {
    if (count <= SHARE_LIMIT) return false
    val hint = resources.getQuantityString(R.plurals.share_limit, SHARE_LIMIT, SHARE_LIMIT)
    Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
    return true
}

/** Opens Android's share sheet and tells whether that worked. */
internal fun Context.openChooser(items: List<Shared>): Boolean = try {
    startActivity(Intent.createChooser(shareIntent(items), null))
    true
} catch (e: RuntimeException) {
    // Android wraps it in one of these if the intent is too large, too.
    Log.w(TAG, "Opening the share sheet failed: ${e.javaClass.simpleName}")
    false
}

internal fun Context.useAs(item: MediaItem) {
    startActivity(Intent.createChooser(useAsIntent(item), getString(R.string.use_as)))
}

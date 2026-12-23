package eu.cleargallery.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import eu.cleargallery.app.R
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.uri

/** More cannot be handed over to another app reliably. */
private const val SHARE_LIMIT = 500

internal fun shareType(kinds: List<Kind>): String = when {
    kinds.all { it == Kind.PHOTO } -> "image/*"
    kinds.all { it == Kind.VIDEO } -> "video/*"
    else -> "*/*"
}

/** Hands [items], at most 500, to the app the user picks, which may read them and nothing else. */
fun shareIntent(items: List<MediaItem>): Intent {
    require(items.size in 1..SHARE_LIMIT) { "Cannot share ${items.size} items" }
    val uris = ArrayList<Uri>(items.map { it.uri() })
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    intent.type = shareType(items.map { it.kind })
    // The right to read is granted for what the clip data names.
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

/**
 * Opens Android's share sheet, or says that these are too many. [count] is how many are meant, so
 * that too many are not even collected.
 */
internal fun Context.share(count: Int, collect: () -> List<MediaItem>) {
    if (count > SHARE_LIMIT) {
        Toast.makeText(this, resources.getQuantityString(R.plurals.share_limit, SHARE_LIMIT, SHARE_LIMIT), Toast.LENGTH_LONG).show()
        return
    }
    val items = collect()
    if (items.isEmpty()) return
    startActivity(Intent.createChooser(shareIntent(items), null))
}

internal fun Context.useAs(item: MediaItem) {
    startActivity(Intent.createChooser(useAsIntent(item), getString(R.string.use_as)))
}

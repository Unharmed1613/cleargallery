package eu.cleargallery.app.core

import eu.cleargallery.app.core.clean.Format

enum class ShareSize { ORIGINAL, SMALL }

data class ShareOptions(val clean: Boolean = true, val size: ShareSize = ShareSize.ORIGINAL)

/** The long side of a shrunk photo. */
const val SMALL_SIDE = 2048

/** The size to shrink to, null if the picture is small enough already. */
fun smallSize(width: Int, height: Int): Pair<Int, Int>? {
    val long = maxOf(width, height)
    if (long <= SMALL_SIDE) return null
    // Rounded, and a narrow strip keeps one pixel.
    fun scaled(side: Int) = ((side.toLong() * SMALL_SIDE + long / 2) / long).toInt().coerceAtLeast(1)
    return scaled(width) to scaled(height)
}

/**
 * What a shrunk photo takes at most. Counted as well for one that turns out to keep its size, which is
 * small already, animated, or nothing Android can decode.
 */
private const val SMALL_BYTES = 4L * 1024 * 1024

/** The room the copy of [item] may take. [size] gives the size of the original. */
fun spaceNeeded(item: MediaItem, options: ShareOptions, size: () -> Long): Long = when {
    // What goes out as it is takes none.
    staysAsIs(listOf(item), options) -> 0
    options.size == ShareSize.SMALL && item.kind == Kind.PHOTO -> minOf(size(), SMALL_BYTES)
    else -> size()
}

/** More bytes than this a file name cannot have. */
private const val NAME_BYTES = 255

/** The extensions a file of this format may keep. */
private val Format.extensions: List<String>
    get() = when (this) {
        Format.JPEG -> listOf("jpg", "jpeg")
        // An AVIF can have the general brand mif1 first and is then taken for HEIF.
        Format.HEIF -> listOf("heic", "heif", "avif")
        Format.MP4 -> listOf("mp4", "mov", "m4v", "3gp", "3g2")
        else -> listOf(extension)
    }

/**
 * [name] with the extension of [format], unless it has one of that format already. It is a plain file
 * name, whatever [name] is: it cannot lead out of its directory. One too long for a file is cut before
 * the extension.
 */
fun sharedName(name: String, format: Format): String {
    val plain = name.map { if (it == '/' || it == '\\' || it < ' ') '_' else it }.joinToString("")
        // Without "." and "..", and no hidden file.
        .trimStart('.')
        .ifEmpty { "file" }
    val extension = plain.substringAfterLast('.', "")
    val keeps = extension.lowercase() in format.extensions
    val suffix = ".${if (keeps) extension else format.extension}"
    return plain.substringBeforeLast('.').cutToBytes(NAME_BYTES - suffix.encodeToByteArray().size) + suffix
}

/** The beginning of this, of at most [most] bytes in UTF-8, with no code point cut in two. */
private fun String.cutToBytes(most: Int): String {
    var end = 0
    var bytes = 0
    while (end < length) {
        val point = codePointAt(end)
        bytes += when {
            point < 0x80 -> 1
            point < 0x800 -> 2
            point < 0x10000 -> 3
            else -> 4
        }
        if (bytes > most) break
        end += Character.charCount(point)
    }
    return substring(0, end)
}

/** Whether [options] leave every one of [items] as it is, so that no copy is needed. */
fun staysAsIs(items: List<MediaItem>, options: ShareOptions): Boolean =
    !options.clean && (options.size == ShareSize.ORIGINAL || items.none { it.kind == Kind.PHOTO })

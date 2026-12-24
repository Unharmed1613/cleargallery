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

/** The extensions a file of this format may keep. */
private val Format.extensions: List<String>
    get() = when (this) {
        Format.JPEG -> listOf("jpg", "jpeg")
        Format.HEIF -> listOf("heic", "heif")
        Format.MP4 -> listOf("mp4", "mov", "m4v", "3gp", "3g2")
        else -> listOf(extension)
    }

/**
 * [name] with the extension of [format], unless it has one of that format already. It is a plain file
 * name, whatever [name] is: it cannot lead out of its directory.
 */
fun sharedName(name: String, format: Format): String {
    val plain = name.map { if (it == '/' || it == '\\' || it < ' ') '_' else it }.joinToString("")
        // Without "." and "..", and no hidden file.
        .trimStart('.')
        .ifEmpty { "file" }
    if (plain.substringAfterLast('.', "").lowercase() in format.extensions) return plain
    return "${plain.substringBeforeLast('.')}.${format.extension}"
}

/** Whether [options] leave every one of [items] as it is, so that no copy is needed. */
fun staysAsIs(items: List<MediaItem>, options: ShareOptions): Boolean =
    !options.clean && (options.size == ShareSize.ORIGINAL || items.none { it.kind == Kind.PHOTO })

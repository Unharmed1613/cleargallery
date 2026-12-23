package eu.cleargallery.app.core

/** What MediaStore has under a number now. */
data class StoredFile(val id: Long, val volume: String, val relativePath: String, val name: String, val size: Long)

/** What Android puts in front of a file's name in the trash: ".trashed-", ten digits and "-". */
private const val TRASH_PREFIX_BYTES = 20

/** Android cuts the middle out of a file name that would be longer. */
private const val NAME_BYTES = 255

/**
 * Whether the number of this item still stands for the same file. A number alone does not: Android
 * can hand it out again. Holds for items in the trash too, where Android keeps volume, folder, name
 * and size, except that a very long name loses its middle.
 */
fun MediaItem.isStoredAs(file: StoredFile): Boolean =
    id == file.id && volume == file.volume && relativePath == file.relativePath && size == file.size &&
        (name == file.name || isShortened(name, file.name))

/** Whether two readings of one number are of the same file. */
fun MediaItem.isSameFile(other: MediaItem): Boolean =
    volume == other.volume && relativePath == other.relativePath && name == other.name && size == other.size

private fun isShortened(name: String, stored: String): Boolean {
    if (name.encodeToByteArray().size <= NAME_BYTES - TRASH_PREFIX_BYTES) return false
    val head = stored.substringBefore("...", "")
    val tail = stored.substringAfterLast("...", "")
    return head.isNotEmpty() && tail.isNotEmpty() && name.startsWith(head) && name.endsWith(tail)
}

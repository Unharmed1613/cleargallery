package eu.cleargallery.app.core

/** A directory that holds at least one item. */
data class Folder(val volume: String, val relativePath: String, val items: List<MediaItem>)

/** The folders of [items], the one with the newest item first, each in timeline order. */
fun foldersOf(items: List<MediaItem>): List<Folder> = items
    .sortedWith(timelineOrder)
    // Keeps the order of first appearance.
    .groupBy { it.volume to it.relativePath }
    .map { (key, inFolder) -> Folder(key.first, key.second, inFolder) }

/** The last part of the path, null for the top of a volume. */
fun folderName(relativePath: String): String? =
    relativePath.trimEnd('/').substringAfterLast('/').ifEmpty { null }

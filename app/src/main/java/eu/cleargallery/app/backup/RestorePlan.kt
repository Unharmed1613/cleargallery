package eu.cleargallery.app.backup

import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.UNRESOLVED
import eu.cleargallery.app.core.mayGoTo

private data class FileKey(val volume: String, val path: String, val size: Long)

private fun key(folder: FolderKey, name: String, size: Long) =
    FileKey(folder.volume, (folder.relativePath + name).lowercase(), size)

/** Where Android lets the app put a photo from a backup: its old folder, or one in Pictures with the same name. */
internal fun targetFolder(path: MediaPath, kind: Kind, volumes: Set<String>, primary: String): FolderKey {
    val volume = if (path.volume in volumes) path.volume else primary
    if (kind.mayGoTo(path.relativePath)) return FolderKey(volume, path.relativePath)
    val name = path.relativePath.trimEnd('/').substringAfterLast('/').ifEmpty { "cleargallery" }
    return FolderKey(volume, "Pictures/$name/")
}

/**
 * Decides what of a backup is still missing on the phone, and remembers where the rest is now, so that
 * the favorites find their photos again even in another folder.
 */
internal class RestorePlan(items: List<MediaItem>, private val volumes: Set<String>, private val primary: String) {
    private val present = items.mapTo(HashSet()) { key(FolderKey(it.volume, it.relativePath), it.name, it.size) }
    private val moved = HashMap<FileKey, Favorite>()

    /** The folder the photo is to go to, null if it is there already. */
    fun folderFor(entry: MediaEntry, kind: Kind): FolderKey? {
        val old = FolderKey(entry.path.volume, entry.path.relativePath)
        if (key(old, entry.path.name, entry.size) in present) return null
        val target = targetFolder(entry.path, kind, volumes, primary)
        if (key(target, entry.path.name, entry.size) !in present) return target
        // From an earlier restore.
        restored(entry, target, entry.path.name)
        return null
    }

    /** The photo is now in [folder] as [name], to which Android may have added a number. */
    fun restored(entry: MediaEntry, folder: FolderKey, name: String) {
        present += key(folder, name, entry.size)
        val old = key(FolderKey(entry.path.volume, entry.path.relativePath), entry.path.name, entry.size)
        moved[old] = Favorite(UNRESOLVED, folder.volume, folder.relativePath, name, entry.size)
    }

    fun favorites(saved: List<Favorite>): List<Favorite> =
        saved.map { moved[key(FolderKey(it.volume, it.relativePath), it.name, it.size)] ?: it }
}

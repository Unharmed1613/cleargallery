package eu.cleargallery.app.core

/** A marked item as it is stored: MediaStore's number for it and what tells its file apart. */
data class Favorite(val id: Long, val volume: String, val relativePath: String, val name: String, val size: Long)

/** [keep] carries the current numbers, [missing] the favorites without an item. Nothing is dropped. */
data class Matched(val keep: List<Favorite>, val missing: List<Favorite>)

/**
 * The number of a favorite that was not found after MediaStore gave out new numbers. No item has it, so
 * only the file can bring the favorite back: its old number can by now belong to another picture.
 */
const val UNRESOLVED = -1L

private data class FileKey(val volume: String, val relativePath: String, val name: String, val size: Long)

private val Favorite.file get() = FileKey(volume, relativePath, name, size)

/**
 * Finds the item a favorite of [saved] stands for, null if it is not among [items]. While the numbers
 * are still valid it is the item with the number, otherwise the one with the same file.
 */
internal fun lookUp(saved: List<Favorite>, items: List<MediaItem>, idsStillValid: Boolean): (Favorite) -> MediaItem? {
    fun byId(favorite: Favorite) = idsStillValid && favorite.id != UNRESOLVED

    val ids = HashSet<Long>()
    val files = HashSet<FileKey>()
    for (favorite in saved) if (byId(favorite)) ids += favorite.id else files += favorite.file

    val withId = HashMap<Long, MediaItem>()
    val withFile = HashMap<FileKey, MediaItem>()
    for (item in items) {
        if (item.id in ids) withId[item.id] = item
        if (files.isEmpty()) continue
        val file = FileKey(item.volume, item.relativePath, item.name, item.size)
        if (file in files) withFile[file] = item
    }
    return { favorite ->
        if (byId(favorite)) withId[favorite.id]?.takeIf { it.volume == favorite.volume } else withFile[favorite.file]
    }
}

/**
 * Finds the favorites among [items], which must be the whole library. [idsStillValid] says whether
 * MediaStore still uses the numbers that were stored; if not, a missing favorite loses its number.
 *
 * A file can get a new number without that. So a number that is nowhere in the library gives way to the
 * same file. Favorites that turn out to be the same item become one.
 */
fun matchFavorites(saved: List<Favorite>, items: List<MediaItem>, idsStillValid: Boolean): Matched {
    val find = lookUp(saved, items, idsStillValid)
    // Only here: in a part of the library, a number that is not there proves nothing.
    val gone = if (idsStillValid) saved.filter { find(it) == null } else emptyList()
    val findFile = lookUp(gone, items, idsStillValid = false)
    val keep = LinkedHashMap<Long, Favorite>()
    val missing = ArrayList<Favorite>()
    for (favorite in saved) {
        val item = find(favorite) ?: if (idsStillValid) findFile(favorite) else null
        if (item != null) {
            keep[item.id] = Favorite(item.id, item.volume, item.relativePath, item.name, item.size)
        } else {
            missing += if (idsStillValid) favorite else favorite.copy(id = UNRESOLVED)
        }
    }
    return Matched(keep.values.toList(), missing)
}

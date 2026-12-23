package eu.cleargallery.app.core

/** Where a folder is, whether it holds items yet or not. */
data class FolderKey(val volume: String, val relativePath: String)

val Folder.key: FolderKey get() = FolderKey(volume, relativePath)

val MediaItem.folder: FolderKey get() = FolderKey(volume, relativePath)

/** Whether both are the same folder. Android tells paths apart without regard to case. */
infix fun FolderKey.isSameAs(other: FolderKey): Boolean =
    volume == other.volume && relativePath.equals(other.relativePath, ignoreCase = true)

/**
 * [items] without those in one of the [hidden] folders, not counting their subfolders: the same list if
 * nothing is hidden. Folders are told apart exactly, as [foldersOf] does.
 */
fun withoutHidden(items: List<MediaItem>, hidden: Set<FolderKey>): List<MediaItem> {
    if (hidden.isEmpty()) return items
    // Paths by volume, so that no key has to be built for each item.
    val paths = hidden.groupBy({ it.volume }, { it.relativePath }).mapValues { it.value.toHashSet() }
    return items.filterNot { paths[it.volume]?.contains(it.relativePath) == true }
}

/**
 * What an item is to become: a move has only a folder [to], a rename only a [name]. Null stays as it is
 * and is never written, because [item] can be older than the file. The file's content stays.
 */
data class Change(val item: MediaItem, val to: FolderKey? = null, val name: String? = null)

/**
 * Takes a move back. The only change with both: Android may have added a number to the name, if it was
 * taken in the other folder.
 */
fun Change.undone(): Change = Change(
    item = if (to == null) item else item.copy(volume = to.volume, relativePath = to.relativePath),
    to = item.folder,
    name = item.name,
)

/** Whether Android would take the item back to where it came from, which can be a folder like Download. */
val Change.canBeUndone: Boolean get() = item.kind.mayGoTo(item.relativePath)

private val PHOTO_TOPS = listOf("DCIM", "Pictures")
private val VIDEO_TOPS = PHOTO_TOPS + "Movies"

/** Whether Android lets an app put an item of this kind into the folder [relativePath]. */
fun Kind.mayGoTo(relativePath: String): Boolean {
    val top = relativePath.substringBefore('/')
    return (if (this == Kind.PHOTO) PHOTO_TOPS else VIDEO_TOPS).any { it.equals(top, ignoreCase = true) }
}

enum class Placement { MOVE, COPY }

/** Why some items cannot be moved at all. */
enum class MoveLimit { OTHER_APP, SEVERAL_VOLUMES }

fun moveLimit(items: List<MediaItem>): MoveLimit? = when {
    // Android lets no other app take files out of an app's own directories.
    items.any { it.relativePath.startsWith("Android/", ignoreCase = true) } -> MoveLimit.OTHER_APP
    items.distinctBy { it.volume }.size > 1 -> MoveLimit.SEVERAL_VOLUMES
    else -> null
}

/** The folders [items] can be moved or copied to, in the order of [folders]. */
fun targets(folders: List<Folder>, items: List<MediaItem>, placement: Placement): List<Folder> {
    if (placement == Placement.MOVE && moveLimit(items) != null) return emptyList()
    // Where a photo may go, a video may go as well.
    val strictest = if (items.any { it.kind == Kind.PHOTO }) Kind.PHOTO else Kind.VIDEO
    val possible = folders.filter { strictest.mayGoTo(it.relativePath) }
    if (placement == Placement.COPY) return possible

    val first = items.firstOrNull()?.folder ?: return emptyList()
    val together = items.all { it.folder isSameAs first }
    return possible.filter { it.volume == first.volume && !(together && it.key isSameAs first) }
}

private const val PRIMARY_VOLUME = "external_primary"

/** The folder for the album [name]: the existing one of that name, else a new one under Pictures. */
fun newAlbum(name: String, items: List<MediaItem>, folders: List<Folder>): FolderKey {
    val volume = items.map { it.volume }.distinct().singleOrNull() ?: PRIMARY_VOLUME
    val album = FolderKey(volume, "Pictures/${name.trim()}/")
    return folders.firstOrNull { it.key isSameAs album }?.key ?: album
}

enum class NameProblem { EMPTY, INVALID, TOO_LONG, TAKEN }

private const val MAX_NAME_BYTES = 200
private const val FORBIDDEN = "/\\:*?\"<>|"

/** What is wrong with [name] for an album, or for a file name without its extension. */
fun nameProblem(name: String): NameProblem? {
    val trimmed = name.trim()
    return when {
        trimmed.isEmpty() -> NameProblem.EMPTY
        // A leading dot would hide it.
        trimmed.startsWith('.') || trimmed.any { it in FORBIDDEN || it.isISOControl() } -> NameProblem.INVALID
        trimmed.toByteArray().size > MAX_NAME_BYTES -> NameProblem.TOO_LONG
        else -> null
    }
}

/** [extension] with its dot, or empty. */
data class FileName(val base: String, val extension: String)

fun splitName(name: String): FileName {
    // A dot at the start is part of the name.
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return FileName(name.substring(0, dot), name.substring(dot))
}

/** The file name [item] gets when it is renamed to [base]: it keeps its extension. */
fun newName(item: MediaItem, base: String): String = base.trim() + splitName(item.name).extension

/**
 * Names a file called [name] can have for a moment on its way to another one: its own with a mark
 * behind the base, which stays within the limit for names, so that it is recognised if it is left over.
 */
fun temporaryNames(name: String): Sequence<String> {
    val (base, extension) = splitName(name)
    return generateSequence(1) { it + 1 }.map { number ->
        val mark = if (number == 1) "~" else "~$number"
        var cut = base
        while (cut.toByteArray().size > MAX_NAME_BYTES - mark.length) {
            // Not half of a character of two.
            cut = cut.dropLast(if (cut.last().isLowSurrogate()) 2 else 1)
        }
        cut + mark + extension
    }
}

/** What is wrong with renaming [item] to [base]. Walks the library, so not for the main thread. */
fun renameProblem(item: MediaItem, base: String, library: List<MediaItem>): NameProblem? {
    nameProblem(base)?.let { return it }
    val name = newName(item, base)
    val taken = library.any {
        // The name first: it rules out nearly every item without building anything.
        it.name.equals(name, ignoreCase = true) && it.key != item.key && it.folder isSameAs item.folder
    }
    return if (taken) NameProblem.TAKEN else null
}

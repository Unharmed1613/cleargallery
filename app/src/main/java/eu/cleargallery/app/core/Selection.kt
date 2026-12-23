package eu.cleargallery.app.core

/**
 * The page to show once the pictures [old] have become [new], with [current] on screen: the page of
 * [current], or of the next picture that stayed if it is gone, or of the previous one if none follows.
 * Null if nothing is left. Walks both lists, so not for the main thread.
 */
fun indexAfterChange(old: List<Long>, new: List<Long>, current: Long): Int? {
    if (new.isEmpty()) return null
    val pages = HashMap<Long, Int>(new.size * 2)
    new.forEachIndexed { page, id -> pages[id] = page }
    pages[current]?.let { return it }

    val at = old.indexOf(current)
    for (index in at + 1..old.lastIndex) pages[old[index]]?.let { return it }
    for (index in at - 1 downTo 0) pages[old[index]]?.let { return it }
    return at.coerceIn(0, new.lastIndex)
}

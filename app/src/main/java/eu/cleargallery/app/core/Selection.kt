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

/**
 * The selection while a finger has gone from the item at [anchor] to the one at [current] of [ids]:
 * everything in between is added to [base], or taken from it if the anchor was selected in [base].
 * Costs as much as [base] and the range together, so call it when the finger reaches another item,
 * not for every movement.
 */
fun dragSelection(base: Set<Long>, ids: List<Long>, anchor: Int, current: Int): Set<Long> {
    val result = HashSet(base)
    val deselect = ids[anchor] in base
    // One by one: removing a whole list from a set can walk the list once per element.
    for (index in minOf(anchor, current)..maxOf(anchor, current)) {
        if (deselect) result.remove(ids[index]) else result.add(ids[index])
    }
    return result
}

/** The column at [x] of a row that is [width] wide, counted from the start edge. */
fun columnAt(x: Float, width: Int, columns: Int, gap: Int, rtl: Boolean): Int {
    val fromStart = if (rtl) width - x else x
    // Half a gap belongs to the tile on either side of it.
    return ((fromStart + gap / 2f) * columns / (width + gap)).toInt().coerceIn(0, columns - 1)
}

/**
 * The item in [column] of [row], null for a heading. Where the row has ended: its last item if
 * [clamp], otherwise null.
 */
fun itemIndexAt(timeline: Timeline, row: Int, column: Int, clamp: Boolean): Int? {
    val items = timeline.rows.getOrNull(row) as? Row.Items ?: return null
    if (column >= items.count && !clamp) return null
    return items.first + minOf(column, items.count - 1)
}

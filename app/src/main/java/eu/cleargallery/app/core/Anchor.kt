package eu.cleargallery.app.core

/**
 * The place a list is scrolled to, told by what it shows rather than by a row number, so that it
 * survives other columns and a changed library. [offset] is how far the first row is scrolled out.
 */
data class Anchor(val takenAt: Long, val id: Long, val onHeader: Boolean, val offset: Int)

data class Place(val row: Int, val offset: Int)

/** Null at the very top, where the list is to stay at the top whatever arrives there. */
fun anchorAt(timeline: Timeline, row: Int, offset: Int): Anchor? {
    if (row == 0 && offset == 0) return null
    val first = timeline.rows.getOrNull(row) ?: return null
    val onHeader = first is Row.Header
    // Every header is followed by a row of items.
    val items = (if (onHeader) timeline.rows[row + 1] else first) as Row.Items
    val item = timeline.items[items.first]
    return Anchor(item.takenAt, item.id, onHeader, offset)
}

/**
 * Whether a list that was moved to [movedTo] still stands there. At its end it may have stopped
 * short of that place; scrolling there by hand cannot lead past it.
 */
fun stillWhereMoved(at: Place, movedTo: Place, atEnd: Boolean): Boolean =
    at == movedTo || atEnd && (at.row < movedTo.row || at.row == movedTo.row && at.offset < movedTo.offset)

/** Where [anchor] is now. If its item is gone, the item that took its place stands in. */
fun placeOf(timeline: Timeline, anchor: Anchor?): Place {
    if (anchor == null || timeline.items.isEmpty()) return Place(0, 0)
    // The items are sorted newest first, with the higher id first within one instant.
    val found = timeline.items.binarySearch {
        if (it.takenAt != anchor.takenAt) anchor.takenAt.compareTo(it.takenAt) else anchor.id.compareTo(it.id)
    }
    val index = if (found >= 0) found else minOf(-found - 1, timeline.items.lastIndex)
    val row = timeline.rowOf(index)
    if (!anchor.onHeader) return Place(row, anchor.offset)
    return if (timeline.rows[row - 1] is Row.Header) Place(row - 1, anchor.offset) else Place(row, 0)
}

package eu.cleargallery.app.core

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * What the single view shows of the pages [belonging] to it, now [shown], once the library has become [library]:
 * all that is still there, whether or not it is still a favorite. While [library] is not [complete], a
 * missing item stays, except if it is known to be [deleted]. Walks the library, so not for the main thread.
 */
fun pagesStillThere(
    belonging: Set<ItemKey>,
    shown: List<MediaItem>,
    library: List<MediaItem>,
    complete: Boolean,
    deleted: Set<ItemKey>,
): List<MediaItem> {
    val there = library.filter { it.key in belonging }
    if (complete) return there.sortedWith(timelineOrder)
    val found = there.mapTo(HashSet()) { it.key }
    return (there + shown.filter { it.key !in found && it.key !in deleted }).sortedWith(timelineOrder)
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

/**
 * One swipe from [anchor] on, with [base] selected when it began. The library can change under the
 * finger, so the anchor is an item and not a place in the timeline.
 */
class SwipeSelection(private val anchor: MediaItem, private var base: Set<Long>, private val version: String?) {
    private var timeline: Timeline? = null
    private var last = -1

    /**
     * The selection with the finger on the item at [to] of [now], null if it stays as it is. What has
     * vanished from a [complete] timeline is dropped. Walks the timeline once after each change of it.
     */
    fun moveTo(now: Timeline, to: Int, complete: Boolean, version: String?): Set<Long>? {
        // Under another version the numbers picked so far can stand for other items.
        if (version != this.version) return null
        val items = now.items
        if (now !== timeline) {
            if (timeline != null && complete) {
                val before = base
                base = items.mapNotNullTo(HashSet()) { item -> item.id.takeIf { it in before } }
            }
            timeline = now
            last = -1
        }
        if (to == last) return null
        last = to
        val found = items.binarySearch(anchor, timelineOrder)
        // Its date can have changed, which moves it elsewhere in the order.
        val at = if (found >= 0) found else items.indexOfFirst { it.id == anchor.id }
        if (at < 0) return null
        val ids = object : AbstractList<Long>() {
            override val size get() = items.size
            override fun get(index: Int) = items[index].id
        }
        return dragSelection(base, ids, at, to)
    }
}

/** The selected numbers and the library version they were picked under. */
class Picked(val ids: Set<Long>, val version: String?) {
    /** The numbers as far as they mean something under [version]: under another one they do not. */
    fun idsFor(version: String?): Set<Long> = if (version == this.version) ids else emptySet()

    companion object {
        val NONE = Picked(emptySet(), null)
    }
}

/** The items of [items] with these numbers, newest first. Walks them all, so not for the main thread. */
fun itemsWith(items: List<MediaItem>, ids: Set<Long>): List<MediaItem> =
    items.filter { it.id in ids }.sortedWith(timelineOrder)

/**
 * Takes the [moved] items out of the selection and leaves the rest selected. Works it out on
 * [context], anew if the selection has changed meanwhile.
 */
suspend fun deselectMoved(
    moved: List<MediaItem>,
    selection: () -> Set<Long>,
    select: (Set<Long>) -> Unit,
    context: CoroutineContext = Dispatchers.Default,
) {
    if (moved.isEmpty()) return
    while (true) {
        val before = selection()
        if (before.isEmpty()) return
        val rest = withContext(context) { before - moved.mapTo(HashSet()) { it.id } }
        if (selection() === before) return select(rest)
    }
}

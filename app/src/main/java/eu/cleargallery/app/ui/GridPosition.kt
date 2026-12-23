package eu.cleargallery.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import eu.cleargallery.app.GridModel
import eu.cleargallery.app.core.Anchor
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.Place
import eu.cleargallery.app.core.anchorAt
import eu.cleargallery.app.core.placeOf
import eu.cleargallery.app.core.stillWhereMoved
import eu.cleargallery.app.core.timelineOrder

/** The scroll position of one grid, kept on the same items when the timeline is built anew. */
class GridPosition {
    val list = LazyListState()
    private var shown: GridModel? = null

    /** The anchor of the last move and where it led, so that turning back and forth does not drift. */
    private var moved: Pair<Anchor?, Place>? = null

    /**
     * Scrolls to the tile of [item] unless it is in view, to the middle of the list. If the item is
     * gone, to the one in its place. Call while [model] is shown.
     */
    suspend fun reveal(model: GridModel, item: MediaItem) {
        val items = model.timeline.items
        if (items.isEmpty()) return
        val found = items.binarySearch(item, timelineOrder)
        val row = model.timeline.rowOf((if (found >= 0) found else -found - 1).coerceAtMost(items.lastIndex))
        // What the list knows is from before it left the screen until it was laid out again.
        repeat(2) { withFrameNanos {} }
        val layout = list.layoutInfo
        val tile = layout.visibleItemsInfo.find { it.index == row }
        val inView = tile != null &&
            tile.offset >= layout.viewportStartOffset && tile.offset + tile.size <= layout.viewportEndOffset
        if (inView) return
        val height = layout.visibleItemsInfo.maxOfOrNull { it.size } ?: 0
        list.scrollToItem(row, -(layout.viewportSize.height - height).coerceAtLeast(0) / 2)
    }

    /** Call before [model] is laid out. Reads of the list state must not be observed. */
    fun follow(model: GridModel) {
        val old = shown
        if (old === model) return
        shown = model
        if (old == null) return

        val at = Place(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        val kept = moved?.takeIf { stillWhereMoved(at, it.second, atEnd = !list.canScrollForward) }
        val anchor = if (kept != null) kept.first else anchorAt(old.timeline, at.row, at.offset)
        var place = placeOf(model.timeline, anchor)
        // The offset is in pixels of the old rows, which had another height.
        if (model.cut != old.cut) place = place.copy(offset = 0)
        list.requestScrollToItem(place.row, place.offset)
        moved = anchor to place
    }
}

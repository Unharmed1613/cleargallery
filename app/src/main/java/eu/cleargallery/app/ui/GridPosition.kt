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
    private var shownWidth = 0f

    /** The [anchor] of the last move, taken in a grid of [widthDp], and where it led [to]. */
    private class Move(val anchor: Anchor?, val widthDp: Float, val to: Place)

    /** Kept so that turning back and forth, or many small changes of the width, do not drift. */
    private var moved: Move? = null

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

    /** Call before [model] is laid out in a grid of [widthDp]. Reads of the list state must not be observed. */
    fun follow(model: GridModel, widthDp: Float = model.cut.widthDp) {
        val old = shown
        val oldWidth = shownWidth
        if (old === model && oldWidth == widthDp) return
        shown = model
        shownWidth = widthDp
        if (old == null) return

        val at = Place(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        val kept = moved?.takeIf { stillWhereMoved(at, it.to, atEnd = !list.canScrollForward) }
        var anchor = if (kept != null) kept.anchor else anchorAt(old.timeline, at.row, at.offset)
        val anchorWidth = kept?.widthDp ?: oldWidth
        // The offset is in pixels of the old rows, which mean nothing in rows of other pictures.
        if (model.cut.columns != old.cut.columns) anchor = anchor?.copy(offset = 0)
        var place = placeOf(model.timeline, anchor)
        // Tiles are as high as wide, a heading keeps its height.
        if (anchor?.onHeader == false) place = place.copy(offset = (place.offset * (widthDp / anchorWidth)).toInt())
        list.requestScrollToItem(place.row, place.offset)
        moved = Move(anchor, anchorWidth, place)
    }
}

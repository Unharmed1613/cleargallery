package eu.cleargallery.app.ui

import androidx.compose.foundation.lazy.LazyListState
import eu.cleargallery.app.GridModel
import eu.cleargallery.app.core.Anchor
import eu.cleargallery.app.core.Place
import eu.cleargallery.app.core.anchorAt
import eu.cleargallery.app.core.placeOf
import eu.cleargallery.app.core.stillWhereMoved

/** The scroll position of one grid, kept on the same items when the timeline is built anew. */
class GridPosition {
    val list = LazyListState()
    private var shown: GridModel? = null

    /** The anchor of the last move and where it led, so that turning back and forth does not drift. */
    private var moved: Pair<Anchor?, Place>? = null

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
        // The offset is in pixels of the old rows.
        if (model.columns != old.columns) place = place.copy(offset = 0)
        list.requestScrollToItem(place.row, place.offset)
        moved = anchor to place
    }
}

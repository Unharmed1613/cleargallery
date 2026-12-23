package eu.cleargallery.app.ui

import eu.cleargallery.app.GridModel
import eu.cleargallery.app.Source
import eu.cleargallery.app.core.Cut
import eu.cleargallery.app.core.Row
import eu.cleargallery.app.core.buildTimeline
import eu.cleargallery.app.core.item
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class GridPositionTest {
    // All on one day: a heading, then the rows of tiles.
    private val items = (1L..200L).map { item(it, takenAt = it) }

    private fun grid(columns: Int, widthDp: Float = 411f) = GridModel(
        Source.All,
        buildTimeline(items, columns, ZoneOffset.UTC),
        Cut(columns, widthDp),
        ZoneOffset.UTC,
        complete = true,
        version = "1",
    )

    private fun GridPosition.top(grid: GridModel): Row = grid.timeline.rows[list.firstVisibleItemIndex]

    private fun Row.shows(item: Int) = this is Row.Items && item in first until first + count

    @Test fun theTopmostPictureStaysThroughAllSizesAndBack() {
        val position = GridPosition()
        val four = grid(4)
        position.follow(four)
        position.list.requestScrollToItem(11, 30)

        for (columns in listOf(5, 6, 5, 4, 3, 2, 3)) {
            val grid = grid(columns)
            position.follow(grid)
            assertEquals("$columns", true, position.top(grid).shows(item = 40))
        }
        position.follow(four)

        assertEquals(11, position.list.firstVisibleItemIndex)
    }

    @Test fun theOffsetInPixelsDoesNotOutliveAnotherHeightOfTheRows() {
        val position = GridPosition()
        position.follow(grid(4))
        position.list.requestScrollToItem(11, 30)

        position.follow(grid(4, widthDp = 360f))

        assertEquals(11, position.list.firstVisibleItemIndex)
        assertEquals(0, position.list.firstVisibleItemScrollOffset)
    }
}

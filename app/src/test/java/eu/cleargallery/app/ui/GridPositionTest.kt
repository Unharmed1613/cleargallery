package eu.cleargallery.app.ui

import eu.cleargallery.app.GridModel
import eu.cleargallery.app.Source
import eu.cleargallery.app.core.Cut
import eu.cleargallery.app.core.Row
import eu.cleargallery.app.core.buildTimeline
import eu.cleargallery.app.core.item
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private fun GridPosition.place() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset

    /** A list that shows [grid] scrolled to [row] and [offset]. */
    private fun scrolledTo(grid: GridModel, row: Int, offset: Int) = GridPosition().apply {
        follow(grid)
        list.requestScrollToItem(row, offset)
    }

    @Test fun theTopmostPictureStaysThroughAllSizesAndBack() {
        val position = GridPosition()
        val four = grid(4)
        position.follow(four)
        position.list.requestScrollToItem(11, 30)

        for (columns in listOf(5, 6, 5, 4, 3, 2, 3)) {
            val grid = grid(columns)
            position.follow(grid)
            assertTrue("$columns", position.top(grid).shows(item = 40))
        }
        position.follow(four)

        assertEquals(11, position.list.firstVisibleItemIndex)
    }

    @Test fun anotherWidthWithTheSameColumnsKeepsTheOffsetInProportion() {
        val position = scrolledTo(grid(4, widthDp = 400f), row = 11, offset = 80)

        position.follow(grid(4, widthDp = 300f))

        assertEquals(11 to 60, position.place())
    }

    @Test fun theOffsetFollowsTheWidthBeforeTheGridIsCutForIt() {
        val grid = grid(4, widthDp = 400f)
        val position = scrolledTo(grid, row = 11, offset = 80)

        position.follow(grid, widthDp = 300f)
        assertEquals(11 to 60, position.place())
        // The grid that knows the new width comes later and must not shrink the offset again.
        position.follow(grid.copy(cut = Cut(4, 300f)), widthDp = 300f)
        assertEquals(11 to 60, position.place())
    }

    @Test fun manySmallChangesOfTheWidthDoNotAddUp() {
        val grid = grid(4, widthDp = 400f)
        val position = scrolledTo(grid, row = 11, offset = 81)

        for (width in (399 downTo 300) + (301..400)) position.follow(grid, width.toFloat())

        assertEquals(11 to 81, position.place())
    }

    @Test fun aHeadingIsAsHighInAnyWidth() {
        val position = scrolledTo(grid(4, widthDp = 400f), row = 0, offset = 20)

        position.follow(grid(4, widthDp = 300f))

        assertEquals(0 to 20, position.place())
    }

    @Test fun turningThePhoneKeepsThePictureWithoutTheOffset() {
        val upright = grid(4)
        val position = scrolledTo(upright, row = 11, offset = 30)

        // Below the heading and five rows of eight.
        position.follow(grid(8, widthDp = 915f))
        assertEquals(6 to 0, position.place())
        // A read of the library in between brings the old offset back neither.
        position.follow(grid(8, widthDp = 915f))
        assertEquals(6 to 0, position.place())
        position.follow(upright)
        assertEquals(11 to 0, position.place())
    }
}

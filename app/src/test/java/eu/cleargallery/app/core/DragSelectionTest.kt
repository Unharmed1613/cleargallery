package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DragSelectionTest {
    private val ids = (1L..8L).toList()

    private fun drag(base: Set<Long>, anchor: Int, current: Int) = dragSelection(base, ids, anchor, current)

    @Test fun swipingSelectsFromTheAnchorToTheFinger() = assertEquals(setOf<Long>(3, 4, 5, 6), drag(emptySet(), 2, 5))

    @Test fun swipingBackwardsSelectsTheSame() = assertEquals(setOf<Long>(3, 4, 5, 6), drag(emptySet(), 5, 2))

    @Test fun whatWasSelectedBeforeStays() = assertEquals(setOf<Long>(1, 3, 4), drag(setOf(1), 2, 3))

    @Test fun aSwipeFromASelectedItemDeselects() = assertEquals(setOf<Long>(5), drag(setOf(3, 4, 5), 2, 3))

    @Test fun swipingBackShrinksTheRange() = assertEquals(setOf<Long>(3), drag(emptySet(), 2, 2))

    @Test fun theBaseIsNotTouched() {
        val base = hashSetOf<Long>(3, 4)
        dragSelection(base, ids, 2, 6)
        assertEquals(setOf<Long>(3, 4), base)
    }

    // Removing a list from a set can cost the product of both sizes. Measured, not asserted: a busy
    // machine must not fail the build.
    @Test fun fiftyThousandItems() {
        val many = List(50_000) { it.toLong() }
        val all = many.toHashSet()
        fun measure(what: String, expected: Int, run: () -> Set<Long>) {
            repeat(20) { run() }
            val start = System.nanoTime()
            var result = emptySet<Long>()
            repeat(50) { result = run() }
            println("dragSelection, 50000 items, $what: %.2f ms per call".format((System.nanoTime() - start) / 50 / 1e6))
            assertEquals(expected, result.size)
        }
        measure("nothing selected, range of 100", 100) { dragSelection(emptySet(), many, 0, 99) }
        measure("nothing selected, range of all", 50_000) { dragSelection(emptySet(), many, 0, 49_999) }
        measure("all selected, deselect 100", 49_900) { dragSelection(all, many, 0, 99) }
        measure("all selected, deselect all but one", 0) { dragSelection(all, many, 0, 49_999) }
    }

    // Four tiles of 100 px with 2 px between them: 406 px.
    private fun column(x: Float, rtl: Boolean = false) = columnAt(x, width = 406, columns = 4, gap = 2, rtl = rtl)

    @Test fun theColumnFollowsTheTiles() {
        assertEquals(0, column(0f))
        assertEquals(0, column(100f))
        assertEquals(1, column(102f))
        assertEquals(3, column(405f))
    }

    @Test fun fromRightToLeftTheFirstColumnIsOnTheRight() {
        assertEquals(0, column(405f, rtl = true))
        assertEquals(3, column(10f, rtl = true))
        assertEquals(1, column(300f, rtl = true))
    }

    @Test fun beyondTheEdgesStaysInTheOuterColumns() {
        assertEquals(0, column(-50f))
        assertEquals(3, column(900f))
    }

    // Rows of 100 px: a header of 40 px, a full row and a row with one tile.
    private val timeline = Timeline(
        items = List(5) { item(5L - it, 1000) },
        rows = listOf(Row.Header(java.time.LocalDate.EPOCH), Row.Items(0, 4), Row.Items(4, 1)),
        months = emptyList(),
    )

    @Test fun aRowAndAColumnMakeAnItem() = assertEquals(2, itemIndexAt(timeline, row = 1, column = 2, clamp = false))

    @Test fun aHeaderHoldsNoItem() = assertNull(itemIndexAt(timeline, row = 0, column = 0, clamp = true))

    @Test fun theEmptyEndOfARowOnlyCountsWhileSwiping() {
        assertNull(itemIndexAt(timeline, row = 2, column = 3, clamp = false))
        assertEquals(4, itemIndexAt(timeline, row = 2, column = 3, clamp = true))
    }
}

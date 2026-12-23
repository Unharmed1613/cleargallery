package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnchorTest {
    /** Ten items on each of three days, ids 30 (newest) down to 1. */
    private val items = (1L..30L).map { id ->
        val day = when {
            id > 20 -> "2026-07-15"
            id > 10 -> "2026-07-14"
            else -> "2026-07-13"
        }
        item(id, millis("${day}T12:00") + id)
    }

    private fun timeline(items: List<MediaItem>, columns: Int = 4) = buildTimeline(items, columns, BERLIN)

    private fun Timeline.itemAt(row: Int) = items[(rows[row] as Row.Items).first].id

    // Rows of four columns: 0 header, 1..3 items 30..21, 4 header, 5..7 items 20..11, 8 header, 9..11.

    @Test fun theVeryTopHasNoAnchorAndStaysAtTheTop() {
        val old = timeline(items.filter { it.id <= 20 })
        assertNull(anchorAt(old, 0, 0))
        assertEquals(Place(0, 0), placeOf(timeline(items), null))
    }

    @Test fun anEmptyTimelineHasNoAnchor() {
        assertNull(anchorAt(timeline(emptyList()), 0, 5))
        assertEquals(Place(0, 0), placeOf(timeline(emptyList()), anchorAt(timeline(items), 5, 7)))
    }

    @Test fun theSameItemStaysInViewWhenNewerItemsArrive() {
        val old = timeline(items.filter { it.id <= 20 })
        val anchor = anchorAt(old, 1, 33)!!
        val new = timeline(items)
        val place = placeOf(new, anchor)
        assertEquals(20L, new.itemAt(place.row))
        assertEquals(33, place.offset)
    }

    @Test fun aHeaderStaysAHeader() {
        val anchor = anchorAt(timeline(items), 4, 12)!!
        val new = timeline(items + item(99, millis("2026-07-16T12:00")))
        val place = placeOf(new, anchor)
        assertEquals(Row.Header(java.time.LocalDate.of(2026, 7, 14)), new.rows[place.row])
        assertEquals(12, place.offset)
    }

    @Test fun otherColumnsStillShowTheRowOfTheItem() {
        val anchor = anchorAt(timeline(items), 6, 0)!!
        val new = timeline(items, columns = 8)
        val row = new.rows[placeOf(new, anchor).row] as Row.Items
        val at = new.items.indexOfFirst { it.id == 16L }
        assertEquals(true, at in row.first until row.first + row.count)
    }

    @Test fun aRemovedItemIsReplacedByTheOneThatTookItsPlace() {
        val anchor = anchorAt(timeline(items), 6, 0)!!
        val new = timeline(items.filter { it.id != 16L })
        val place = placeOf(new, anchor)
        val row = new.rows[place.row] as Row.Items
        val at = new.items.indexOfFirst { it.id == 15L }
        assertEquals(true, at in row.first until row.first + row.count)
    }

    @Test fun aRemovedLastItemLeavesTheNewLastRow() {
        val anchor = anchorAt(timeline(items), 11, 0)!!
        val new = timeline(items.filter { it.id > 5 })
        assertEquals(new.rows.lastIndex, placeOf(new, anchor).row)
    }

    @Test fun aListThatWasNotScrolledStillStandsWhereItWasMoved() {
        assertEquals(true, stillWhereMoved(at = Place(8, 0), movedTo = Place(8, 0), atEnd = false))
        assertEquals(false, stillWhereMoved(at = Place(7, 0), movedTo = Place(8, 0), atEnd = false))
        assertEquals(false, stillWhereMoved(at = Place(8, 5), movedTo = Place(8, 0), atEnd = false))
    }

    // Near the end the list cannot bring the row to the top and stops short of it.
    @Test fun aListThatStoppedShortAtItsEndStillStandsWhereItWasMoved() {
        assertEquals(true, stillWhereMoved(at = Place(5, 40), movedTo = Place(8, 0), atEnd = true))
        assertEquals(true, stillWhereMoved(at = Place(8, 0), movedTo = Place(8, 30), atEnd = true))
    }

    @Test fun aListScrolledToItsEndByHandIsSomewhereElse() {
        assertEquals(false, stillWhereMoved(at = Place(9, 0), movedTo = Place(8, 0), atEnd = true))
        assertEquals(false, stillWhereMoved(at = Place(8, 30), movedTo = Place(8, 0), atEnd = true))
    }
}

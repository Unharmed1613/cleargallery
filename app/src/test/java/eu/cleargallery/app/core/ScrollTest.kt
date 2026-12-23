package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollTest {
    // Newest first: rows 0-1 December, 2-3 November, 4-7 October (two days).
    private val timeline = buildTimeline(
        listOf(
            item(4, millis("2026-12-05T12:00")),
            item(3, millis("2026-11-05T12:00")),
            item(2, millis("2026-10-06T12:00")),
            item(1, millis("2026-10-05T12:00")),
        ),
        4,
        BERLIN,
    )

    @Test fun theEndsOfTheTrackAreTheFirstAndTheLastRow() {
        assertEquals(0, rowAtFraction(0f, lastFirstRow = 90, rowCount = 100))
        assertEquals(99, rowAtFraction(1f, lastFirstRow = 90, rowCount = 100))
        assertEquals(45, rowAtFraction(0.5f, lastFirstRow = 90, rowCount = 100))
    }

    @Test fun positionsOutsideTheTrackStayInTheList() {
        assertEquals(0, rowAtFraction(-0.2f, lastFirstRow = 90, rowCount = 100))
        assertEquals(99, rowAtFraction(1.4f, lastFirstRow = 90, rowCount = 100))
        assertEquals(0, rowAtFraction(0.5f, lastFirstRow = 0, rowCount = 0))
    }

    @Test fun theHandleStandsWhereTheFirstRowIs() {
        assertEquals(0f, fractionAt(0, 90), 0.001f)
        assertEquals(0.5f, fractionAt(45, 90), 0.001f)
        assertEquals(1f, fractionAt(99, 90), 0.001f)
        assertEquals(0f, fractionAt(0, 0), 0.001f)
    }

    @Test fun olderMonthsFollowFurtherDown() {
        assertEquals(2, monthStepRow(timeline, row = 0, newer = false))
        assertEquals(4, monthStepRow(timeline, row = 3, newer = false))
        assertNull(monthStepRow(timeline, row = 5, newer = false))
    }

    @Test fun newerMonthsAreFurtherUp() {
        assertEquals(2, monthStepRow(timeline, row = 6, newer = true))
        assertEquals(0, monthStepRow(timeline, row = 2, newer = true))
        assertNull(monthStepRow(timeline, row = 1, newer = true))
    }

    @Test fun anEmptyTimelineHasNoMonths() {
        val empty = buildTimeline(emptyList(), 4, BERLIN)
        assertNull(monthStepRow(empty, 0, newer = true))
        assertNull(monthStepRow(empty, 0, newer = false))
    }

    @Test fun atTheEndThereIsNoWayToAnOlderMonth() {
        // The list cannot bring the older heading to the top, so asking again would change nothing.
        assertNull(monthStepRow(timeline, row = 3, newer = false, atEnd = true))
        assertEquals(0, monthStepRow(timeline, row = 3, newer = true, atEnd = true))
    }
}

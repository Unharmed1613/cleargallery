package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwipeSelectionTest {
    /** A timeline of these numbers, a higher number being newer. */
    private fun timeline(vararg ids: Long) = buildTimeline(ids.map { item(it, it * 1000) }, 4, BERLIN)

    private val six = timeline(1, 2, 3, 4, 5, 6) // shown as 6 5 4 3 2 1

    private fun swipe(anchor: Long, base: Set<Long> = emptySet()) = SwipeSelection(item(anchor, anchor * 1000), base, "a")

    @Test fun theSwipeSelectsFromTheHeldItem() =
        assertEquals(setOf<Long>(5, 4, 3), swipe(5).moveTo(six, 3, complete = true, version = "a"))

    @Test fun theSameTileAgainChangesNothing() {
        val swipe = swipe(5)
        swipe.moveTo(six, 3, complete = true, version = "a")
        assertNull(swipe.moveTo(six, 3, complete = true, version = "a"))
    }

    @Test fun theHeldItemStaysTheAnchorWhenTheListChanges() {
        val swipe = swipe(5)
        swipe.moveTo(six, 3, complete = true, version = "a")
        // A newer item moves everything on by one.
        assertEquals(setOf<Long>(5, 4), swipe.moveTo(timeline(1, 2, 3, 4, 5, 6, 7), 3, complete = true, version = "a"))
    }

    @Test fun theSameIndexOfANewListCountsAgain() {
        val swipe = swipe(5)
        swipe.moveTo(six, 2, complete = true, version = "a")
        assertEquals(setOf<Long>(5), swipe.moveTo(timeline(1, 2, 3, 5, 6, 7), 2, complete = true, version = "a"))
    }

    @Test fun whatVanishedDoesNotComeBack() {
        val swipe = swipe(5, base = setOf(1, 2))
        swipe.moveTo(six, 1, complete = true, version = "a")
        assertEquals(setOf<Long>(1, 5, 4), swipe.moveTo(timeline(1, 3, 4, 5, 6), 2, complete = true, version = "a"))
    }

    @Test fun aListThatIsStillBeingReadDropsNothing() {
        val swipe = swipe(5, base = setOf(1))
        swipe.moveTo(six, 1, complete = true, version = "a")
        assertEquals(setOf<Long>(1, 5, 4), swipe.moveTo(timeline(4, 5, 6), 2, complete = false, version = "a"))
    }

    @Test fun withTheHeldItemGoneTheSelectionStays() {
        val swipe = swipe(5)
        swipe.moveTo(six, 1, complete = true, version = "a")
        assertNull(swipe.moveTo(timeline(1, 2, 3), 1, complete = true, version = "a"))
    }

    @Test fun aNewVersionEndsWhatTheSwipeSelects() {
        val swipe = swipe(5, base = setOf(1))
        swipe.moveTo(six, 1, complete = true, version = "a")
        assertNull(swipe.moveTo(timeline(1, 2, 3, 4, 5, 6), 3, complete = true, version = "b"))
    }
}

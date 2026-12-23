package eu.cleargallery.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileTest {
    @Test
    fun aTileWithItsOwnBadgeLeavesOutTheDurationWhileItCanBeSelected() {
        // The video badge stands at the top there, next to the selection mark.
        assertFalse(showsDuration(durationMs = 65_000, ownBadge = true, selecting = true))
    }

    @Test
    fun otherwiseAKnownDurationIsShown() {
        assertTrue(showsDuration(durationMs = 65_000, ownBadge = true, selecting = false))
        // Without a badge of its own the video badge is at the bottom, away from the mark.
        assertTrue(showsDuration(durationMs = 65_000, ownBadge = false, selecting = true))
        assertTrue(showsDuration(durationMs = 65_000, ownBadge = false, selecting = false))
    }

    @Test
    fun anUnknownDurationIsNotShown() {
        assertFalse(showsDuration(durationMs = 0, ownBadge = false, selecting = false))
    }
}

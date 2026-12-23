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

    @Test
    fun aTileIsNarrowWhereHeartAndDurationNoLongerFitSideBySide() {
        // Six in a row, also on a narrow phone, and five.
        assertTrue(isNarrow(tileDp = 51f, fontScale = 1f))
        assertTrue(isNarrow(tileDp = 66f, fontScale = 1f))
        assertTrue(isNarrow(tileDp = 80f, fontScale = 1f))
        // Four in a row look as they always did, except in large letters.
        assertFalse(isNarrow(tileDp = 88.5f, fontScale = 1f))
        assertTrue(isNarrow(tileDp = 101f, fontScale = 2f))
        // Small letters need less room, the heart does not.
        assertTrue(isNarrow(tileDp = 80f, fontScale = 0.85f))
    }
}

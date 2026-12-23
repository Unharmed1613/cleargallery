package eu.cleargallery.app.ui

import org.junit.Assert.assertEquals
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

    /** Whether the tiles are narrow with [perRow] in a row on an upright phone, with the gaps of 2 dp taken off. */
    private fun narrow(widthDp: Int, perRow: Int, fontScale: Float) =
        isNarrow((widthDp - (perRow - 1) * 2f) / perRow, fontScale)

    @Test
    fun fourPerRowLookAsEverAsLongAsHeartAndDurationFitSideBySide() {
        assertEquals(listOf(false, false, true, true), listOf(1f, 1.15f, 1.3f, 2f).map { narrow(360, 4, it) })
        assertEquals(listOf(false, false, false, true), listOf(1f, 1.15f, 1.3f, 2f).map { narrow(411, 4, it) })
        assertTrue(narrow(320, 4, 1f))
    }

    @Test
    fun sixPerRowAreNarrowOnEveryPhone() {
        for (width in listOf(320, 360, 411)) {
            for (scale in listOf(0.85f, 1f, 2f)) assertTrue("$width, $scale", narrow(width, 6, scale))
        }
    }
}

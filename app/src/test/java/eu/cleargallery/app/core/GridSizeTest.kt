package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridSizeTest {
    @Test fun fourPerRowIsAsBefore() {
        assertEquals(4, columnsFor(320f))
        assertEquals(4, columnsFor(360f))
        assertEquals(4, columnsFor(411f))
        assertEquals(8, columnsFor(915f))
    }

    @Test fun aWiderGridHasMoreInTheSameProportion() {
        assertEquals(2, columnsFor(411f, 2))
        assertEquals(6, columnsFor(411f, 6))
        assertEquals(4, columnsFor(915f, 2))
        assertEquals(12, columnsFor(915f, 6))
    }

    @Test fun everySizeCutsEveryWidthAnew() {
        for (width in listOf(200f, 360f, 411f, 600f, 915f, 1280f)) {
            val columns = PER_ROW.map { columnsFor(width, it) }
            assertEquals("$width", columns.distinct(), columns)
        }
    }

    @Test fun aCutFitsAnotherWidthWithTheSameColumns() {
        val upright = Cut(4, 411f)
        assertTrue(upright.fits(411f, 4))
        assertTrue(upright.fits(390f, 4))
        assertTrue(Cut(8, 915f).fits(880f, 4))
        assertFalse(Cut(8, 915f).fits(860f, 4))
    }

    @Test fun aCutDoesNotFitATurnedPhone() {
        assertFalse(Cut(4, 411f).fits(915f, 4))
        assertFalse(Cut(8, 915f).fits(411f, 4))
    }

    @Test fun aCutOfTheSameWidthStaysWhileAnotherSizeIsOnItsWay() {
        assertTrue(Cut(4, 411f).fits(411f, 6))
    }

    @Test fun spreadingShowsFewerAndCountsAnewAfterEachStep() {
        val pinch = Pinch(4)
        assertEquals(4, pinch.zoomBy(1.1f))
        assertEquals(3, pinch.zoomBy(1.2f))
        // 1.44 since the start, but only 1.2 since the step.
        assertEquals(3, pinch.zoomBy(1.2f))
        assertEquals(2, pinch.zoomBy(1.1f))
    }

    @Test fun pinchingShowsMore() {
        assertEquals(5, Pinch(4).zoomBy(0.75f))
    }

    @Test fun theSizeStaysWithinItsLimits() {
        assertEquals(2, Pinch(2).zoomBy(3f))
        assertEquals(6, Pinch(6).zoomBy(0.1f))
    }

    @Test fun turningBackAtALimitWorksAtOnce() {
        val pinch = Pinch(2)
        repeat(5) { pinch.zoomBy(2f) }
        assertEquals(3, pinch.zoomBy(0.75f))
    }
}

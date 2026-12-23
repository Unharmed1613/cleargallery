package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaItemTest {
    @Test fun missingDateTakenFallsBackToTheModificationDate() {
        assertEquals(100_000L, effectiveDate(null, 100))
        assertEquals(100_000L, effectiveDate(0, 100))
    }

    @Test fun dateTakenWins() {
        assertEquals(5L, effectiveDate(5, 100))
    }
}

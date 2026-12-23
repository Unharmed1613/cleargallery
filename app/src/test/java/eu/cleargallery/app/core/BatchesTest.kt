package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BatchesTest {
    private fun sizes(count: Int) = batches(List(count) { it }).map { it.size }

    @Test fun nothingMakesNoBatch() = assertEquals(emptyList<Int>(), sizes(0))

    @Test fun twoThousandFitIntoOne() = assertEquals(listOf(2000), sizes(2000))

    @Test fun oneMoreMakesASecondOne() = assertEquals(listOf(2000, 1), sizes(2001))

    private val now = 1_800_000_000L

    @Test fun aStartedDayCounts() = assertEquals(1, daysLeft(now + 1, now))

    @Test fun thirtyFullDaysAreThirty() = assertEquals(30, daysLeft(now + 86_400 * 30, now))

    @Test fun neverBelowZero() {
        assertEquals(0, daysLeft(now - 5, now))
        assertEquals(0, daysLeft(now - 86_400 * 3, now))
        assertEquals(0, daysLeft(now, now))
    }
}

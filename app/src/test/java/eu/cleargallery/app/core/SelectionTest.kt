package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionTest {
    private fun index(old: List<Long>, new: List<Long>, current: Long) = indexAfterChange(old, new, current)

    @Test fun theSamePictureStaysOpen() = assertEquals(2, index(listOf(1, 2, 3), listOf(9, 1, 2, 3), 2))

    @Test fun aPictureThatIsGoneGivesWayToTheNextOne() = assertEquals(1, index(listOf(1, 2, 3), listOf(1, 3), 2))

    @Test fun theLastPictureGivesWayToThePreviousOne() = assertEquals(1, index(listOf(1, 2, 3), listOf(1, 2), 3))

    @Test fun withNothingLeftTheViewerCloses() = assertNull(index(listOf(1), emptyList(), 1))

    @Test fun severalGoneAtOnceLeadToTheNextOneThatStayed() =
        assertEquals(1, index(listOf(1, 2, 3, 4, 5), listOf(9, 4, 5), 2))

    @Test fun withEverythingAfterItGoneTheNearestOneBeforeFollows() =
        assertEquals(0, index(listOf(1, 2, 3, 4), listOf(2, 9), 4))

    @Test fun aListWithNothingInCommonKeepsTheNearestPage() =
        assertEquals(1, index(listOf(1, 2, 3), listOf(8, 9), 3))

    @Test fun largeListsTakeNoTime() {
        val old = List(50_000) { it.toLong() }
        val new = old.filter { it < 20_000 || it >= 30_000 }
        val start = System.nanoTime()
        assertEquals(20_000, index(old, new, 25_000))
        assert(System.nanoTime() - start < 500_000_000)
    }
}

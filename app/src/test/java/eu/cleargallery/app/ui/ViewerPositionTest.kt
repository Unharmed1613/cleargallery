package eu.cleargallery.app.ui

import eu.cleargallery.app.core.item
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerPositionTest {
    private val first = listOf(item(5, 5000), item(4, 4000))

    @Test fun theVersionChangesOnlyTogetherWithTheItems() = runTest {
        val position = ViewerPosition(first, 0, null)
        val next = listOf(item(5, 5000))
        assertEquals(true, position.adopt(next, complete = true, newVersion = "a"))
        assertEquals(next to "a", position.items to position.version)
    }

    @Test fun aListOfAnotherVersionIsNotTakenOver() = runTest {
        val position = ViewerPosition(first, 0, "a")
        assertEquals(false, position.adopt(listOf(item(5, 5000)), complete = true, newVersion = "b"))
        assertEquals(first to "a", position.items to position.version)
    }

    @Test fun anUnknownVersionInBetweenDoesNotHideAChange() = runTest {
        val position = ViewerPosition(first, 0, "a")
        val unknown = listOf(item(5, 5000))
        assertEquals(true, position.adopt(unknown, complete = true, newVersion = null))
        assertEquals(false, position.adopt(listOf(item(5, 5000)), complete = true, newVersion = "b"))
        assertEquals(unknown to null, position.items to position.version)
    }

    @Test fun theSameVersionAfterAnUnknownOneStays() = runTest {
        val position = ViewerPosition(first, 0, "a")
        position.adopt(listOf(item(5, 5000)), complete = true, newVersion = null)
        val next = listOf(item(5, 5000))
        assertEquals(true, position.adopt(next, complete = true, newVersion = "a"))
        assertEquals(next to "a", position.items to position.version)
    }
}

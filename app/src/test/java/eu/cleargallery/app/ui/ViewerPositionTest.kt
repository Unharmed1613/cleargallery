package eu.cleargallery.app.ui

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import eu.cleargallery.app.data.MediaList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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

    @Test fun aPictureThatIsGoneGivesWayToTheNextOne() = runTest {
        val position = ViewerPosition(three, 1, "a")
        assertEquals(true, position.adopt(listOf(three[0], three[2]), complete = true, newVersion = "a"))
        assertEquals(3L, position.current?.id)
    }

    @Test fun anIncompleteListProvesNothingAboutAMissingPicture() = runTest {
        val position = ViewerPosition(three, 1, "a")
        assertEquals(true, position.adopt(three.take(1), complete = false, newVersion = "a"))
        assertEquals(true, position.adopt(emptyList(), complete = false, newVersion = "a"))
        assertSame(three, position.items)
        assertEquals(4L, position.current?.id)
    }

    @Test fun aDeletedPictureGoesAlsoWithAnIncompleteList() = runTest {
        val position = ViewerPosition(three, 1, "a")
        position.onDeleted(listOf(three[1]))
        assertEquals(true, position.adopt(listOf(three[0], three[2]), complete = false, newVersion = "a"))
        assertEquals(3L, position.current?.id)
    }

    @Test fun anEmptyListClosesTheView() = runTest {
        assertEquals(false, ViewerPosition(three, 1, "a").adopt(emptyList(), complete = true, newVersion = "a"))
    }

    // Opened from the favorites: what is a favorite plays no part any more, only what is in the library.
    private val three = listOf(item(5, 5000), item(4, 4000), item(3, 3000))
    private val stranger = item(9, 9000)

    private fun library(vararg items: MediaItem, complete: Boolean = true, version: String? = "a") =
        MediaList(items.toList(), complete, version, full = true)

    @Test fun picturesStayForAsLongAsTheLibraryHasThem() = runTest {
        val position = ViewerPosition(three, 1, "a")
        // As after each tap on the heart and each read: the library is the same, in any order.
        repeat(2) {
            assertEquals(true, position.follow(library(three[2], stranger, three[1], three[0])))
            assertEquals(three, position.items)
            assertEquals(4L, position.current?.id)
        }
    }

    @Test fun theLastFavoriteStaysOpen() = runTest {
        val position = ViewerPosition(three.take(1), 0, "a")
        assertEquals(true, position.follow(library(*three.toTypedArray())))
        assertEquals(5L, position.current?.id)
    }

    @Test fun aPictureThatLeftTheLibraryDropsOutAndCanComeBack() = runTest {
        val position = ViewerPosition(three, 1, "a")
        assertEquals(true, position.follow(library(three[0], three[2], stranger)))
        assertEquals(listOf(5L, 3L), position.items.map { it.id })
        assertEquals(3L, position.current?.id)
        assertEquals(true, position.follow(library(three[0], three[1], three[2], stranger)))
        assertEquals(three, position.items)
        assertEquals(3L, position.current?.id)
    }

    @Test fun withNothingLeftInTheLibraryTheViewCloses() = runTest {
        assertEquals(false, ViewerPosition(three, 1, "a").follow(library(stranger)))
    }

    @Test fun anIncompleteLibraryDropsOnlyWhatWasDeleted() = runTest {
        val position = ViewerPosition(three, 1, "a")
        position.onDeleted(listOf(three[1]))
        assertEquals(true, position.follow(library(three[0], stranger, complete = false)))
        assertEquals(listOf(5L, 3L), position.items.map { it.id })
    }

    @Test fun picturesAreShownAsTheLibraryHasThemNow() = runTest {
        val position = ViewerPosition(three, 1, "a")
        val renamed = three[1].copy(name = "renamed.jpg")
        position.follow(library(three[0], renamed, three[2]))
        assertEquals(renamed, position.current)
    }

    @Test fun numbersOfAnotherVersionNeverBringUpAnotherPicture() = runTest {
        val position = ViewerPosition(three, 1, "a")
        val other = three[1].copy(name = "stranger.jpg")
        assertEquals(true, position.follow(library(other, version = null)))
        assertSame(three, position.items)
        assertEquals(false, position.follow(library(other, version = "b")))
        assertSame(three, position.items)
    }
}

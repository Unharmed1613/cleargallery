package eu.cleargallery.app.ui

import eu.cleargallery.app.GridModel
import eu.cleargallery.app.Source
import eu.cleargallery.app.core.BERLIN
import eu.cleargallery.app.core.Cut
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.buildTimeline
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
        val position = timed(three, page = 1)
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
        val position = timed(three, page = 1)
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
        val position = timed(three, page = 1)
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
        val position = timed(three, page = 1)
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

    // Opened while the library was still being read: only the newest favorite was known.
    private fun favorites(vararg items: MediaItem, complete: Boolean = true, version: String? = "a") =
        GridModel(Source.Favorites, buildTimeline(items.toList(), 4, BERLIN), Cut(4, 411f), BERLIN, complete, version)

    private fun openedEarly() = ViewerPosition(three.take(1), 0, "a", complete = false)

    @Test fun theOtherFavoritesJoinWithTheFirstCompleteList() = runTest {
        val position = openedEarly()
        val all = library(stranger, *three.toTypedArray())
        assertEquals(true, position.follow(library(stranger, three[0], complete = false), favorites(three[0], complete = false)))
        assertEquals(listOf(5L), position.items.map { it.id })
        // The library is there before its favorites have been worked out.
        assertEquals(true, position.follow(all, favorites(three[0], complete = false)))
        assertEquals(listOf(5L), position.items.map { it.id })
        assertEquals(true, position.follow(all, favorites(*three.toTypedArray())))
        assertEquals(three, position.items)
        assertEquals(5L, position.current?.id)
    }

    @Test fun whatWasUnmarkedMeanwhileStaysAmongThem() = runTest {
        val position = openedEarly()
        val all = library(stranger, *three.toTypedArray())
        assertEquals(true, position.follow(all, favorites(three[1], three[2])))
        assertEquals(three, position.items)
        assertEquals(5L, position.current?.id)
        // From then on the pages stay as they are, whatever is marked or unmarked.
        assertEquals(true, position.follow(all, favorites(stranger)))
        assertEquals(three, position.items)
    }

    @Test fun favoritesOfAnotherVersionDoNotJoin() = runTest {
        val position = openedEarly()
        position.follow(library(*three.toTypedArray()), favorites(three[1], version = "b"))
        assertEquals(listOf(5L), position.items.map { it.id })
        assertEquals(false, position.isWhole)
    }

    private var now = 1_000L

    /** As the view goes on once the open picture is confirmed as deleted. */
    private suspend fun ViewerPosition.deleteCurrent() {
        val gone = checkNotNull(current)
        onDeleted(listOf(gone))
        adopt(items - gone, complete = true, newVersion = "a")
    }

    private fun timed(items: List<MediaItem>, page: Int = 0) = ViewerPosition(items, page, "a", clock = { now })

    @Test fun aTapBeforeThePictureChangesIsLeftToTheQueue() = runTest {
        val position = timed(three)
        position.onDeleted(three.take(1))
        assertEquals(false, position.isTooSoonToDelete())
    }

    @Test fun aTapShortlyAfterTheChangeIsStillMeantForTheDeletedPicture() = runTest {
        val position = timed(three)
        position.deleteCurrent()
        now += 499
        assertEquals(true, position.isTooSoonToDelete())
        now += 1
        assertEquals(false, position.isTooSoonToDelete())
    }

    @Test fun steadyTappingGoesOnDeleting() = runTest {
        val position = timed((10L downTo 1L).map { item(it, it * 1_000) })
        var deleted = 0
        repeat(10) {
            if (!position.isTooSoonToDelete()) {
                position.deleteCurrent()
                deleted++
            }
            now += 400
        }
        // Every other tap: the ignored ones do not make the wait longer.
        assertEquals(5, deleted)
    }

    @Test fun aPictureReachedByHandCanBeDeletedAtOnce() = runTest {
        val position = timed(three)
        position.deleteCurrent()
        position.pager.requestScrollToPage(1)
        assertEquals(3L, position.current?.id)
        assertEquals(false, position.isTooSoonToDelete())
    }

    @Test fun aPictureThatGoesBeforeItsDeletionIsConfirmedMeansTheSameWait() = runTest {
        val position = timed(three)
        // A read after Android's dialog was faster than the check.
        position.adopt(three.drop(1), complete = true, newVersion = "a")
        assertEquals(true, position.isTooSoonToDelete())
        now += 300
        position.onDeleted(three.take(1))
        position.adopt(three.drop(1), complete = true, newVersion = "a")
        assertEquals(true, position.isTooSoonToDelete())
        now += 200
        assertEquals(false, position.isTooSoonToDelete())
    }
}
